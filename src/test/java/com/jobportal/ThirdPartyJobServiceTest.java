package com.jobportal;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.jobportal.connector.OpenPortalFetcher;
import com.jobportal.connector.OpenPortalFetcher.FetchResult;
import com.jobportal.connector.OpenPortalFetcher.OpenPortalJob;
import com.jobportal.domain.Profile;
import com.jobportal.domain.ThirdPartyJob;
import com.jobportal.repo.ProfileRepo;
import com.jobportal.repo.ThirdPartyJobRepo;
import com.jobportal.service.MatchService;
import com.jobportal.service.ThirdPartyJobService;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;

class ThirdPartyJobServiceTest {
    @Test
    void syncScoresJobsAgainstSavedProfileAndRescoresOnUpdate() {
        ThirdPartyJobRepo repo = mock(ThirdPartyJobRepo.class);
        ProfileRepo profiles = mock(ProfileRepo.class);
        OpenPortalFetcher fetcher = mock(OpenPortalFetcher.class);

        Profile profile = new Profile();
        profile.roles = "java developer";
        profile.skills = "java,spring boot,postgresql";
        profile.locations = "india,remote";
        profile.experienceYears = 5;
        profile.minMatchScore = 60;
        profile.freshnessDays = 10;

        List<ThirdPartyJob> store = new ArrayList<>();
        when(profiles.findById(1L)).thenReturn(Optional.of(profile));
        when(repo.findAll()).thenAnswer(inv -> new ArrayList<>(store));
        when(repo.saveAll(anyIterable())).thenAnswer(inv -> {
            Iterable<ThirdPartyJob> items = inv.getArgument(0);
            for (ThirdPartyJob j : items) {
                if (!store.contains(j)) store.add(j);
            }
            return store;
        });
        when(repo.countRecent(any())).thenAnswer(inv -> (long) store.size());
        when(repo.countRecentMatched(anyInt(), any())).thenAnswer(inv -> {
            int min = inv.getArgument(0);
            return store.stream().filter(j -> j.profileRequirementsMet && j.matchScore >= min).count();
        });

        Instant now = Instant.now();
        when(fetcher.fetchAll(any())).thenReturn(new FetchResult(List.of(
                new OpenPortalJob("Remotive", "1", "Acme", "Senior Java Developer", "India, Remote",
                        "https://remotive.com/1", "Requires 4+ years of Java, Spring Boot and PostgreSQL", now),
                new OpenPortalJob("Jobicy", "2", "Beta", "Marketing Manager", "USA, Remote",
                        "https://jobicy.com/2", "Marketing strategy", now)
        ), List.of()));

        ThirdPartyJobService svc = new ThirdPartyJobService(repo, profiles, fetcher, new MatchService());
        ThirdPartyJobService.SyncSummary summary = svc.sync();

        assertEquals(2, summary.fetched());
        assertEquals(2, summary.saved());
        assertEquals(1, summary.matched());
        assertEquals(100, store.get(0).matchScore);
        assertTrue(store.get(0).matched);
        assertEquals(0, store.get(1).matchScore);
        assertFalse(store.get(1).matched);

        profile.skills = "python";
        svc.rescoreAll(profile);
        assertFalse(store.get(0).matched);
        assertFalse(store.get(0).profileRequirementsMet);
    }

    @Test
    void preservesLongLocationListAndBoundsHugeExternalId() {
        ThirdPartyJobRepo repo = mock(ThirdPartyJobRepo.class);
        ProfileRepo profiles = mock(ProfileRepo.class);
        OpenPortalFetcher fetcher = mock(OpenPortalFetcher.class);

        Profile profile = new Profile();
        profile.roles = "java developer";
        profile.skills = "java";
        profile.locations = "india";
        profile.experienceYears = 5;
        profile.minMatchScore = 60;
        profile.freshnessDays = 10;

        List<ThirdPartyJob> store = new ArrayList<>();
        when(profiles.findById(1L)).thenReturn(Optional.of(profile));
        when(repo.findAll()).thenReturn(List.of());
        when(repo.saveAll(anyIterable())).thenAnswer(inv -> {
            inv.getArgument(0, Iterable.class).forEach(item -> store.add((ThirdPartyJob) item));
            return store;
        });
        when(repo.countRecent(any())).thenReturn(1L);
        when(repo.countRecentMatched(anyInt(), any())).thenReturn(1L);

        String longCountries = "Albania, Algeria, Andorra, Angola, Argentina, Armenia, Australia, Austria, "
                .repeat(16) + "India, Remote";
        assertTrue(longCountries.length() > 1100);
        String hugeId = "https://himalayas.app/jobs/" + "x".repeat(700);

        when(fetcher.fetchAll(any())).thenReturn(new FetchResult(List.of(
                new OpenPortalJob("Himalayas", hugeId, "GlobalCo", "Java Developer", longCountries,
                        "https://himalayas.app/1", "Requires 3+ years of Java", Instant.now())
        ), List.of()));

        ThirdPartyJobService svc = new ThirdPartyJobService(repo, profiles, fetcher, new MatchService());
        ThirdPartyJobService.SyncSummary summary = svc.sync();

        assertEquals(1, summary.saved());
        assertEquals(1, summary.matched());
        assertEquals(longCountries, store.get(0).location);
        assertTrue(store.get(0).externalId.length() < 300);
        assertTrue(store.get(0).matched);
    }
}
