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
public class AdidasConnector implements JobConnector {
    private static final Logger log = LoggerFactory.getLogger(AdidasConnector.class);
    private static final String BASE_URL = "https://careers.adidas-group.com";
    private static final String SEARCH_URL = BASE_URL + "/jobs?location=%5B%5D&sort=date&locale=en&offset=";
    private static final int PAGE_SIZE = 20;
    private static final int MAX_PAGES = 100;
    private static final DateTimeFormatter LIST_DATE = DateTimeFormatter.ofPattern("MMMM d yyyy", Locale.US);
    private static final DateTimeFormatter DETAIL_DATE = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US);
    private static final Pattern TOTAL = Pattern.compile("\\d+");
    private static final Pattern JOB_ID = Pattern.compile("/(\\d+)/?$");
    private static final Pattern LISTING_DATE = Pattern.compile("^(.+?)\\s+-\\s+\\d+\\s*$");

    private final Http http;

    public AdidasConnector(Http http) {
        this.http = http;
    }

    @Override
    public Platform platform() {
        return Platform.ADIDAS;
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
            Document results = Jsoup.parse(http.getText(SEARCH_URL + offset), BASE_URL);
            List<Element> postings = results.select("#jobs li.job-list__job");
            if (page == 0) {
                total = totalJobs(results);
                if ((total + PAGE_SIZE - 1) / PAGE_SIZE > MAX_PAGES) {
                    throw new IllegalStateException("adidas returned an unsupported result count: " + total);
                }
            }
            if (postings.isEmpty() && offset < total) {
                throw new IllegalStateException("adidas returned an empty page before all results were read");
            }

            boolean reachedStalePosting = false;
            for (Element posting : postings) {
                Element link = posting.selectFirst("a.job-list__inner[href]");
                Element titleElement = posting.selectFirst(".job-list__title");
                Element factsElement = posting.selectFirst(".job-list__facts");
                Element dateElement = posting.selectFirst(".number-and-date");
                String title = titleElement == null ? "" : titleElement.text().trim();
                String jobUrl = link == null ? "" : link.absUrl("href");
                if (jobUrl.isBlank() && link != null) {
                    jobUrl = URI.create(BASE_URL).resolve(link.attr("href")).toString();
                }
                String externalId = externalId(jobUrl);
                String location = factsElement == null ? "" : location(factsElement.text());
                Instant postedAt = dateElement == null ? null : parseDate(dateElement.text());

                if (postedAt == null) {
                    log.info("[ADIDAS] company={} | skipping posting={} | reason=missing official posting date",
                            company.name, externalId);
                    continue;
                }
                if (!JobFreshness.isRecent(postedAt, null, cutoff)) {
                    reachedStalePosting = true;
                    break;
                }
                if (externalId.isBlank() || title.isBlank() || location.isBlank()) {
                    log.warn("[ADIDAS WARN] company={} | skipping posting={} | missing id, title, or location",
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
                    Element descriptionElement = detail.selectFirst(".jobDisplayShell [itemprop=description]");
                    if (descriptionElement == null) {
                        descriptionElement = detail.selectFirst(".jobDisplayShell .jobdescription");
                    }
                    String description = descriptionElement == null ? "" : Text.html(descriptionElement.html()).trim();
                    if (description.isBlank()) {
                        log.warn("[ADIDAS WARN] company={} | skipping posting={} | no job description",
                                company.name, externalId);
                        continue;
                    }
                    Instant detailDate = detailDate(detail);
                    if (detailDate != null) postedAt = detailDate;
                    if (!JobFreshness.isRecent(postedAt, null, cutoff)) {
                        log.info("[ADIDAS] company={} | skipping posting={} | postedAt={} | cutoff={} | reason=older than {} days",
                                company.name, externalId, postedAt, cutoff, JobFreshness.days(profile));
                        continue;
                    }
                    jobs.add(new DiscoveredJob(externalId, title, location, jobUrl, description, postedAt));
                } catch (RuntimeException e) {
                    log.warn("[ADIDAS WARN] company={} | skipping posting={} | detail error={}",
                            company.name, externalId, e.getMessage());
                }
            }

            if (reachedStalePosting || offset + postings.size() >= total) break;
        }

        log.info("[ADIDAS] company={} | fetched={}", company.name, jobs.size());
        return jobs;
    }

    private int totalJobs(Document results) {
        Element count = results.selectFirst("#search-result__count-number");
        String countText = count == null ? "" : count.attr("data-count-to");
        Matcher matcher = TOTAL.matcher(countText);
        if (!matcher.find()) {
            throw new IllegalStateException("adidas returned no total count in its job search response");
        }
        return Integer.parseInt(matcher.group());
    }

    private String location(String facts) {
        String[] parts = facts.split("\\s*\\|\\s*", 2);
        return parts.length == 0 ? "" : parts[0].trim();
    }

    private String externalId(String jobUrl) {
        if (jobUrl.isBlank()) return "";
        Matcher matcher = JOB_ID.matcher(URI.create(jobUrl).getPath());
        return matcher.find() ? matcher.group(1) : "";
    }

    private Instant parseDate(String text) {
        Matcher matcher = LISTING_DATE.matcher(text.trim());
        if (!matcher.matches()) return null;
        try {
            return LocalDate.parse(matcher.group(1).trim(), LIST_DATE)
                    .atStartOfDay(ZoneOffset.UTC).toInstant();
        } catch (DateTimeException e) {
            return null;
        }
    }

    private Instant detailDate(Document detail) {
        Element meta = detail.selectFirst("meta[itemprop=datePosted]");
        if (meta != null) {
            Instant parsed = Text.iso(meta.attr("content"));
            if (parsed != null) return parsed;
        }
        Element date = detail.selectFirst("[data-careersite-propertyid=date]");
        if (date == null) return null;
        try {
            return LocalDate.parse(date.text().trim(), DETAIL_DATE).atStartOfDay(ZoneOffset.UTC).toInstant();
        } catch (DateTimeException e) {
            return null;
        }
    }
}
