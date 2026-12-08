package com.jobportal.connector;

import com.fasterxml.jackson.databind.JsonNode;
import com.jobportal.domain.*;
import java.util.*;
import org.slf4j.*;
import org.springframework.stereotype.Component;

/** Recruitee public careers-site offers API. */
@Component
public class RecruiteeConnector implements JobConnector {
    private static final Logger log = LoggerFactory.getLogger(RecruiteeConnector.class);
    private final Http http;

    public RecruiteeConnector(Http http) { this.http = http; }
    public Platform platform() { return Platform.RECRUITEE; }

    @Override
    public List<DiscoveredJob> fetch(Company company) {
        String base = "https://" + company.boardToken + ".recruitee.com/api/offers/";
        JsonNode root = http.getJson(base);
        List<DiscoveredJob> jobs = new ArrayList<>();
        for (JsonNode offer : root.path("offers")) {
            String id = offer.path("id").asText(offer.path("guid").asText(""));
            String title = offer.path("title").asText("");
            String description = description(offer);
            if (id.isBlank() || description.isBlank()) {
                log.warn("[RECRUITEE WARN] company={} | skipping posting={} | missing id or job description",
                        company.name, id);
                continue;
            }
            String url = offer.path("careers_url").asText(
                    offer.path("careers_apply_url").asText(base));
            jobs.add(new DiscoveredJob(id, title, location(offer), url, Text.html(description),
                    Text.iso(offer.path("published_at").asText(offer.path("created_at").asText(null)))));
        }
        log.info("[RECRUITEE] company={} | fetched={}", company.name, jobs.size());
        return jobs;
    }

    private String description(JsonNode offer) {
        String description = offer.path("description").asText("");
        if (!description.isBlank()) return description;

        JsonNode translations = offer.path("translations");
        JsonNode english = translations.path("en").path("description");
        if (!english.isMissingNode() && !english.asText("").isBlank()) return english.asText();
        Iterator<JsonNode> values = translations.elements();
        while (values.hasNext()) {
            String translated = values.next().path("description").asText("");
            if (!translated.isBlank()) return translated;
        }
        return "";
    }

    private String location(JsonNode offer) {
        Set<String> places = new LinkedHashSet<>();
        add(places, offer.path("location").asText(""));
        add(places, offer.path("city").asText(""));
        add(places, offer.path("state_name").asText(""));
        add(places, offer.path("country").asText(""));
        if (offer.path("remote").asBoolean(false)) add(places, "Remote");
        return String.join(", ", places);
    }

    private void add(Set<String> places, String value) {
        if (value != null && !value.isBlank()) places.add(value.trim());
    }
}
