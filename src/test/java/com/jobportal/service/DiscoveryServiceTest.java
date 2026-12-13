package com.jobportal.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.jobportal.config.AppProps;
import com.jobportal.connector.ConnectorFactory;
import com.jobportal.connector.DiscoveredJob;
import com.jobportal.connector.JobConnector;
import com.jobportal.domain.Company;
import com.jobportal.domain.Job;
import com.jobportal.domain.Platform;
import com.jobportal.domain.Profile;
import com.jobportal.domain.ScheduleRun;
import com.jobportal.repo.CompanyRepo;
import com.jobportal.repo.JobRepo;
import com.jobportal.repo.ProfileRepo;
import com.jobportal.repo.RunRepo;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class DiscoveryServiceTest {
    @Test
    void startupRemovesAirtelAfricaAndRegistersNcrCompanies() {
        CompanyRepo companies = mock(CompanyRepo.class);
        JobRepo jobs = mock(JobRepo.class);
        RunRepo runs = mock(RunRepo.class);
        ProfileRepo profiles = mock(ProfileRepo.class);
        ConnectorFactory factory = mock(ConnectorFactory.class);

        Company airtel = new Company();
        airtel.id = 99L;
        airtel.name = "Airtel Africa";
        airtel.platform = Platform.ORACLE_RECRUITING;
        airtel.enabled = true;

        Company mmt = new Company();
        mmt.id = 100L;
        mmt.name = "MakeMyTrip";
        mmt.platform = Platform.MAKEMYTRIP;
        mmt.enabled = true;

        List<Company> store = new ArrayList<>();
        store.add(airtel);
        store.add(mmt);

        when(runs.markStaleRunsInterrupted()).thenReturn(0);
        when(profiles.findById(1L)).thenReturn(Optional.of(new Profile()));
        when(jobs.findAll()).thenReturn(List.of());
        when(companies.findByPlatformOrderByIdAsc(any())).thenAnswer(inv -> {
            Platform p = inv.getArgument(0);
            return store.stream().filter(c -> c.platform == p).toList();
        });
        when(companies.findByPlatformAndNameIgnoreCaseOrderByIdAsc(any(), any())).thenAnswer(inv -> {
            Platform p = inv.getArgument(0);
            String name = inv.getArgument(1);
            return store.stream()
                    .filter(c -> c.platform == p && c.name != null && c.name.equalsIgnoreCase(name))
                    .toList();
        });
        when(companies.save(any(Company.class))).thenAnswer(inv -> {
            Company c = inv.getArgument(0);
            if (!store.contains(c)) store.add(c);
            return c;
        });
        doAnswer(inv -> {
            Iterable<Company> toDelete = inv.getArgument(0);
            toDelete.forEach(store::remove);
            return null;
        }).when(companies).deleteAll(anyIterable());

        DiscoveryService svc = new DiscoveryService(
                companies, jobs, runs, profiles, factory, new MatchService(),
                new AppProps(null, null, null), mock(ThirdPartyJobService.class));

        svc.initializeOnStartup();

        verify(companies).deleteAll(List.of(airtel));
        verify(companies).deleteAll(List.of(mmt));
        assertTrue(store.stream().noneMatch(c -> "Airtel Africa".equalsIgnoreCase(c.name)));
        assertTrue(store.stream().noneMatch(c -> "MakeMyTrip".equalsIgnoreCase(c.name)));
        assertTrue(store.stream().anyMatch(c -> "MongoDB".equals(c.name) && c.platform == Platform.GREENHOUSE));
        assertTrue(store.stream().anyMatch(c -> "ixigo".equals(c.name) && c.platform == Platform.SMARTRECRUITERS));
        assertTrue(store.stream().anyMatch(c -> "Expedia Group".equals(c.name) && c.platform == Platform.WORKDAY));
        assertTrue(store.stream().anyMatch(c -> "Apna".equals(c.name) && c.platform == Platform.WORKABLE));
        assertTrue(store.stream().anyMatch(c -> "G2".equals(c.name) && c.platform == Platform.ASHBY));
        assertTrue(store.stream().anyMatch(c -> "Insurity India".equals(c.name) && c.platform == Platform.GREENHOUSE));
        assertTrue(store.stream().anyMatch(c -> "Infopro Learning".equals(c.name) && c.platform == Platform.RECRUITEE));
        assertTrue(store.stream().anyMatch(c -> "Barclays".equals(c.name) && c.platform == Platform.WORKDAY));
    }

    @Test
    void concurrentThreadsNeverProcessSameCompanyAndMatchProfile() throws Exception {
        CompanyRepo companies = mock(CompanyRepo.class);
        JobRepo jobs = mock(JobRepo.class);
        RunRepo runs = mock(RunRepo.class);
        ProfileRepo profiles = mock(ProfileRepo.class);
        ConnectorFactory factory = mock(ConnectorFactory.class);
        JobConnector connector = mock(JobConnector.class);

        Company c1 = new Company();
        c1.id = 10L;
        c1.name = "MongoDB";
        c1.platform = Platform.GREENHOUSE;
        c1.boardToken = "mongodb";
        c1.enabled = true;

        Company duplicateSameFeed = new Company();
        duplicateSameFeed.id = 11L;
        duplicateSameFeed.name = "MongoDB India";
        duplicateSameFeed.platform = Platform.GREENHOUSE;
        duplicateSameFeed.boardToken = "MongoDB";
        duplicateSameFeed.enabled = true;

        Profile profile = new Profile();
        profile.roles = "java developer";
        profile.skills = "java,spring boot";
        profile.locations = "gurugram";
        profile.experienceYears = 5;
        profile.minMatchScore = 60;
        profile.freshnessDays = 10;

        CountDownLatch fetchStarted = new CountDownLatch(1);
        CountDownLatch releaseFetch = new CountDownLatch(1);
        AtomicInteger fetchCalls = new AtomicInteger();

        when(jobs.findByCompanyId(anyLong())).thenReturn(List.of());
        when(jobs.saveAll(anyIterable())).thenAnswer(inv -> inv.getArgument(0));
        when(connector.fetch(any(), any(), any(), any(), any())).thenAnswer(inv -> {
            fetchCalls.incrementAndGet();
            fetchStarted.countDown();
            releaseFetch.await(5, TimeUnit.SECONDS);
            return List.of(new DiscoveredJob(
                    "job-1", "Senior Java Developer", "Gurgaon, India",
                    "https://www.mongodb.com/careers/job/?gh_jid=1",
                    "Requires 4+ years of Java and Spring Boot", Instant.now()));
        });

        DiscoveryService svc = new DiscoveryService(
                companies, jobs, runs, profiles, factory, new MatchService(),
                new AppProps(null, null, new AppProps.Scheduler(true, "0 0 */2 * * *", "UTC", 0, 1)),
                mock(ThirdPartyJobService.class));

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> f1 = pool.submit(() -> svc.processCompany(c1, connector, profile, Instant.now().minusSeconds(864000)));
            assertTrue(fetchStarted.await(5, TimeUnit.SECONDS));
            Future<?> f2 = pool.submit(() -> svc.processCompany(duplicateSameFeed, connector, profile, Instant.now().minusSeconds(864000)));
            f2.get(5, TimeUnit.SECONDS);
            releaseFetch.countDown();
            f1.get(5, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }

        assertEquals(1, fetchCalls.get());
        verify(jobs, times(1)).saveAll(argThat((Iterable<Job> saved) -> {
            List<Job> list = new ArrayList<>();
            saved.forEach(list::add);
            return list.size() == 1 && list.get(0).matched && list.get(0).matchScore == 100;
        }));
    }

    @Test
    void runAllDeduplicatesDuplicateEnabledCompaniesBeforeScheduling() throws Exception {
        CompanyRepo companies = mock(CompanyRepo.class);
        JobRepo jobs = mock(JobRepo.class);
        RunRepo runs = mock(RunRepo.class);
        ProfileRepo profiles = mock(ProfileRepo.class);
        ConnectorFactory factory = mock(ConnectorFactory.class);
        JobConnector connector = mock(JobConnector.class);

        Company c1 = new Company();
        c1.id = 1L;
        c1.name = "ixigo";
        c1.platform = Platform.SMARTRECRUITERS;
        c1.boardToken = "ixigo";
        c1.enabled = true;

        Company c2 = new Company();
        c2.id = 2L;
        c2.name = "ixigo Duplicate";
        c2.platform = Platform.SMARTRECRUITERS;
        c2.boardToken = "IXIGO";
        c2.enabled = true;

        Profile profile = new Profile();
        profile.roles = "java developer";
        profile.skills = "java";
        profile.locations = "gurugram";
        profile.experienceYears = 5;
        profile.minMatchScore = 60;
        profile.freshnessDays = 10;

        when(runs.save(any(ScheduleRun.class))).thenAnswer(inv -> inv.getArgument(0));
        when(profiles.findById(1L)).thenReturn(Optional.of(profile));
        when(companies.findByPlatformOrderByIdAsc(any())).thenReturn(List.of());
        when(companies.findByPlatformOrderByIdAsc(Platform.NTT_DATA)).thenAnswer(inv -> {
            Company ntt = new Company();
            ntt.name = "NTT DATA";
            ntt.platform = Platform.NTT_DATA;
            return List.of(ntt);
        });
        when(companies.findByPlatformAndNameIgnoreCaseOrderByIdAsc(any(), any())).thenReturn(List.of());
        when(companies.save(any(Company.class))).thenAnswer(inv -> inv.getArgument(0));
        when(companies.findByEnabledTrue()).thenReturn(List.of(c1, c2));
        when(factory.find(Platform.SMARTRECRUITERS)).thenReturn(Optional.of(connector));
        when(jobs.findByCompanyId(anyLong())).thenReturn(List.of());
        when(connector.fetch(any(), any(), any(), any(), any())).thenReturn(List.of());

        DiscoveryService svc = new DiscoveryService(
                companies, jobs, runs, profiles, factory, new MatchService(),
                new AppProps(null, null, new AppProps.Scheduler(true, "0 0 */2 * * *", "UTC", 0, 1)),
                mock(ThirdPartyJobService.class));

        ScheduleRun run = svc.runAll("MANUAL");

        assertEquals(1, run.companiesScanned);
        verify(connector, times(1)).fetch(any(), any(), any(), any(), any());
    }
}
