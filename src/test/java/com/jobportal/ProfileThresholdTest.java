package com.jobportal;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.jobportal.domain.Job;
import com.jobportal.domain.Profile;
import com.jobportal.repo.JobRepo;
import com.jobportal.repo.ProfileRepo;
import com.jobportal.service.CryptoService;
import com.jobportal.service.JobFreshness;
import com.jobportal.service.MatchService;
// import com.jobportal.service.ResumeService;
import com.jobportal.service.ThirdPartyJobService;
import com.jobportal.web.JobController;
import com.jobportal.web.ProfileController;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;

class ProfileThresholdTest {
    @Test
    void loweringSavedThresholdReclassifiesStoredJobsWithoutDiscovery() {
        Profile profile = new Profile();
        profile.skills = "Java, Spring Boot, Microservices, REST, PostgreSQL, Hibernate, Docker";
        profile.locations = "Bengaluru";
        profile.roles = "Java Developer";
        profile.experienceYears = 5;
        profile.minMatchScore = 100;

        Job job = new Job();
        job.title = "Java Developer";
        job.location = "Bengaluru, India";
        job.description = "Requires 4 years of Java";

        ProfileRepo profiles = mock(ProfileRepo.class);
        JobRepo jobs = mock(JobRepo.class);
        when(profiles.findById(1L)).thenReturn(Optional.of(profile));
        when(profiles.save(any(Profile.class))).thenAnswer(call -> call.getArgument(0));
        when(jobs.findAll()).thenReturn(List.of(job));

        ProfileController profileController = new ProfileController(
                profiles, jobs, new MatchService(), mock(CryptoService.class),
                /* mock(ResumeService.class), */ mock(ThirdPartyJobService.class));

        ProfileController.ProfileDto highThreshold = new ProfileController.ProfileDto(
                null, null, null, 5, profile.skills, profile.locations, profile.roles, null, 30, 100,
                10, null, null, null, null, null, false);
        profileController.update(highThreshold);
        assertEquals(57, job.matchScore);
        assertTrue(job.profileRequirementsMet);
        assertFalse(job.matched);

        ProfileController.ProfileDto lowerThreshold = new ProfileController.ProfileDto(
                null, null, null, 5, profile.skills, profile.locations, profile.roles, null, 30, 50,
                10, null, null, null, null, null, false);
        profileController.update(lowerThreshold);

        assertEquals(57, job.matchScore);
        assertTrue(job.profileRequirementsMet);
        assertTrue(job.matched);

        when(jobs.findRecentAppliedByMinimumScoreSortedByRecency(
                eq(false), eq(50), any(Instant.class), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(job)));
        JobController jobController = new JobController(jobs, profiles);

        var matchedJobs = jobController.list(true, false, false, 0, 25);

        assertEquals(1, matchedJobs.getTotalElements());
        assertTrue(matchedJobs.getContent().get(0).matched);
        verify(jobs).findRecentAppliedByMinimumScoreSortedByRecency(
                eq(false), eq(50), any(Instant.class), any(Pageable.class));
    }

    @Test
    void savesDynamicFreshnessAndUsesItForFiltering() {
        Profile profile = new Profile();
        profile.freshnessDays = 10;
        ProfileRepo profiles = mock(ProfileRepo.class);
        JobRepo jobs = mock(JobRepo.class);
        when(profiles.findById(1L)).thenReturn(Optional.of(profile));
        when(profiles.save(any(Profile.class))).thenAnswer(call -> call.getArgument(0));
        when(jobs.findAll()).thenReturn(List.of());

        ProfileController profileController = new ProfileController(
                profiles, jobs, new MatchService(), mock(CryptoService.class),
                /* mock(ResumeService.class), */ mock(ThirdPartyJobService.class));
        ProfileController.ProfileDto request = new ProfileController.ProfileDto(
                null, null, null, 5, null, null, null, null, 30, 60,
                20, null, null, null, null, null, false);

        ProfileController.ProfileDto response = profileController.update(request);

        assertEquals(20, profile.freshnessDays);
        assertEquals(20, response.freshnessDays());
        Instant fifteenDaysAgo = Instant.now().minusSeconds(15L * 24 * 60 * 60);
        assertTrue(JobFreshness.isRecent(fifteenDaysAgo, null, JobFreshness.cutoff(profile)));
        assertFalse(JobFreshness.isRecent(fifteenDaysAgo, null, JobFreshness.cutoff(10)));
    }

    @Test
    void rejectsNonPositiveFreshness() {
        ProfileRepo profiles = mock(ProfileRepo.class);
        JobRepo jobs = mock(JobRepo.class);
        when(profiles.findById(1L)).thenReturn(Optional.of(new Profile()));
        ProfileController profileController = new ProfileController(
                profiles, jobs, new MatchService(), mock(CryptoService.class),
                /* mock(ResumeService.class), */ mock(ThirdPartyJobService.class));
        ProfileController.ProfileDto request = new ProfileController.ProfileDto(
                null, null, null, 5, null, null, null, null, 30, 60,
                0, null, null, null, null, null, false);

        assertThrows(IllegalArgumentException.class, () -> profileController.update(request));
        verify(profiles, never()).save(any(Profile.class));
    }
}
