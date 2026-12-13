package com.jobportal.connector;

import com.jobportal.domain.*;
import com.jobportal.service.JobFreshness;
import java.net.URI;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.*;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.slf4j.*;
import org.springframework.stereotype.Component;

@Component
public class VodafoneIdeaConnector implements JobConnector {
    private static final Logger log = LoggerFactory.getLogger(VodafoneIdeaConnector.class);
    private static final String BASE_URL = "https://careers.vodafoneidea.com";
    private static final String CATEGORY_PATH = "/go/All-Current-Job-Opportunities/4268701/";
    private static final int PAGE_SIZE = 7;
    private static final int MAX_PAGES = 100;
    private static final DateTimeFormatter LIST_DATE = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);
    private static final Pattern TOTAL = Pattern.compile("\\bof\\s+(\\d+)");
    private static final Pattern JOB_ID = Pattern.compile("/(\\d+)/?$");

    private final Http http;

    public VodafoneIdeaConnector(Http http) {
        this.http = http;
    }

    @Override
    public Platform platform() {
        return Platform.VODAFONE_IDEA;
    }

    @Override
    public List<DiscoveredJob> fetch(Company company) {
        return fetch(company, Set.of(), Set.of());
    }

    @Override
    public List<DiscoveredJob> fetch(Company company, Set<String> existingExternalIds,
                                     Set<String> missingDescriptionExternalIds) {
        return fetch(company, existingExternalIds, missingDescriptionExternalIds, Set.of(), null);
    }

    @Override
    public List<DiscoveredJob> fetch(Company company, Set<String> existingExternalIds,
                                     Set<String> missingDescriptionExternalIds,
                                     Set<String> staleExternalIds, Profile profile) {
        List<DiscoveredJob> jobs = new ArrayList<>();
        Instant cutoff = JobFreshness.cutoff(profile);
        int total = -1;

        for (int page = 0; page < MAX_PAGES; page++) {
            int offset = page * PAGE_SIZE;
            Document results = Jsoup.parse(http.getText(searchUrl(offset)), BASE_URL);
            List<Element> rows = results.select("#searchresults tr.data-row");
            if (page == 0) {
                total = totalJobs(results);
                log.debug("[VODAFONE_IDEA] company={} totalJobs={} url={}", company.name, total, searchUrl(offset));
                if ((total + PAGE_SIZE - 1) / PAGE_SIZE > MAX_PAGES) {
                    log.warn("[VODAFONE_IDEA WARN] company={} total={} exceeds MAX_PAGES={}, capping at {} pages",
                            company.name, total, MAX_PAGES, MAX_PAGES);
                }
            }
            if (rows.isEmpty() && offset < total) {
                log.warn("[VODAFONE_IDEA WARN] company={} empty page at offset={} of total={}; stopping pagination",
                        company.name, offset, total);
                break;
            }

            boolean reachedStalePosting = false;
            for (Element row : rows) {
                Element link = row.selectFirst("a.jobTitle-link");
                String title = link == null ? "" : link.text().trim();
                String jobUrl = link == null ? "" : link.absUrl("href");
                String externalId = externalId(jobUrl);
                Element locationElement = row.selectFirst("td.colLocation");
                String location = locationElement == null ? "" : locationElement.text().trim();
                Element dateElement = row.selectFirst("td.colDate .jobDate");
                Instant postedAt = dateElement == null ? null : parseDate(dateElement.text());

                if (postedAt == null) {
                    log.info("[VODAFONE_IDEA] company={} | skipping posting={} | reason=missing official posting date",
                            company.name, externalId);
                    continue;
                }
                if (!JobFreshness.isRecent(postedAt, null, cutoff)) {
                    if (existingExternalIds.contains(externalId)) {
                        jobs.add(new DiscoveredJob(externalId, title, location, jobUrl, "", postedAt));
                    }
                    reachedStalePosting = true;
                    break;
                }
                if (externalId.isBlank() || title.isBlank() || location.isBlank()) {
                    log.warn("[VODAFONE_IDEA WARN] company={} | skipping posting={} | missing id, title, or location",
                            company.name, externalId);
                    continue;
                }

                if (existingExternalIds.contains(externalId)
                        && !missingDescriptionExternalIds.contains(externalId)) {
                    jobs.add(new DiscoveredJob(externalId, title, location, jobUrl, "", postedAt));
                    continue;
                }

                try {
                    Document detail = Jsoup.parse(http.getText(jobUrl), jobUrl);
                    Element descriptionElement = detail.selectFirst(".jobDisplayShell .jobdescription");
                    String description = descriptionElement == null ? "" : Text.html(descriptionElement.html()).trim();
                    if (description.isBlank()) {
                        log.warn("[VODAFONE_IDEA WARN] company={} | skipping posting={} | no job description",
                                company.name, externalId);
                        continue;
                    }
                    Instant detailDate = detailDate(detail);
                    if (detailDate != null) postedAt = detailDate;
                    if (!JobFreshness.isRecent(postedAt, null, cutoff)) {
                        log.info("[VODAFONE_IDEA] company={} | skipping posting={} | postedAt={} | cutoff={} | reason=older than {} days",
                                company.name, externalId, postedAt, cutoff, JobFreshness.days(profile));
                        continue;
                    }
                    Element detailLocation = detail.selectFirst("#job-location .jobGeoLocation");
                    if (detailLocation != null && !detailLocation.text().isBlank()) {
                        location = detailLocation.text().trim();
                    }
                    jobs.add(new DiscoveredJob(externalId, title, location, jobUrl, description, postedAt));
                } catch (RuntimeException e) {
                    log.warn("[VODAFONE_IDEA WARN] company={} | skipping posting={} | detail error={}",
                            company.name, externalId, e.getMessage());
                }
            }

            if (reachedStalePosting || offset + rows.size() >= total) break;
        }

        log.info("[VODAFONE_IDEA] company={} | fetched={}", company.name, jobs.size());
        return jobs;
    }

    private String searchUrl(int offset) {
        String path = offset == 0 ? CATEGORY_PATH : CATEGORY_PATH + offset + "/";
        return BASE_URL + path + "?q=&sortColumn=referencedate&sortDirection=desc";
    }

    private int totalJobs(Document results) {
        Element label = results.selectFirst("#job-table .paginationLabel");
        if (label == null) {
            label = results.selectFirst(".paginationLabel");
        }
        Matcher matcher = label == null ? null : TOTAL.matcher(label.text());
        if (matcher == null || !matcher.find()) {
            throw new IllegalStateException("Vodafone Idea returned no total count in its job search response");
        }
        return Integer.parseInt(matcher.group(1));
    }

    private String externalId(String jobUrl) {
        if (jobUrl == null || jobUrl.isBlank()) return "";
        try {
            Matcher matcher = JOB_ID.matcher(URI.create(jobUrl).getPath());
            if (matcher.find()) return matcher.group(1);
        } catch (IllegalArgumentException ignored) {
        }
        Matcher fallback = JOB_ID.matcher(jobUrl);
        return fallback.find() ? fallback.group(1) : "";
    }

    private Instant parseDate(String text) {
        try {
            return LocalDate.parse(text.trim(), LIST_DATE).atStartOfDay(ZoneOffset.UTC).toInstant();
        } catch (DateTimeException e) {
            return null;
        }
    }

    private Instant detailDate(Document detail) {
        Element date = detail.selectFirst("meta[itemprop=datePosted]");
        return date == null ? null : Text.iso(date.attr("content"));
    }
}
