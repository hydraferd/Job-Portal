package com.jobportal.connector;

import com.fasterxml.jackson.databind.JsonNode;
import com.jobportal.domain.*;
import com.jobportal.service.MatchService;
import com.jobportal.service.JobFreshness;
import java.net.URI;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.slf4j.*;
import org.springframework.stereotype.Component;

/** Capgemini India public job-search feed, with posting dates read from official job pages. */
@Component
public class CapgeminiConnector implements JobConnector {
    private static final Logger log = LoggerFactory.getLogger(CapgeminiConnector.class);
    private static final String SEARCH_URL = "https://cg-jobstream-api.azurewebsites.net/api/job-search";
    private static final int PAGE_SIZE = 100;
    private static final int MAX_PAGES = 20;

    private final Http http;
    private final Map<String, Instant> recentlyVerifiedStale = new ConcurrentHashMap<>();

    public CapgeminiConnector(Http http) { this.http = http; }

    @Override
    public Platform platform() { return Platform.CAPGEMINI; }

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
                                     Set<String> staleExternalIds) {
        return fetch(company, existingExternalIds, missingDescriptionExternalIds, staleExternalIds, null);
    }

    @Override
    public List<DiscoveredJob> fetch(Company company, Set<String> existingExternalIds,
                                     Set<String> missingDescriptionExternalIds,
                                     Set<String> staleExternalIds, Profile profile) {
        List<DiscoveredJob> jobs = new ArrayList<>();
        Instant cutoff = JobFreshness.cutoff(profile);
        recentlyVerifiedStale.entrySet().removeIf(entry -> !entry.getValue().isAfter(cutoff));
        int total = -1;

        for (int page = 1; page <= MAX_PAGES; page++) {
            JsonNode result = http.getJson(SEARCH_URL + "?country_code=in-en&page=" + page + "&size=" + PAGE_SIZE);
            JsonNode postings = result == null ? null : result.path("data");
            if (postings == null || !postings.isArray()) {
                throw new IllegalStateException("Capgemini returned an invalid jobs response for page=" + page);
            }
            if (page == 1) {
                total = result.path("count").asInt(-1);
                if (total < 0) throw new IllegalStateException("Capgemini jobs response is missing its result count");
                if ((total + PAGE_SIZE - 1) / PAGE_SIZE > MAX_PAGES) {
                    throw new IllegalStateException("Capgemini result count exceeds the supported page limit: " + total);
                }
            }
            if (postings.isEmpty()) {
                if (page * PAGE_SIZE < total) {
                    throw new IllegalStateException("Capgemini returned an empty page before all results were read");
                }
                break;
            }

            for (JsonNode posting : postings) {
                String externalId = value(posting, "id");
                String title = value(posting, "title");
                String location = location(posting);
                String jobUrl = value(posting, "apply_job_url");
                if (externalId.isBlank() || title.isBlank() || !isOfficialJobUrl(jobUrl)) {
                    log.warn("[CAPGEMINI WARN] company={} | skipping posting={} | invalid id, title, or job URL",
                            company.name, externalId);
                    continue;
                }
                Instant updatedAt = Text.iso(value(posting, "updated_at"));
                boolean needsDetailRefresh = missingDescriptionExternalIds.contains(externalId);
                if (staleExternalIds.contains(externalId)) continue;
                if (existingExternalIds.contains(externalId) && !needsDetailRefresh) {
                    jobs.add(new DiscoveredJob(externalId, title, location, jobUrl, "", null));
                    continue;
                }
                Instant staleCheckedAt = recentlyVerifiedStale.get(externalId);
                if (staleCheckedAt != null && staleCheckedAt.isAfter(cutoff)) continue;
                if (updatedAt != null && updatedAt.isBefore(cutoff) && !needsDetailRefresh) continue;
                if (!MatchService.titleCompatible(title, profile)) continue;

                String description = Text.html(value(posting, "description"));
                if (description.isBlank()) {
                    log.warn("[CAPGEMINI WARN] company={} | skipping posting={} | no job description",
                            company.name, externalId);
                    continue;
                }
                Instant postedAt;
                try {
                    postedAt = postingDate(http.getText(jobUrl));
                } catch (Exception e) {
                    log.warn("[CAPGEMINI WARN] company={} | skipping posting={} | detail error={}",
                            company.name, externalId, e.getMessage());
                    continue;
                }
                if (postedAt == null) {
                    log.info("[CAPGEMINI] company={} | skipping posting={} | missing official posting date",
                            company.name, externalId);
                    continue;
                }
                if (!JobFreshness.isRecent(postedAt, null, cutoff)) {
                    recentlyVerifiedStale.put(externalId, Instant.now());
                    if (existingExternalIds.contains(externalId)) {
                        jobs.add(new DiscoveredJob(externalId, title, location, jobUrl, "", postedAt));
                    }
                    continue;
                }
                jobs.add(new DiscoveredJob(externalId, title, location, jobUrl, description, postedAt));
            }

            if (page * PAGE_SIZE >= total) break;
        }

        log.info("[CAPGEMINI] company={} | fetched={}", company.name, jobs.size());
        return jobs;
    }

    private String value(JsonNode node, String field) {
        return node.path(field).asText("").trim();
    }

    private String location(JsonNode posting) {
        String location = value(posting, "location");
        return location.isBlank() ? "India" : location + ", India";
    }

    private boolean isOfficialJobUrl(String value) {
        try {
            URI uri = URI.create(value);
            return "https".equalsIgnoreCase(uri.getScheme())
                    && "careers.capgemini.com".equalsIgnoreCase(uri.getHost())
                    && uri.getPath() != null
                    && uri.getPath().startsWith("/job/");
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private Instant postingDate(String html) {
        Document document = Jsoup.parse(html);
        Element date = document.selectFirst("meta[itemprop=datePosted]");
        return date == null ? null : Text.iso(date.attr("content"));
    }
}
