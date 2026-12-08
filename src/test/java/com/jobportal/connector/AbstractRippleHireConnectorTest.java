package com.jobportal.connector;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

import com.jobportal.domain.Company;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Set;
import org.junit.jupiter.api.Test;

class AbstractRippleHireConnectorTest {
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd-MMM-yyyy", Locale.US);

    @Test
    void stopsAfterTheNewestFirstFeedCrossesTheFreshnessCutoff() throws Exception {
        Http http = mock(Http.class);
        MphasisConnector connector = new MphasisConnector(http);
        when(http.postFormText(anyString(), anyString())).thenReturn(searchPage(
                posting("928532", "Recent job"), posting("890801", "Old job")));
        when(http.getText(contains("jobSeq=928532"))).thenReturn(detail(recentDate(), "Recent job"));
        when(http.getText(contains("jobSeq=890801"))).thenReturn(detail(oldDate(), "Old job"));

        var jobs = connector.fetch(company(), Set.of(), Set.of(), Set.of());

        assertEquals(1, jobs.size());
        assertEquals("928532", jobs.get(0).externalId());
        verify(http, times(1)).postFormText(anyString(), anyString());
        verify(http, times(2)).getText(anyString());
    }

    @Test
    void returnsTheVerifiedOldDateForAnExistingPosting() throws Exception {
        Http http = mock(Http.class);
        MphasisConnector connector = new MphasisConnector(http);
        when(http.postFormText(anyString(), anyString())).thenReturn(searchPage(posting("old-id", "Old job")));
        when(http.getText(anyString())).thenReturn(detail(oldDate(), "Old job"));

        var jobs = connector.fetch(company(), Set.of("old-id"), Set.of("old-id"), Set.of());

        assertEquals(1, jobs.size());
        assertEquals("old-id", jobs.get(0).externalId());
        assertNotNull(jobs.get(0).postedAt());
        verify(http, times(1)).getText(anyString());
    }

    private Company company() {
        Company company = new Company();
        company.name = "Mphasis";
        return company;
    }

    private String searchPage(String... postings) {
        return "<result><totalJobCount>101</totalJobCount><jobVoList>"
                + String.join("", postings) + "</jobVoList></result>";
    }

    private String posting(String id, String title) {
        return "<jobVoList><jobSeq>" + id + "</jobSeq><jobTitle>" + title
                + "</jobTitle><jobPostingDate></jobPostingDate><locations>Noida</locations></jobVoList>";
    }

    private String detail(String date, String title) {
        return "<jobVO><jobSeq>1</jobSeq><jobTitle>" + title + "</jobTitle><jobPostingDate>"
                + date + "</jobPostingDate><jobDesc>Java developer role</jobDesc><locations>Noida</locations></jobVO>";
    }

    private String recentDate() {
        return LocalDate.now().minusDays(1).format(DATE);
    }

    private String oldDate() {
        return LocalDate.now().minusDays(30).format(DATE);
    }
}
