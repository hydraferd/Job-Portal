package com.jobportal.connector;

import com.fasterxml.jackson.databind.JsonNode;
import com.jobportal.domain.*;
import com.jobportal.service.JobFreshness;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import org.slf4j.*;
import org.springframework.stereotype.Component;

/** Infosys public career-search feed for verified Indian source IDs. */
@Component
public class InfosysConnector implements JobConnector {
    private static final Logger log = LoggerFactory.getLogger(InfosysConnector.class);
    private static final String SEARCH_URL =
            "https://intapgateway.infosysapps.com/careersci/search/intapjbsrch/getCareerSearchJobs";
    private static final List<String> SOURCE_IDS = List.of("1", "41");

    private final Http http;

    public InfosysConnector(Http http) { this.http = http; }

    @Override
    public Platform platform() { return Platform.INFOSYS; }

    @Override
    public List<DiscoveredJob> fetch(Company company) {
        return fetch(company, Set.of(), Set.of(), Set.of());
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
        for (String sourceId : SOURCE_IDS) {
            JsonNode postings = http.getJson(SEARCH_URL + "?sourceId=" + sourceId + "&searchText=ALL");
            if (postings == null || !postings.isArray()) {
                throw new IllegalStateException("Infosys returned an invalid jobs response for sourceId=" + sourceId);
            }
            for (JsonNode posting : postings) {
                String referenceCode = value(posting, "referenceCode");
                String postingId = value(posting, "postingId");
                String externalId = sourceId + ":" + (postingId.isBlank() ? referenceCode : postingId);
                String title = value(posting, "postingTitle");
                Instant postedAt = Text.iso(value(posting, "createdOn"));
                if (referenceCode.isBlank() || externalId.endsWith(":") || title.isBlank()
                        || postedAt == null) {
                    log.warn("[INFOSYS WARN] company={} | skipping posting={} | missing reference, id, title or valid posting date",
                            company.name, externalId);
                    continue;
                }
                String jobUrl = "https://career.infosys.com/jobs/jobDesc?jobReferenceCode="
                        + URLEncoder.encode(referenceCode, StandardCharsets.UTF_8)
                        + "&sourceId=" + sourceId;
                if (!JobFreshness.isRecent(postedAt, null, cutoff)) {
                    if (existingExternalIds.contains(externalId)) {
                        jobs.add(new DiscoveredJob(externalId, title, location(posting), jobUrl, "", postedAt));
                    }
                    continue;
                }
                if (existingExternalIds.contains(externalId)
                        && !missingDescriptionExternalIds.contains(externalId)) {
                    jobs.add(new DiscoveredJob(externalId, title, location(posting), jobUrl, "", postedAt));
                    continue;
                }
                String description = description(posting);
                if (description.isBlank()) {
                    log.warn("[INFOSYS WARN] company={} | skipping posting={} | missing description",
                            company.name, externalId);
                    continue;
                }
                jobs.add(new DiscoveredJob(externalId, title, location(posting), jobUrl, description, postedAt));
            }
        }
        log.info("[INFOSYS] company={} | fetched={}", company.name, jobs.size());
        return jobs;
    }

    private String description(JsonNode posting) {
        StringBuilder text = new StringBuilder();
        int minimumExperience = posting.path("minExperienceLevel").asInt(0);
        if (minimumExperience > 0) append(text, "Minimum experience: " + minimumExperience + " years");
        append(text, labeled("Responsibilities", value(posting, "rolesResponsibilities")));
        append(text, labeled("Additional responsibilities", value(posting, "additionalResponsibility")));
        append(text, labeled("Technical requirements", value(posting, "technicalRequirement")));
        append(text, labeled("Preferred skills", value(posting, "preferredSkills")));
        append(text, labeled("Generic skills", value(posting, "genericSkills")));
        append(text, labeled("Education", value(posting, "educationalRequirement")));
        append(text, labeled("Functional area", value(posting, "functionalArea")));
        append(text, labeled("Description", value(posting, "postingDescription")));
        return text.toString();
    }

    private String location(JsonNode posting) {
        Set<String> values = new LinkedHashSet<>();
        add(values, value(posting, "location"));
        add(values, value(posting, "country"));
        return String.join(", ", values);
    }

    private String value(JsonNode node, String field) {
        return node.path(field).asText("").trim();
    }

    private String labeled(String label, String value) {
        return value.isBlank() ? "" : label + ": " + value;
    }

    private void append(StringBuilder text, String value) {
        if (value.isBlank()) return;
        if (text.length() > 0) text.append('\n');
        text.append(value);
    }

    private void add(Set<String> values, String value) {
        if (!value.isBlank()) values.add(value);
    }
}
