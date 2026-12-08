package com.jobportal.connector;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class OpenPortalFetcherTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void parsesAllFourOpenPortalsAndNormalizesRemoteLocations() throws Exception {
        Http http = mock(Http.class);
        String recentIso = Instant.now().toString();
        long recentEpoch = Instant.now().getEpochSecond();

        when(http.getJson("https://remotive.com/api/remote-jobs")).thenReturn(mapper.readTree("""
                {"jobs":[{"id":1,"title":"Java Developer","company_name":"Acme","candidate_required_location":"India","publication_date":"2026-12-07T10:00:00","url":"https://remotive.com/1","description":"<p>Spring Boot</p>"}]}
                """));
        when(http.getJson("https://jobicy.com/api/v2/remote-jobs?count=100")).thenReturn(mapper.readTree("""
                {"jobs":[{"id":2,"jobTitle":"Backend Engineer","companyName":"Beta","jobGeo":"Anywhere","pubDate":"%s","url":"https://jobicy.com/2","jobDescription":"<p>Java PostgreSQL</p>"}]}
                """.formatted(recentIso)));
        when(http.getJson("https://himalayas.app/jobs/api?limit=20&offset=0")).thenReturn(mapper.readTree("""
                {"jobs":[{"guid":"h1","title":"Senior Java Engineer","companyName":"Gamma","locationRestrictions":[],"pubDate":%d,"applicationLink":"https://himalayas.app/h1","description":"<p>Microservices</p>"}]}
                """.formatted(recentEpoch)));
        when(http.getJson("https://www.arbeitnow.com/api/job-board-api")).thenReturn(mapper.readTree("""
                {"data":[{"slug":"a1","title":"Java Backend Developer","company_name":"Delta","location":"Berlin","remote":true,"created_at":%d,"url":"https://arbeitnow.com/a1","description":"<p>Docker</p>"}]}
                """.formatted(recentEpoch)));

        OpenPortalFetcher fetcher = new OpenPortalFetcher(http);
        OpenPortalFetcher.FetchResult result = fetcher.fetchAll(Instant.now().minusSeconds(10 * 86400L));

        assertTrue(result.errors().isEmpty());
        assertEquals(4, result.jobs().size());
        assertEquals("India, Remote", result.jobs().get(0).location());
        assertEquals("Anywhere, Remote", result.jobs().get(1).location());
        assertEquals("Worldwide, Remote", result.jobs().get(2).location());
        assertEquals("Berlin, Remote", result.jobs().get(3).location());
    }
}
