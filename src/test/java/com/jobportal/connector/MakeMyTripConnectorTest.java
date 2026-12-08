package com.jobportal.connector;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobportal.domain.Company;
import com.jobportal.domain.Profile;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Set;
import java.util.Locale;
import org.junit.jupiter.api.Test;

class MakeMyTripConnectorTest {
    @Test
    void skipsDetailsForProfileIncompatibleTitles() throws Exception {
        Http http = mock(Http.class);
        String createdAt = LocalDateTime.now(ZoneId.of("Asia/Kolkata"))
                .format(DateTimeFormatter.ofPattern("dd-MM-yyyy HH:mm:ss", Locale.ROOT));
        var postings = new ObjectMapper().readTree("""
                {"allJobs":[
                  {"job_id":"lab-job","job_title":"Laboratory Technician",
                   "job_created_timestamp":"%s","location_city":["Pune"],
                   "location_country":"India"}
                ]}
                """.formatted(createdAt));
        when(http.getJson("https://careers.makemytrip.com/api/jobs", 1)).thenReturn(postings);

        Company company = new Company();
        company.name = "MakeMyTrip";
        Profile profile = new Profile();
        profile.roles = "Java Developer";

        var jobs = new MakeMyTripConnector(http)
                .fetch(company, Set.of(), Set.of(), Set.of(), profile);

        assertTrue(jobs.isEmpty());
        verify(http).getJson("https://careers.makemytrip.com/api/jobs", 1);
        verifyNoMoreInteractions(http);
    }
}
