package com.jobportal.connector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobportal.domain.Company;
import com.jobportal.domain.Profile;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class SmartRecruitersConnectorTest {
    private static final String BOARD = "Eurofins";
    private static final String LIST_URL =
            "https://api.smartrecruiters.com/v1/companies/Eurofins/postings?limit=100&offset=0";

    @Test
    void fetchesDetailsOnlyForFreshProfileCompatibleTitles() throws Exception {
        Http http = mock(Http.class);
        ObjectMapper mapper = new ObjectMapper();
        String recentDate = Instant.now().toString();
        var postings = mapper.readTree("""
                {"content":[
                  {"id":"old","name":"Java Developer","releasedDate":"2020-01-01T00:00:00Z"},
                  {"id":"wrong-role","name":"Laboratory Technician","releasedDate":"%s"},
                  {"id":"match","name":"Java Software Developer","releasedDate":"%s",
                   "location":{"city":"Pune","country":"in"}}
                ]}
                """.formatted(recentDate, recentDate));
        var detail = mapper.readTree(
                "{\"jobAd\":{\"sections\":{\"description\":{\"text\":\"Java software developer\"}}}}");
        when(http.getJson(LIST_URL)).thenReturn(postings);
        when(http.getJson("https://api.smartrecruiters.com/v1/companies/Eurofins/postings/match"))
                .thenReturn(detail);

        Company company = new Company();
        company.name = BOARD;
        company.boardToken = BOARD;
        Profile profile = new Profile();
        profile.roles = "Java Developer";

        List<DiscoveredJob> jobs = new SmartRecruitersConnector(http)
                .fetch(company, Set.of(), Set.of(), Set.of(), profile);

        assertEquals(1, jobs.size());
        assertEquals("match", jobs.get(0).externalId());
        verify(http).getJson(LIST_URL);
        verify(http).getJson("https://api.smartrecruiters.com/v1/companies/Eurofins/postings/match");
        verifyNoMoreInteractions(http);
    }

    @Test
    void usesProfileFreshnessWindowBeforeFetchingDetails() throws Exception {
        Http http = mock(Http.class);
        ObjectMapper mapper = new ObjectMapper();
        String fifteenDaysAgo = Instant.now().minusSeconds(15L * 24 * 60 * 60).toString();
        var postings = mapper.readTree("""
                {"content":[
                  {"id":"within-profile-window","name":"Java Developer","releasedDate":"%s"}
                ]}
                """.formatted(fifteenDaysAgo));
        var detail = mapper.readTree(
                "{\"jobAd\":{\"sections\":{\"description\":{\"text\":\"Java software developer\"}}}}");
        when(http.getJson(LIST_URL)).thenReturn(postings);
        when(http.getJson("https://api.smartrecruiters.com/v1/companies/Eurofins/postings/within-profile-window"))
                .thenReturn(detail);

        Company company = new Company();
        company.boardToken = BOARD;
        Profile profile = new Profile();
        profile.roles = "Java Developer";
        profile.freshnessDays = 20;

        List<DiscoveredJob> jobs = new SmartRecruitersConnector(http)
                .fetch(company, Set.of(), Set.of(), Set.of(), profile);

        assertEquals(1, jobs.size());
        assertEquals("within-profile-window", jobs.get(0).externalId());
        verify(http).getJson("https://api.smartrecruiters.com/v1/companies/Eurofins/postings/within-profile-window");
    }
}
