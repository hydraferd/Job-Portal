package com.jobportal.connector;

import com.fasterxml.jackson.databind.JsonNode;
import com.jobportal.domain.*;
import com.jobportal.service.JobFreshness;
import com.jobportal.service.MatchService;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.*;
import org.jsoup.parser.Parser;
import org.slf4j.*;
import org.springframework.stereotype.Component;

/** MakeMyTrip's public, read-only careers API. */
@Component
public class MakeMyTripConnector implements JobConnector {
    private static final Logger log = LoggerFactory.getLogger(MakeMyTripConnector.class);
    private static final String JOBS_URL = "https://careers.makemytrip.com/api/jobs";
    private static final String DETAILS_URL = "https://careers.makemytrip.com/api/jobDetails?jobId=";
    private static final int LISTING_MAX_RETRIES = 1;
    private static final DateTimeFormatter CREATED_AT =
            DateTimeFormatter.ofPattern("dd-MM-yyyy HH:mm:ss", Locale.ROOT);
    private static final ZoneId INDIA_ZONE = ZoneId.of("Asia/Kolkata");

    private final Http http;

    public MakeMyTripConnector(Http http) {
        this.http = http;
    }

    @Override
    public Platform platform() {
        return Platform.MAKEMYTRIP;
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
                                     Set<String> staleExternalIds) {
        return fetch(company, existingExternalIds, missingDescriptionExternalIds, staleExternalIds, null);
    }

    @Override
    public List<DiscoveredJob> fetch(Company company, Set<String> existingExternalIds,
                                     Set<String> missingDescriptionExternalIds,
                                     Set<String> staleExternalIds, Profile profile) {
        JsonNode root = http.getJson(JOBS_URL, LISTING_MAX_RETRIES);
        JsonNode postings = root == null ? null : root.path("allJobs");
        if (postings == null || !postings.isArray()) {
            throw new IllegalStateException("MakeMyTrip returned an invalid jobs response");
        }

        Instant cutoff = JobFreshness.cutoff(profile);
        List<DiscoveredJob> jobs = new ArrayList<>();
        for (JsonNode posting : postings) {
            String id = value(posting, "job_id");
            String title = value(posting, "job_title");
            Instant postedAt = parseCreatedAt(value(posting, "job_created_timestamp"));
            if (id.isBlank() || title.isBlank() || postedAt == null) {
                log.warn("[MAKEMYTRIP WARN] company={} | skipping posting={} | missing id, title or valid creation date",
                        company.name, id);
                continue;
            }
            if (!JobFreshness.isRecent(postedAt, null, cutoff)) continue;

            String url = "https://careers.makemytrip.com/prod/opportunity/" + id + "/"
                    + title.toLowerCase(Locale.ROOT).replaceAll("[/\\s]+", "-");
            if (existingExternalIds.contains(id) && !missingDescriptionExternalIds.contains(id)) {
                jobs.add(new DiscoveredJob(id, title, location(posting), url, "", postedAt));
                continue;
            }
            if (!MatchService.titleCompatible(title, profile)) {
                if (existingExternalIds.contains(id)) {
                    jobs.add(new DiscoveredJob(id, title, location(posting), url, "", postedAt));
                }
                continue;
            }

            try {
                JsonNode detailsResponse = http.getJson(DETAILS_URL
                        + URLEncoder.encode(id, StandardCharsets.UTF_8));
                JsonNode details = detailsResponse == null ? null : detailsResponse.path("data");
                if (detailsResponse == null || detailsResponse.path("status").asInt(0) != 1
                        || details == null || !details.path("job_status").asText("").equalsIgnoreCase("OPEN")) {
                    log.warn("[MAKEMYTRIP WARN] company={} | skipping posting={} | job details unavailable or not open",
                            company.name, id);
                    continue;
                }

                String encodedDescription = value(details, "job_decription");
                String description = Text.html(Parser.unescapeEntities(encodedDescription, false));
                if (description.isBlank()) {
                    log.warn("[MAKEMYTRIP WARN] company={} | skipping posting={} | detail has no job description",
                            company.name, id);
                    continue;
                }
                String minimumExperience = value(details, "experience_from");
                if (!minimumExperience.isBlank() && !minimumExperience.equals("0")) {
                    description = "Experience: " + minimumExperience
                            + (value(details, "experience_to").isBlank()
                            ? " years" : " - " + value(details, "experience_to") + " years")
                            + "\n" + description;
                }
                jobs.add(new DiscoveredJob(id, title, location(details), url, description, postedAt));
            } catch (RuntimeException e) {
                log.warn("[MAKEMYTRIP WARN] company={} | skipping posting={} | detail error={}",
                        company.name, id, e.getMessage());
            }
        }

        log.info("[MAKEMYTRIP] company={} | fetched={} | sourceListings={}",
                company.name, jobs.size(), postings.size());
        return jobs;
    }

    private Instant parseCreatedAt(String value) {
        if (value.isBlank()) return null;
        try {
            return LocalDateTime.parse(value, CREATED_AT).atZone(INDIA_ZONE).toInstant();
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private String location(JsonNode posting) {
        String cities = join(posting.path("location_city"));
        if (!cities.isBlank()) {
            String country = value(posting, "location_country");
            return country.isBlank() ? cities : cities + ", " + country;
        }
        return join(posting.path("location"));
    }

    private String join(JsonNode values) {
        if (values == null || !values.isArray()) return "";
        List<String> parts = new ArrayList<>();
        values.forEach(value -> {
            String part = value.asText("").trim();
            if (!part.isBlank()) parts.add(part);
        });
        return String.join(", ", parts);
    }

    private String value(JsonNode node, String field) {
        return node.path(field).asText("").trim();
    }
}
