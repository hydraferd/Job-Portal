package com.jobportal.connector;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

class CiscoConnectorTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final CiscoConnector connector = new CiscoConnector(null, mapper);

    @Test
    void parsesEmbeddedListingsAndCompactOffsetDates() {
        String html = """
                <script>phApp.ddo = {
                  "eagerLoadRefineSearch": {
                    "totalHits": 1,
                    "data": {"jobs": [{
                      "jobSeqNo": "CISCISGLOBAL123EXTERNALENGLOBAL",
                      "title": "Java Engineer (Remote)",
                      "location": "Bengaluru, India",
                      "multi_location": ["Bengaluru, India", "Pune, India"],
                      "postedDate": "2026-11-25T00:00:00.000+0000"
                    }]}
                  }
                };</script>
                """;

        var page = connector.parseSearchPage(html);

        assertEquals(1, page.totalHits());
        assertEquals("CISCISGLOBAL123EXTERNALENGLOBAL", page.jobs().get(0).externalId());
        assertEquals("Bengaluru, India; Pune, India", page.jobs().get(0).location());
        assertNotNull(page.jobs().get(0).postedAt());
        assertTrue(page.jobs().get(0).url().contains("/job/CISCISGLOBAL123EXTERNALENGLOBAL/"));
    }

    @Test
    void parsesFullDescriptionAndJsonLdLocation() {
        String html = """
                <script type="application/ld+json">
                {
                  "@type": "JobPosting",
                  "title": "Java Developer",
                  "datePosted": "2026-11-28",
                  "description": "&lt;p&gt;Requires Java and Spring Boot&lt;/p&gt;",
                  "jobLocation": [{
                    "@type": "Place",
                    "address": {
                      "addressLocality": "Bengaluru",
                      "addressRegion": "Karnataka",
                      "addressCountry": "India"
                    }
                  }]
                }
                </script>
                """;

        var detail = connector.parseDetail(html);

        assertEquals("Java Developer", detail.title());
        assertEquals("Bengaluru, Karnataka, India", detail.location());
        assertEquals("Requires Java and Spring Boot", detail.description());
        assertNotNull(detail.postedAt());
    }
}
