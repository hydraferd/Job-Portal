package com.jobportal.connector;

import com.fasterxml.jackson.databind.JsonNode;
import com.jobportal.service.JobFreshness;
import java.time.Instant;
import java.util.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Fetches jobs from free, keyless open third-party remote/global job APIs. */
@Component
public class OpenPortalFetcher {
    private static final Logger log = LoggerFactory.getLogger(OpenPortalFetcher.class);
    private static final int HIMALAYAS_PAGE_SIZE = 20;
    private static final int HIMALAYAS_MAX_PAGES = 5;

    public record OpenPortalJob(String portalName, String externalId, String companyName,
                                String title, String location, String url,
                                String description, Instant postedAt) {}

    public record FetchResult(List<OpenPortalJob> jobs, List<String> errors) {}

    private final Http http;

    public OpenPortalFetcher(Http http) {
        this.http = http;
    }

    public FetchResult fetchAll(Instant freshnessCutoff) {
        List<OpenPortalJob> all = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        fetchSafely("Remotive", () -> parseRemotive(http.getJson("https://remotive.com/api/remote-jobs")), all, errors);
        fetchSafely("Jobicy", () -> parseJobicy(http.getJson("https://jobicy.com/api/v2/remote-jobs?count=100")), all, errors);
        fetchSafely("Himalayas", () -> fetchHimalayas(freshnessCutoff), all, errors);
        fetchSafely("Arbeitnow", () -> parseArbeitnow(http.getJson("https://www.arbeitnow.com/api/job-board-api")), all, errors);
        return new FetchResult(all, errors);
    }

    private void fetchSafely(String portal, java.util.concurrent.Callable<List<OpenPortalJob>> call,
                             List<OpenPortalJob> out, List<String> errors) {
        try {
            List<OpenPortalJob> found = call.call();
            out.addAll(found);
            log.info("[OPEN PORTAL] portal={} | fetched={}", portal, found.size());
        } catch (Exception e) {
            String msg = portal + ": " + e.getMessage();
            errors.add(msg);
            log.warn("[OPEN PORTAL WARN] portal={} | error={}", portal, e.getMessage());
        }
    }

    List<OpenPortalJob> parseRemotive(JsonNode root) {
        List<OpenPortalJob> out = new ArrayList<>();
        for (JsonNode job : root.path("jobs")) {
            String id = job.path("id").asText("");
            String title = job.path("title").asText("");
            String url = job.path("url").asText("");
            if (id.isBlank() || title.isBlank() || url.isBlank()) continue;
            String rawLoc = job.path("candidate_required_location").asText("");
            String loc = formatRemoteLocation(rawLoc, true);
            out.add(new OpenPortalJob(
                    "Remotive", id, job.path("company_name").asText(""), title, loc, url,
                    Text.html(job.path("description").asText("")),
                    Text.iso(job.path("publication_date").asText(null))));
        }
        return out;
    }

    List<OpenPortalJob> parseJobicy(JsonNode root) {
        List<OpenPortalJob> out = new ArrayList<>();
        for (JsonNode job : root.path("jobs")) {
            String id = job.path("id").asText("");
            String title = job.path("jobTitle").asText("");
            String url = job.path("url").asText("");
            if (id.isBlank() || title.isBlank() || url.isBlank()) continue;
            String rawLoc = job.path("jobGeo").asText("");
            String loc = formatRemoteLocation(rawLoc, true);
            String desc = Text.html(job.path("jobDescription").asText(""));
            if (desc.isBlank()) desc = Text.html(job.path("jobExcerpt").asText(""));
            out.add(new OpenPortalJob(
                    "Jobicy", id, job.path("companyName").asText(""), title, loc, url,
                    desc, Text.iso(job.path("pubDate").asText(null))));
        }
        return out;
    }

    private List<OpenPortalJob> fetchHimalayas(Instant freshnessCutoff) {
        List<OpenPortalJob> out = new ArrayList<>();
        for (int page = 0; page < HIMALAYAS_MAX_PAGES; page++) {
            JsonNode root = http.getJson("https://himalayas.app/jobs/api?limit=" + HIMALAYAS_PAGE_SIZE
                    + "&offset=" + (page * HIMALAYAS_PAGE_SIZE));
            List<OpenPortalJob> batch = parseHimalayas(root);
            if (batch.isEmpty()) break;
            out.addAll(batch);
            boolean anyRecent = batch.stream()
                    .anyMatch(j -> j.postedAt() == null || JobFreshness.isRecent(j.postedAt(), null, freshnessCutoff));
            if (!anyRecent || batch.size() < HIMALAYAS_PAGE_SIZE) break;
        }
        return out;
    }

    List<OpenPortalJob> parseHimalayas(JsonNode root) {
        List<OpenPortalJob> out = new ArrayList<>();
        for (JsonNode job : root.path("jobs")) {
            String id = job.path("guid").asText("");
            String title = job.path("title").asText("");
            String url = job.path("applicationLink").asText("");
            if (url.isBlank()) url = id;
            if (id.isBlank() || title.isBlank() || url.isBlank()) continue;
            List<String> locs = new ArrayList<>();
            for (JsonNode item : job.path("locationRestrictions")) {
                String val = item.asText("").trim();
                if (!val.isBlank()) locs.add(val);
            }
            String loc = formatRemoteLocation(locs.isEmpty() ? "Worldwide" : String.join(", ", locs), true);
            Instant postedAt = epochSeconds(job.path("pubDate").asLong(0));
            String desc = Text.html(job.path("description").asText(""));
            if (desc.isBlank()) desc = Text.html(job.path("excerpt").asText(""));
            out.add(new OpenPortalJob(
                    "Himalayas", id, job.path("companyName").asText(""), title, loc, url, desc, postedAt));
        }
        return out;
    }

    List<OpenPortalJob> parseArbeitnow(JsonNode root) {
        List<OpenPortalJob> out = new ArrayList<>();
        for (JsonNode job : root.path("data")) {
            String id = job.path("slug").asText("");
            String title = job.path("title").asText("");
            String url = job.path("url").asText("");
            if (id.isBlank() || title.isBlank() || url.isBlank()) continue;
            String rawLoc = job.path("location").asText("");
            boolean remote = job.path("remote").asBoolean(false);
            String loc = formatRemoteLocation(rawLoc, remote);
            out.add(new OpenPortalJob(
                    "Arbeitnow", id, job.path("company_name").asText(""), title, loc, url,
                    Text.html(job.path("description").asText("")),
                    epochSeconds(job.path("created_at").asLong(0))));
        }
        return out;
    }

    static Instant epochSeconds(long seconds) {
        return seconds > 0 ? Instant.ofEpochSecond(seconds) : null;
    }

    static String formatRemoteLocation(String rawLocation, boolean remote) {
        String trimmed = rawLocation == null ? "" : rawLocation.trim();
        if (!remote) return trimmed;
        if (trimmed.isBlank()) return "Remote";
        if (trimmed.toLowerCase(Locale.ROOT).contains("remote")) return trimmed;
        return trimmed + ", Remote";
    }
}
