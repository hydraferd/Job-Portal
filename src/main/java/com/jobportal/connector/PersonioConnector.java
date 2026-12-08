package com.jobportal.connector;

import com.jobportal.domain.*;
import java.util.*;
import org.jsoup.*;
import org.jsoup.nodes.*;
import org.jsoup.parser.Parser;
import org.slf4j.*;
import org.springframework.stereotype.Component;

/** Personio's public XML careers feed. */
@Component
public class PersonioConnector implements JobConnector {
    private static final Logger log = LoggerFactory.getLogger(PersonioConnector.class);
    private final Http http;

    public PersonioConnector(Http http) { this.http = http; }
    public Platform platform() { return Platform.PERSONIO; }

    @Override
    public List<DiscoveredJob> fetch(Company company) {
        String feedUrl = "https://" + company.boardToken + ".jobs.personio.de/xml?language=en";
        Document document = Jsoup.parse(http.getText(feedUrl), feedUrl, Parser.xmlParser());
        List<DiscoveredJob> jobs = new ArrayList<>();
        for (Element position : document.select("workzag-jobs > position")) {
            String id = childText(position, "id");
            String title = childText(position, "name");
            String description = description(position);
            if (id.isBlank() || description.isBlank()) {
                log.warn("[PERSONIO WARN] company={} | skipping posting={} | missing id or job description",
                        company.name, id);
                continue;
            }
            jobs.add(new DiscoveredJob(id, title, location(position), childText(position, "applyUrl"),
                    description, Text.iso(childText(position, "createdAt"))));
        }
        log.info("[PERSONIO] company={} | fetched={}", company.name, jobs.size());
        return jobs;
    }

    private String childText(Element parent, String selector) {
        Element element = parent.selectFirst(selector);
        return element == null ? "" : element.text().trim();
    }

    private String description(Element position) {
        StringBuilder text = new StringBuilder();
        for (Element value : position.select("jobDescriptions > jobDescription > value")) {
            String section = Text.html(value.text());
            if (!section.isBlank()) {
                if (text.length() > 0) text.append('\n');
                text.append(section);
            }
        }
        return text.toString();
    }

    private String location(Element position) {
        Set<String> offices = new LinkedHashSet<>();
        addOffice(offices, childText(position, "office"));
        for (Element office : position.select("additionalOffices > office")) {
            addOffice(offices, office.text());
        }
        return String.join(", ", offices);
    }

    private void addOffice(Set<String> offices, String office) {
        if (office != null && !office.isBlank()) offices.add(office.trim());
    }
}
