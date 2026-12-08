package com.jobportal.connector;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobportal.domain.Company;
import com.jobportal.domain.Platform;
import com.jobportal.domain.Profile;
import com.jobportal.service.JobFreshness;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.DateTimeParseException;
import java.util.*;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.jsoup.parser.Parser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class CiscoConnector implements JobConnector {
    private static final Logger log = LoggerFactory.getLogger(CiscoConnector.class);
    private static final String BASE_URL = "https://careers.cisco.com/global/en";
    private static final int PAGE_SIZE = 10;
    private static final int MAX_PAGES = 20;
    private static final DateTimeFormatter COMPACT_OFFSET_DATE_TIME =
            new DateTimeFormatterBuilder()
                    .append(DateTimeFormatter.ISO_LOCAL_DATE_TIME)
                    .appendOffset("+HHMM", "Z")
                    .toFormatter(Locale.ROOT);

    private final Http http;
    private final ObjectMapper mapper;

    public CiscoConnector(Http http, ObjectMapper mapper) {
        this.http = http;
        this.mapper = mapper;
    }

    @Override
    public Platform platform() {
        return Platform.CISCO;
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
        int total = 0;

        for (int page = 0; page < MAX_PAGES; page++) {
            int offset = page * PAGE_SIZE;
            SearchPage results = parseSearchPage(http.getText(searchUrl(offset)));
            if (page == 0) total = results.totalHits();
            if (results.jobs().isEmpty() && offset < total) {
                throw new IllegalStateException("Cisco returned an empty page before all results were read");
            }

            for (CiscoListing listing : results.jobs()) {
                if (listing.externalId().isBlank() || listing.title().isBlank()) {
                    log.warn("[CISCO WARN] company={} | skipping listing={} | missing id or title",
                            company.name, listing.externalId());
                    continue;
                }
                if (listing.postedAt() == null) {
                    log.warn("[CISCO WARN] company={} | skipping listing={} | missing valid posting date",
                            company.name, listing.externalId());
                    continue;
                }
                if (!JobFreshness.isRecent(listing.postedAt(), null, cutoff)) continue;

                if (existingExternalIds.contains(listing.externalId())
                        && !missingDescriptionExternalIds.contains(listing.externalId())) {
                    jobs.add(new DiscoveredJob(listing.externalId(), listing.title(), listing.location(),
                            listing.url(), "", listing.postedAt()));
                    continue;
                }

                try {
                    JobDetail detail = parseDetail(http.getText(listing.url()));
                    Instant postedAt = later(listing.postedAt(), detail.postedAt());
                    if (!JobFreshness.isRecent(postedAt, null, cutoff)) continue;
                    if (detail.description().isBlank()) {
                        log.warn("[CISCO WARN] company={} | skipping listing={} | detail has no job description",
                                company.name, listing.externalId());
                        continue;
                    }
                    String title = detail.title().isBlank() ? listing.title() : detail.title();
                    String location = detail.location().isBlank() ? listing.location() : detail.location();
                    jobs.add(new DiscoveredJob(listing.externalId(), title, location, listing.url(),
                            detail.description(), postedAt));
                } catch (RuntimeException e) {
                    log.warn("[CISCO WARN] company={} | skipping listing={} | detail error={}",
                            company.name, listing.externalId(), e.getMessage());
                }
            }

            if (offset + results.jobs().size() >= total) break;
        }

        log.info("[CISCO] company={} | fetched={} | windowListings={} | sourceListings={}",
                company.name, jobs.size(), PAGE_SIZE * MAX_PAGES, total);
        return jobs;
    }

    SearchPage parseSearchPage(String html) {
        int marker = html.indexOf("phApp.ddo");
        int start = marker < 0 ? -1 : html.indexOf('{', marker);
        int end = matchingObjectEnd(html, start);
        if (start < 0 || end < 0) {
            throw new IllegalStateException("Cisco returned no embedded search results");
        }

        JsonNode root;
        try {
            root = mapper.readTree(html.substring(start, end));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cisco returned invalid embedded search results", e);
        }
        JsonNode eager = root.path("eagerLoadRefineSearch");
        JsonNode listings = eager.path("data").path("jobs");
        int total = eager.path("totalHits").asInt(-1);
        if (!listings.isArray() || total < 0) {
            throw new IllegalStateException("Cisco returned an incomplete search response");
        }

        List<CiscoListing> parsed = new ArrayList<>();
        for (JsonNode listing : listings) {
            String id = value(listing, "jobSeqNo");
            if (id.isBlank()) id = value(listing, "reqId");
            String title = value(listing, "title");
            String location = listingLocation(listing);
            Instant postedAt = parseDate(value(listing, "postedDate"));
            String url = jobUrl(id, title);
            parsed.add(new CiscoListing(id, title, location, url, postedAt));
        }
        return new SearchPage(total, parsed);
    }

    JobDetail parseDetail(String html) {
        JsonNode posting = null;
        for (Element script : Jsoup.parse(html).select("script[type=application/ld+json]")) {
            try {
                posting = findJobPosting(mapper.readTree(script.data()));
            } catch (JsonProcessingException e) {
                log.warn("[CISCO WARN] ignoring invalid JSON-LD block: {}", e.getOriginalMessage());
            }
            if (posting != null) break;
        }
        if (posting == null) {
            throw new IllegalStateException("Cisco job detail has no JobPosting JSON-LD");
        }

        String title = value(posting, "title");
        String description = Text.html(Parser.unescapeEntities(value(posting, "description"), false)).trim();
        String location = detailLocation(posting.path("jobLocation"));
        Instant postedAt = parseDate(value(posting, "datePosted"));
        return new JobDetail(title, location, description, postedAt);
    }

    private String searchUrl(int offset) {
        return BASE_URL + "/search-results?from=" + offset + "&s=1";
    }

    private String jobUrl(String id, String title) {
        String slug = title.replaceAll("[^A-Za-z0-9]+", "-").replaceAll("^-|-$", "");
        return BASE_URL + "/job/" + id + "/" + (slug.isBlank() ? id : slug);
    }

    private int matchingObjectEnd(String text, int start) {
        if (start < 0) return -1;
        int depth = 0;
        boolean quoted = false;
        boolean escaped = false;
        for (int i = start; i < text.length(); i++) {
            char current = text.charAt(i);
            if (quoted) {
                if (escaped) escaped = false;
                else if (current == '\\') escaped = true;
                else if (current == '"') quoted = false;
            } else if (current == '"') {
                quoted = true;
            } else if (current == '{') {
                depth++;
            } else if (current == '}' && --depth == 0) {
                return i + 1;
            }
        }
        return -1;
    }

    private JsonNode findJobPosting(JsonNode node) {
        if (node.isArray()) {
            for (JsonNode child : node) {
                JsonNode posting = findJobPosting(child);
                if (posting != null) return posting;
            }
            return null;
        }
        if (!node.isObject()) return null;
        JsonNode type = node.path("@type");
        if (type.isTextual() && type.asText().equals("JobPosting")) return node;
        if (type.isArray()) {
            for (JsonNode value : type) {
                if (value.asText().equals("JobPosting")) return node;
            }
        }
        for (JsonNode child : node) {
            JsonNode posting = findJobPosting(child);
            if (posting != null) return posting;
        }
        return null;
    }

    private String listingLocation(JsonNode listing) {
        JsonNode locations = listing.path("multi_location");
        if (locations.isArray()) {
            LinkedHashSet<String> values = new LinkedHashSet<>();
            locations.forEach(location -> {
                String value = location.asText("").trim();
                if (!value.isBlank()) values.add(value);
            });
            if (!values.isEmpty()) return String.join("; ", values);
        }
        return value(listing, "location");
    }

    private String detailLocation(JsonNode locations) {
        LinkedHashSet<String> values = new LinkedHashSet<>();
        List<JsonNode> entries = new ArrayList<>();
        if (locations.isArray()) locations.forEach(entries::add);
        else if (!locations.isMissingNode() && !locations.isNull()) entries.add(locations);
        for (JsonNode location : entries) {
            JsonNode address = location.path("address");
            List<String> parts = new ArrayList<>();
            addIfPresent(parts, value(address, "addressLocality"));
            addIfPresent(parts, value(address, "addressRegion"));
            String country = address.path("addressCountry").isTextual()
                    ? value(address, "addressCountry") : value(address.path("addressCountry"), "name");
            addIfPresent(parts, country);
            if (!parts.isEmpty()) values.add(String.join(", ", parts));
        }
        return String.join("; ", values);
    }

    private void addIfPresent(List<String> values, String value) {
        if (!value.isBlank()) values.add(value);
    }

    private Instant parseDate(String value) {
        if (value.isBlank()) return null;
        try {
            return OffsetDateTime.parse(value).toInstant();
        } catch (DateTimeParseException ignored) {
            try {
                return OffsetDateTime.parse(value, COMPACT_OFFSET_DATE_TIME).toInstant();
            } catch (DateTimeParseException ignoredCompact) {
                return Text.iso(value);
            }
        }
    }

    private Instant later(Instant first, Instant second) {
        if (first == null) return second;
        if (second == null) return first;
        return first.isAfter(second) ? first : second;
    }

    private String value(JsonNode node, String field) {
        return node.path(field).asText("").trim();
    }

    record SearchPage(int totalHits, List<CiscoListing> jobs) {}
    record CiscoListing(String externalId, String title, String location, String url, Instant postedAt) {}
    record JobDetail(String title, String location, String description, Instant postedAt) {}
}
