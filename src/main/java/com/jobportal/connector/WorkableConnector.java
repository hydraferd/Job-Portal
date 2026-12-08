package com.jobportal.connector;

import com.fasterxml.jackson.databind.JsonNode;
import com.jobportal.domain.*;
import java.util.*;
import org.slf4j.*;
import org.springframework.stereotype.Component;

/** Workable public jobs API. */
@Component
public class WorkableConnector implements JobConnector {
    private static final Logger log = LoggerFactory.getLogger(WorkableConnector.class);
    private final Http http;

    public WorkableConnector(Http http) { this.http = http; }
    public Platform platform() { return Platform.WORKABLE; }

    @Override
    public List<DiscoveredJob> fetch(Company company) {
        JsonNode root = http.getJson("https://www.workable.com/api/accounts/" + company.boardToken + "?details=true");
        List<DiscoveredJob> jobs = new ArrayList<>();
        for (JsonNode job : root.path("jobs")) {
            String description = Text.html(job.path("description").asText(""));
            String id = job.path("shortcode").asText(job.path("code").asText(""));
            if (id.isBlank()) id = job.path("url").asText("");
            if (description.isBlank()) {
                log.warn("[WORKABLE WARN] company={} | skipping posting={} | no job description",
                        company.name, id);
                continue;
            }
            String url = job.path("application_url").asText(job.path("url").asText(job.path("shortlink").asText("")));
            jobs.add(new DiscoveredJob(id, job.path("title").asText(""), location(job), url, description,
                    Text.iso(job.path("created_at").asText(job.path("published_on").asText(null)))));
        }
        log.info("[WORKABLE] company={} | fetched={}", company.name, jobs.size());
        return jobs;
    }

    private String location(JsonNode job) {
        Set<String> places = new LinkedHashSet<>();
        JsonNode locations = job.path("locations");
        if (locations.isArray()) {
            for (JsonNode item : locations) addPlace(places, item);
        }
        addPlace(places, job);
        if (job.path("telecommuting").asBoolean(false)) places.add("Remote");
        return String.join(", ", places);
    }

    private void addPlace(Set<String> places, JsonNode location) {
        for (String field : List.of("city", "state", "region", "country")) {
            String value = location.path(field).asText("").trim();
            if (!value.isBlank()) places.add(value);
        }
    }
}
