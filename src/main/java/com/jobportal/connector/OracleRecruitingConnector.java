package com.jobportal.connector;

import com.fasterxml.jackson.databind.JsonNode;
import com.jobportal.domain.Company;
import com.jobportal.domain.Platform;
import com.jobportal.domain.Profile;
import com.jobportal.service.JobFreshness;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

@Component
public class OracleRecruitingConnector implements JobConnector {
    private static final Logger log = LoggerFactory.getLogger(OracleRecruitingConnector.class);
    private static final int PAGE_SIZE = 25;
    private static final int MAX_PAGES = 12;
    private static final Pattern SITE_PATH = Pattern.compile(
            "/hcmUI/CandidateExperience/([^/]+)/sites/([^/]+)(?:/|$)", Pattern.CASE_INSENSITIVE);
    private static final String EXPAND = "requisitionList.workLocation,requisitionList.otherWorkLocations,"
            + "requisitionList.secondaryLocations,flexFieldsFacet.values,requisitionList.requisitionFlexFields";
    private static final String FACETS = "WORK_LOCATIONS%3BWORKPLACE_TYPES%3BTITLES%3BCATEGORIES%3B"
            + "ORGANIZATIONS%3BPOSTING_DATES%3BFLEX_FIELDS%3BLOCATIONS";

    private final RestClient rest = RestClient.builder()
            .defaultHeader("User-Agent", "JobPortalBot/0.1 (personal job search)")
            .defaultHeader("Accept", MediaType.APPLICATION_JSON_VALUE)
            .build();
    @Override
    public Platform platform() {
        return Platform.ORACLE_RECRUITING;
    }

    private record OracleSite(String apiRoot, String siteNumber, String language, String location) {}

