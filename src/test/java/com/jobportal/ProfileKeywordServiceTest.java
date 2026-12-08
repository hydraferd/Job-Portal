package com.jobportal;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.jobportal.domain.Job;
import com.jobportal.domain.Profile;
import com.jobportal.repo.JobRepo;
import com.jobportal.repo.ProfileRepo;
import com.jobportal.service.ProfileKeywordService;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class ProfileKeywordServiceTest {
    @Test
    void deduplicatesNormalizedSkillsAndReportsConsistentPenalty() {
        Profile profile = new Profile();
        profile.skills = "Java, java, Node.js, nodejs, Spring Boot";
        profile.freshnessDays = 10;

        Job job = new Job();
        job.title = "Senior Java Engineer";
        job.description = "Experience with Java and NodeJS required.";
        job.postedAt = Instant.now();

        ProfileRepo profiles = mock(ProfileRepo.class);
        JobRepo jobs = mock(JobRepo.class);
        when(profiles.findById(1L)).thenReturn(Optional.of(profile));
        when(jobs.findRecentJobsWithDescriptions(any(Instant.class))).thenReturn(List.of(job));

        ProfileKeywordService.KeywordSummary summary = new ProfileKeywordService(profiles, jobs).getKeywords();

        assertEquals(1, summary.jobsAnalyzed());
        assertEquals(3, summary.profileSkillCoverage().size());
        assertTrue(summary.profileSkillCoverage().stream()
                .allMatch(c -> c.pointsLostPerMissingJob() == 16.7));
        assertTrue(summary.missingCommonKeywords().stream()
                .noneMatch(s -> s.keyword().equalsIgnoreCase("Node.js") || s.keyword().equalsIgnoreCase("Java")));
    }

    @Test
    void ignoresOffTargetJobsWhenGeneratingKeywordSuggestions() {
        Profile profile = new Profile();
        profile.roles = "java developer";
        profile.locations = "gurugram";
        profile.skills = "java";
        profile.freshnessDays = 10;

        Job matchingJob = new Job();
        matchingJob.title = "Senior Java Developer";
        matchingJob.location = "Gurgaon, India";
        matchingJob.description = "Java with Kafka and Spring Boot";
        matchingJob.postedAt = Instant.now();

        Job offTargetJob = new Job();
        offTargetJob.title = "Frontend React Engineer";
        offTargetJob.location = "Berlin, Germany";
        offTargetJob.description = "React, Vue, and TypeScript";
        offTargetJob.postedAt = Instant.now();

        ProfileRepo profiles = mock(ProfileRepo.class);
        JobRepo jobs = mock(JobRepo.class);
        when(profiles.findById(1L)).thenReturn(Optional.of(profile));
        when(jobs.findRecentJobsWithDescriptions(any(Instant.class))).thenReturn(List.of(matchingJob, offTargetJob));

        ProfileKeywordService.KeywordSummary summary = new ProfileKeywordService(profiles, jobs).getKeywords();

        assertEquals(1, summary.jobsAnalyzed());
        assertTrue(summary.missingCommonKeywords().stream().anyMatch(s -> s.keyword().equals("Kafka")));
        assertTrue(summary.missingCommonKeywords().stream().noneMatch(s -> s.keyword().equals("React")));
    }
}
