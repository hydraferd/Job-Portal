package com.jobportal.connector;

import com.fasterxml.jackson.databind.JsonNode;
import com.jobportal.domain.*;
import com.jobportal.service.JobFreshness;
import com.jobportal.service.MatchService;
import java.util.*;
import java.time.Instant;
import org.slf4j.*;
import org.springframework.stereotype.Component;

/** SmartRecruiters public Posting API: https://developers.smartrecruiters.com/docs/posting-api */
@Component
public class SmartRecruitersConnector implements JobConnector {
    private static final Logger log = LoggerFactory.getLogger(SmartRecruitersConnector.class);
    private static final int PAGE = 100, MAX_PAGES = 20;
    private final Http http;
    public SmartRecruitersConnector(Http http) { this.http = http; }
    public Platform platform() { return Platform.SMARTRECRUITERS; }

    public List<DiscoveredJob> fetch(Company c) {
        return fetch(c, Set.of(), Set.of(), Set.of(), null);
    }

    @Override
    public List<DiscoveredJob> fetch(Company c, Set<String> existingExternalIds,
                                     Set<String> missingDescriptionExternalIds) {
        return fetch(c, existingExternalIds, missingDescriptionExternalIds, Set.of(), null);
    }

    @Override
    public List<DiscoveredJob> fetch(Company c, Set<String> existingExternalIds,
                                     Set<String> missingDescriptionExternalIds,
                                     Set<String> staleExternalIds) {
        return fetch(c, existingExternalIds, missingDescriptionExternalIds, staleExternalIds, null);
    }

    @Override
    public List<DiscoveredJob> fetch(Company c, Set<String> existingExternalIds,
                                     Set<String> missingDescriptionExternalIds,
                                     Set<String> staleExternalIds, Profile profile) {
        List<DiscoveredJob> all = new ArrayList<>();
        Instant cutoff = JobFreshness.cutoff(profile);
        for (int page = 0; page < MAX_PAGES; page++) {
            JsonNode root = http.getJson("https://api.smartrecruiters.com/v1/companies/" + c.boardToken
                    + "/postings?limit=" + PAGE + "&offset=" + page * PAGE);
            List<DiscoveredJob> batch = new ArrayList<>();
            for (JsonNode posting : root.path("content")) {
                String id = posting.path("id").asText("");
                if (id.isBlank()) continue;
                Instant postedAt = Text.iso(posting.path("releasedDate").asText(null));
                if (postedAt != null && !JobFreshness.isRecent(postedAt, null, cutoff)) continue;
                if (postedAt == null && staleExternalIds.contains(id)) continue;
                if (existingExternalIds.contains(id) && !missingDescriptionExternalIds.contains(id)) {
                    batch.add(parse(posting, c.boardToken, ""));
                    continue;
                }
                String title = posting.path("name").asText("");
                if (!MatchService.titleCompatible(title, profile)) {
                    if (existingExternalIds.contains(id)) batch.add(parse(posting, c.boardToken, ""));
                    continue;
                }
                try {
                    JsonNode detail = http.getJson("https://api.smartrecruiters.com/v1/companies/"
                            + c.boardToken + "/postings/" + id);
                    String description = description(detail.path("jobAd").path("sections"));
                    if (description.isBlank()) {
                        log.warn("[SMARTRECRUITERS WARN] company={} | skipping posting={} | detail has no job description",
                                c.name, id);
                        continue;
                    }
                    batch.add(parse(posting, c.boardToken, description));
                } catch (RuntimeException e) {
                    log.warn("[SMARTRECRUITERS WARN] company={} | skipping posting={} | detail error={}",
                            c.name, id, e.getMessage());
                }
            }
            all.addAll(batch);
            if (root.path("content").size() < PAGE) break;
        }
        return all;
    }

    List<DiscoveredJob> parse(JsonNode root, String company) {
        List<DiscoveredJob> out = new ArrayList<>();
        for (JsonNode j : root.path("content")) {
            out.add(parse(j, company, j.path("name").asText("")));
        }
        return out;
    }

    private DiscoveredJob parse(JsonNode j, String company, String description) {
        String loc = j.path("location").path("city").asText("");
        String country = j.path("location").path("country").asText("");
        if (!country.isBlank()) loc = loc.isBlank() ? country : loc + ", " + country;
        String id = j.path("id").asText();
        return new DiscoveredJob(id, j.path("name").asText(), loc,
                j.path("postingUrl").asText("https://jobs.smartrecruiters.com/" + company + "/" + id),
                description, Text.iso(j.path("releasedDate").asText(null)));
    }

    private String description(JsonNode sections) {
        StringBuilder text = new StringBuilder();
        sections.fields().forEachRemaining(section -> {
            String value = Text.html(section.getValue().path("text").asText(""));
            if (!value.isBlank()) {
                if (text.length() > 0) text.append('\n');
                text.append(value);
            }
        });
        return text.toString();
    }
}