    private OracleSite parseSite(String careersUrl) {
        if (careersUrl == null || careersUrl.isBlank()) {
            throw new IllegalArgumentException("Careers URL must be a public Oracle Candidate Experience jobs URL");
        }
        URI uri = URI.create(careersUrl.trim());
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                || !uri.getHost().toLowerCase(Locale.ROOT).endsWith(".oraclecloud.com")) {
            throw new IllegalArgumentException("Oracle Recruiting URL must use an https *.oraclecloud.com host");
        }
        Matcher matcher = SITE_PATH.matcher(uri.getPath());
        if (!matcher.find()) {
            throw new IllegalArgumentException("Oracle Recruiting URL must include /CandidateExperience/{language}/sites/{siteNumber}/");
        }
        String location = queryParameter(uri.getRawQuery(), "location");
        return new OracleSite("https://" + uri.getHost(), matcher.group(2), matcher.group(1), location);
    }

    private String queryParameter(String query, String name) {
        if (query == null || query.isBlank()) return "";
        for (String part : query.split("&")) {
            String[] pair = part.split("=", 2);
            if (pair.length == 2 && URLDecoder.decode(pair[0], StandardCharsets.UTF_8).equals(name)) {
                return URLDecoder.decode(pair[1], StandardCharsets.UTF_8);
            }
        }
        return "";
    }

    @Override
    public List<DiscoveredJob> fetch(Company company) throws Exception {
        return fetch(company, Set.of(), Set.of());
    }

    @Override
    public List<DiscoveredJob> fetch(Company company, Set<String> existingExternalIds,
                                     Set<String> missingDescriptionExternalIds) throws Exception {
        return fetch(company, existingExternalIds, missingDescriptionExternalIds, Set.of(), null);
    }

    @Override
    public List<DiscoveredJob> fetch(Company company, Set<String> existingExternalIds,
                                     Set<String> missingDescriptionExternalIds,
                                     Set<String> staleExternalIds, Profile profile) throws Exception {
        OracleSite site = parseSite(company.careersUrl);
        List<DiscoveredJob> discovered = new ArrayList<>();
        Set<String> seenIds = new HashSet<>();
        Instant cutoff = JobFreshness.cutoff(profile);

        for (int page = 0; page < MAX_PAGES; page++) {
            JsonNode result = search(site, page * PAGE_SIZE, page == 0);
            if (result == null) break;
            List<JsonNode> postings = postings(result);
            if (postings.isEmpty()) break;

            for (JsonNode posting : postings) {
                String id = posting.path("Id").asText("");
                if (id.isBlank() || !seenIds.add(id)) continue;
                Instant postedAt = Text.iso(posting.path("PostedDate").asText(""));
                if (postedAt != null && !JobFreshness.isRecent(postedAt, null, cutoff)) continue;

                String externalId = id;
                if (existingExternalIds.contains(externalId)
                        && !missingDescriptionExternalIds.contains(externalId)) {
                    discovered.add(new DiscoveredJob(externalId, posting.path("Title").asText(""),
                            posting.path("PrimaryLocation").asText(""), jobUrl(site, id), "", postedAt));
                    continue;
                }

                try {
                    JsonNode details = fetchDetails(site, id);
                    if (details == null) continue;
                    Instant detailDate = Text.iso(details.path("ExternalPostedStartDate").asText(""));
                    if (detailDate != null) postedAt = detailDate;
                    if (postedAt == null || !JobFreshness.isRecent(postedAt, null, cutoff)) continue;
                    String description = Text.html(details.path("ExternalDescriptionStr").asText(""));
                    if (description.isBlank()) {
                        description = Text.html(details.path("ExternalResponsibilitiesStr").asText("")
                                + "\n" + details.path("ExternalQualificationsStr").asText(""));
                    }
                    if (description.isBlank()) continue;
                    discovered.add(new DiscoveredJob(externalId, posting.path("Title").asText(""),
                            posting.path("PrimaryLocation").asText(""), jobUrl(site, id), description, postedAt));
                } catch (Exception e) {
                    log.warn("[ORACLE RECRUITING WARN] company={} | skipping posting={} | detail error={}",
                            company.name, id, e.getMessage());
                }
            }

            if (postings.size() < PAGE_SIZE) break;
        }
        log.info("[ORACLE RECRUITING] company={} | fetched={}", company.name, discovered.size());
        return discovered;
    }

    private List<JsonNode> postings(JsonNode result) {
        List<JsonNode> postings = new ArrayList<>();
        JsonNode items = result.path("items");
        if (!items.isArray()) return postings;
        for (JsonNode item : items) {
            if (item.hasNonNull("Id")) {
                postings.add(item);
                continue;
            }
            JsonNode requisitions = item.path("requisitionList");
            if (requisitions.isArray()) requisitions.forEach(postings::add);
        }
        return postings;
    }

    private JsonNode search(OracleSite site, int offset, boolean throwOnError) throws Exception {
        String finder = "findReqs;siteNumber=" + site.siteNumber() + ",facetsList=" + FACETS
                + ",limit=" + PAGE_SIZE + ",offset=" + offset;
        if (!site.location().isBlank()) {
            finder += ",location=" + URLEncoder.encode(site.location(), StandardCharsets.UTF_8).replace("+", "%20");
        }
        if (!site.location().isBlank()) finder += ",sortBy=DISTANCE_ASC";
        String url = site.apiRoot() + "/hcmRestApi/resources/latest/recruitingCEJobRequisitions"
                + "?onlyData=true&expand=" + EXPAND + "&finder=" + finder;
        try {
            return rest.get().uri(URI.create(url)).retrieve().body(JsonNode.class);
        } catch (Exception e) {
            if (throwOnError) throw e;
            log.warn("[ORACLE RECRUITING WARN] endpoint={} | offset={} | error={}", url, offset, e.getMessage());
            return null;
        }
    }

    private JsonNode fetchDetails(OracleSite site, String id) {
        String finder = "ById;Id=%22" + URLEncoder.encode(id, StandardCharsets.UTF_8) + "%22,siteNumber="
                + site.siteNumber();
        String url = site.apiRoot() + "/hcmRestApi/resources/latest/recruitingCEJobRequisitionDetails"
                + "?expand=all&onlyData=true&finder=" + finder;
        JsonNode result = rest.get().uri(URI.create(url)).retrieve().body(JsonNode.class);
        JsonNode items = result == null ? null : result.path("items");
        return items != null && items.isArray() && !items.isEmpty() ? items.get(0) : null;
    }

    private String jobUrl(OracleSite site, String id) {
        return site.apiRoot() + "/hcmUI/CandidateExperience/" + site.language()
                + "/sites/" + site.siteNumber() + "/job/" + id + "/";
    }
}
