package com.jobportal.connector;

import com.jobportal.domain.*;
import com.jobportal.service.JobFreshness;
import com.jobportal.service.MatchService;
import java.net.URI;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;

/** Public NTT DATA SuccessFactors job search. */
@Component
public class NttDataConnector implements JobConnector {
    public static final String CAREERS_URL =
            "https://careers-inc.nttdata.com/default/go/View-All-Jobs/3020100/";
    private static final Logger log = LoggerFactory.getLogger(NttDataConnector.class);
    private static final int PAGE_SIZE = 25;
    private static final int MAX_PAGES = 20;
    private static final Pattern JOB_ID = Pattern.compile("/(\\d+)/?$");
    private static final DateTimeFormatter POSTING_DATE =
            DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US);
    private static final String SORT = "?q=&sortColumn=referencedate&sortDirection=desc";
    private final Http http;

    public NttDataConnector(Http http) {
        this.http = http;
    }

    @Override
    public Platform platform() {
        return Platform.NTT_DATA;
    }

    @Override
    public List<DiscoveredJob> fetch(Company company) {
        return fetch(company, Set.of(), Set.of(), Set.of(), null);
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

        for (int pageNumber = 0; pageNumber < MAX_PAGES; pageNumber++) {
            int offset = pageNumber * PAGE_SIZE;
            String pageUrl = CAREERS_URL + (offset == 0 ? "" : offset + "/") + SORT;
            Document page = Jsoup.parse(http.getText(pageUrl), pageUrl);
            Elements postings = page.select("#searchresults tbody tr.data-row");
            if (postings.isEmpty()) break;

            boolean allPostingsStale = true;
            boolean hasPostingDate = false;
            for (Element posting : postings) {
                Element titleLink = posting.selectFirst("a.jobTitle-link");
                String title = titleLink == null ? "" : titleLink.text().trim();
                String jobUrl = officialJobUrl(titleLink == null ? "" : titleLink.attr("href"));
                String externalId = jobId(jobUrl);
                String location = posting.select(".colLocation .jobLocation").text().trim();
                Instant postedAt = parsePostingDate(posting.select(".colDate .jobDate").text());

                if (externalId.isBlank() || title.isBlank() || jobUrl.isBlank()) {
                    log.warn("[NTT_DATA WARN] company={} | skipping malformed listing on page={}",
                            company.name, pageNumber + 1);
                    allPostingsStale = false;
                    continue;
                }
                boolean recent = postedAt != null && JobFreshness.isRecent(postedAt, null, cutoff);
                if (postedAt == null || recent) allPostingsStale = false;
                if (postedAt != null) hasPostingDate = true;
                if (!recent) {
                    if (existingExternalIds.contains(externalId)) {
                        jobs.add(new DiscoveredJob(externalId, title, location, jobUrl, "", postedAt));
                    }
                    continue;
                }
                if (existingExternalIds.contains(externalId)
                        && !missingDescriptionExternalIds.contains(externalId)) {
                    jobs.add(new DiscoveredJob(externalId, title, location, jobUrl, "", postedAt));
                    continue;
                }
                if (!MatchService.titleCompatible(title, profile)) continue;

                try {
                    Document detail = Jsoup.parse(http.getText(jobUrl), jobUrl);
                    Element descriptionElement = detail.selectFirst("span.jobdescription[itemprop=description]");
                    if (descriptionElement == null) {
                        log.warn("[NTT_DATA WARN] company={} | posting={} | missing description",
                                company.name, externalId);
                        continue;
                    }
                    String description = trimCompanyOverview(descriptionElement.text());
                    if (!description.isBlank()) {
                        jobs.add(new DiscoveredJob(externalId, title, location, jobUrl, description, postedAt));
                    }
                } catch (RestClientException e) {
                    log.warn("[NTT_DATA WARN] company={} | posting={} | detail error={}",
                            company.name, externalId, e.getMessage());
                }
            }

            if (hasPostingDate && allPostingsStale) {
                log.info("[NTT_DATA] company={} | stopping at stale page={} | cutoff={}",
                        company.name, pageNumber + 1, cutoff);
                break;
            }
        }

        log.info("[NTT_DATA] company={} | fetched={}", company.name, jobs.size());
        return jobs;
    }

    static Instant parsePostingDate(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return LocalDate.parse(value.trim(), POSTING_DATE).atStartOfDay(ZoneOffset.UTC).toInstant();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private String officialJobUrl(String href) {
        try {
            URI uri = URI.create(CAREERS_URL).resolve(href);
            if (!"https".equalsIgnoreCase(uri.getScheme())
                    || !"careers-inc.nttdata.com".equalsIgnoreCase(uri.getHost())
                    || uri.getPath() == null || !uri.getPath().startsWith("/job/")) return "";
            return URI.create(uri.getScheme() + "://" + uri.getAuthority() + uri.getPath()).toString();
        } catch (IllegalArgumentException e) {
            return "";
        }
    }

    private String jobId(String jobUrl) {
        if (jobUrl.isBlank()) return "";
        Matcher matcher = JOB_ID.matcher(URI.create(jobUrl).getPath());
        return matcher.find() ? matcher.group(1) : "";
    }

    private String trimCompanyOverview(String description) {
        String lower = description.toLowerCase(Locale.ROOT);
        int overview = lower.indexOf("about ntt data");
        return overview < 0 ? description : description.substring(0, overview).trim();
    }
}
