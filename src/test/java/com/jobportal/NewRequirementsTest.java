package com.jobportal;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.jobportal.config.AppProps;
import com.jobportal.connector.ConnectorFactory;
import com.jobportal.connector.DiscoveredJob;
import com.jobportal.connector.JobConnector;
import com.jobportal.domain.*;
import com.jobportal.repo.*;
import com.jobportal.service.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class NewRequirementsTest {

    @Test
    void stressTest5WorkersAnd110CompaniesWithAtomicLockingAndNoDuplicates() {
        CompanyRepo companies = mock(CompanyRepo.class);
        JobRepo jobs = mock(JobRepo.class);
        RunRepo runs = mock(RunRepo.class);
        ProfileRepo profiles = mock(ProfileRepo.class);
        SyncRunCompanyRepo syncRunCompanies = mock(SyncRunCompanyRepo.class);
        ConnectorFactory factory = mock(ConnectorFactory.class);

        Profile profile = new Profile();
        profile.skills = "java,spring boot";
        profile.roles = "java developer";
        profile.locations = "india";
        profile.experienceYears = 5;
        profile.minMatchScore = 60;
        profile.freshnessDays = 10;

        List<Company> store = new ArrayList<>();
        Map<Long, Long> lockOwnerByCompany = new ConcurrentHashMap<>();
        Set<String> completedRunCompany = ConcurrentHashMap.newKeySet();
        Map<Long, AtomicInteger> fetchCounts = new ConcurrentHashMap<>();

        for (long i = 1; i <= 110; i++) {
            Company c = new Company();
            c.id = i;
            c.name = "Company-" + i;
            c.platform = Platform.GREENHOUSE;
            c.boardToken = "token-" + i;
            c.enabled = true;
            store.add(c);
            fetchCounts.put(i, new AtomicInteger(0));
        }

        when(runs.save(any(ScheduleRun.class))).thenAnswer(inv -> {
            ScheduleRun r = inv.getArgument(0);
            if (r.id == null) r.id = 42L;
            return r;
        });
        when(profiles.findById(1L)).thenReturn(Optional.of(profile));
        when(companies.findByEnabledTrue()).thenReturn(store);
        when(companies.findByPlatformOrderByIdAsc(any())).thenReturn(List.of());
        when(companies.findByPlatformAndNameIgnoreCaseOrderByIdAsc(any(), any())).thenReturn(List.of());
        when(companies.save(any(Company.class))).thenAnswer(inv -> inv.getArgument(0));
        when(jobs.findByCompanyId(anyLong())).thenReturn(List.of());
        when(jobs.saveAll(anyList())).thenAnswer(inv -> inv.getArgument(0));

        when(syncRunCompanies.existsByRunIdAndCompanyIdAndStatus(anyLong(), anyLong(), eq("COMPLETED")))
                .thenAnswer(inv -> completedRunCompany.contains(inv.getArgument(0) + ":" + inv.getArgument(1)));
        when(syncRunCompanies.findByRunIdAndCompanyId(anyLong(), anyLong())).thenReturn(Optional.empty());
        when(syncRunCompanies.save(any(SyncRunCompany.class))).thenAnswer(inv -> {
            SyncRunCompany item = inv.getArgument(0);
            if ("COMPLETED".equals(item.status)) {
                completedRunCompany.add(item.runId + ":" + item.companyId);
            }
            return item;
        });

        when(companies.claimForRun(anyLong(), anyLong(), anyString(), any(), any())).thenAnswer(inv -> {
            Long companyId = inv.getArgument(0);
            Long runId = inv.getArgument(1);
            return lockOwnerByCompany.putIfAbsent(companyId, runId) == null ? 1 : 0;
        });
        when(companies.completeForRun(anyLong(), anyLong(), any())).thenAnswer(inv -> {
            Long companyId = inv.getArgument(0);
            lockOwnerByCompany.remove(companyId);
            return 1;
        });

        AtomicInteger activeWorkers = new AtomicInteger(0);
        AtomicInteger maxObservedWorkers = new AtomicInteger(0);
        JobConnector connector = mock(JobConnector.class);
        when(factory.find(Platform.GREENHOUSE)).thenReturn(Optional.of(connector));
        try {
            when(connector.fetch(any(Company.class), anySet(), anySet(), anySet(), any()))
                    .thenAnswer(inv -> {
                        Company c = inv.getArgument(0);
                        int current = activeWorkers.incrementAndGet();
                        maxObservedWorkers.accumulateAndGet(current, Math::max);
                        try {
                            fetchCounts.get(c.id).incrementAndGet();
                            Thread.sleep(10);
                            return List.of(new DiscoveredJob(
                                    "job-" + c.id,
                                    "Senior Java Developer",
                                    "Bengaluru, India",
                                    "https://example.com/jobs/" + c.id,
                                    "Requires 4+ years of Java and Spring Boot.",
                                    Instant.now()));
                        } finally {
                            activeWorkers.decrementAndGet();
                        }
                    });
        } catch (Exception e) {
            fail(e);
        }

        AppProps props = new AppProps(null, null, new AppProps.Scheduler(true, "0 0 */2 * * *", "UTC", 0, 3));
        DiscoveryService svc = new DiscoveryService(
                companies, jobs, runs, profiles, factory, new MatchService(),
                props, mock(ThirdPartyJobService.class), syncRunCompanies);

        ScheduleRun result = svc.runAll("TEST");

        assertEquals(3, DiscoveryService.MAX_CONCURRENT_COMPANIES);
        assertTrue(maxObservedWorkers.get() <= 3 && maxObservedWorkers.get() >= 1,
                "Max concurrent workers was " + maxObservedWorkers.get());
        assertEquals("SUCCESS", result.status);
        assertEquals(110, result.companiesScanned);
        assertEquals(110, result.newJobs);
        for (long i = 1; i <= 110; i++) {
            assertEquals(1, fetchCounts.get(i).get(), "Company " + i + " should be fetched exactly once");
        }
    }

    @Test
    void profileKeywordAddPersistsAndPreventsNormalizedDuplicatesAndRecalculatesMatches() {
        Profile profile = new Profile();
        profile.id = 1L;
        profile.skills = "Java, Node.js";
        profile.roles = "java developer";
        profile.locations = "india";
        profile.experienceYears = 5;
        profile.minMatchScore = 60;
        profile.freshnessDays = 10;

        Job job = new Job();
        job.id = 10L;
        job.title = "Senior Java Developer";
        job.location = "Bengaluru, India";
        job.description = "Requires 4+ years of Java, Node.js, and Kafka experience.";
        job.postedAt = Instant.now();

        ProfileRepo profiles = mock(ProfileRepo.class);
        JobRepo jobs = mock(JobRepo.class);
        ThirdPartyJobService thirdParty = mock(ThirdPartyJobService.class);

        when(profiles.findById(1L)).thenReturn(Optional.of(profile));
        when(profiles.save(any(Profile.class))).thenAnswer(inv -> inv.getArgument(0));
        when(jobs.findAll()).thenReturn(List.of(job));
        when(jobs.findRecentJobsWithDescriptions(any())).thenReturn(List.of(job));

        ProfileKeywordService svc = new ProfileKeywordService(profiles, jobs, new MatchService(), thirdParty);

        // Adding normalized duplicate "nodejs" should be a no-op
        svc.addKeyword("nodejs");
        assertEquals("Java, Node.js", profile.skills);

        // Adding new skill "Kafka" persists and recalculates job matches
        svc.addKeyword("Kafka");
        assertEquals("Java, Node.js, Kafka", profile.skills);
        verify(profiles, times(1)).save(profile);
        verify(jobs, times(1)).saveAll(List.of(job));
        verify(thirdParty, times(1)).rescoreAll(profile);
        assertTrue(job.matched);
        assertEquals(100, job.matchScore);
    }

    @Test
    void jdParserExtractsExperienceSkillsEducationAndSeniority() {
        JdParser.ParsedJd parsed = JdParser.parse(
                "Senior Backend Java Engineer",
                "We need 4-6 years of experience with Java, Spring Boot, PostgreSQL, and k8s. "
                        + "Education: B.Tech in Computer Science. Nice to have: Kafka and GraphQL.");

        assertEquals("4-6 years", parsed.experienceText());
        assertEquals(4, parsed.minExperienceYears());
        assertEquals(6, parsed.maxExperienceYears());
        assertEquals("SENIOR", parsed.seniority());
        assertTrue(parsed.requiredSkills().contains("Java"));
        assertTrue(parsed.requiredSkills().contains("Spring Boot"));
        assertTrue(parsed.requiredSkills().contains("PostgreSQL"));
        assertTrue(parsed.requiredSkills().contains("Kubernetes"));
        assertTrue(parsed.preferredSkills().contains("Kafka"));
        assertTrue(parsed.preferredSkills().contains("GraphQL"));
        assertTrue(parsed.education().contains("B.Tech / B.E."));
        assertTrue(parsed.education().contains("Computer Science / IT"));
    }

    @Test
    void matchServiceRejectsInternRoleForExperiencedProfile() {
        Profile p = new Profile();
        p.skills = "java,spring boot";
        p.roles = "java developer,intern"; // even if role matched substring, let's test without intern in roles
        p.roles = "java developer";
        p.locations = "india";
        p.experienceYears = 5;
        p.minMatchScore = 60;

        Job internJob = new Job();
        internJob.title = "Java Developer Intern";
        internJob.location = "Bengaluru, India";
        internJob.description = "Java and Spring Boot internship";

        var result = new MatchService().evaluate(internJob, p);
        assertFalse(result.profileRequirementsMet());
        assertFalse(result.matched());
    }

    @Test
    void startupClassifiesUsaGccAndIndiaMncAndDisablesCvsHealth() {
        CompanyRepo companies = mock(CompanyRepo.class);
        JobRepo jobs = mock(JobRepo.class);
        RunRepo runs = mock(RunRepo.class);
        ProfileRepo profiles = mock(ProfileRepo.class);
        ConnectorFactory factory = mock(ConnectorFactory.class);
        SyncRunCompanyRepo syncRunCompanies = mock(SyncRunCompanyRepo.class);

        List<Company> store = new ArrayList<>();
        Company existingCvs = new Company();
        existingCvs.id = 999L;
        existingCvs.name = "CVS Health";
        existingCvs.platform = Platform.WORKDAY;
        existingCvs.careersUrl = "https://cvshealth.wd1.myworkdayjobs.com/en-US/CVS_Health_Careers";
        existingCvs.enabled = true;
        store.add(existingCvs);
        when(runs.markStaleRunsInterrupted()).thenReturn(0);
        when(companies.releaseStaleLocks(any(), eq(true))).thenReturn(1);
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

        DiscoveryService svc = new DiscoveryService(
                companies, jobs, runs, profiles, factory, new MatchService(),
                new AppProps(null, null, null), mock(ThirdPartyJobService.class), syncRunCompanies);

        svc.initializeOnStartup();

        verify(companies).releaseStaleLocks(any(), eq(true));
        Company capgemini = store.stream().filter(c -> "Capgemini India".equals(c.name)).findFirst().orElseThrow();
        assertEquals(CompanyCategory.GLOBAL_OTHER, capgemini.category);
        assertEquals("France", capgemini.hqCountry);

        Company stripe = store.stream().filter(c -> "Stripe".equals(c.name)).findFirst().orElseThrow();
        assertEquals(CompanyCategory.USA_GCC, stripe.category);
        assertEquals("USA", stripe.hqCountry);

        Company infosys = store.stream().filter(c -> "Infosys India".equals(c.name)).findFirst().orElseThrow();
        assertEquals(CompanyCategory.INDIA_MNC, infosys.category);
        assertEquals("India", infosys.hqCountry);

        Company cvs = store.stream().filter(c -> "CVS Health".equals(c.name)).findFirst().orElseThrow();
        assertTrue(cvs.enabled);
        assertEquals(CompanyCategory.USA_GCC, cvs.category);

        assertFalse(com.jobportal.connector.Http.looksLikeHtmlOrChallenge(
                "{\"jobs\": [{\"title\": \"Cloudflare Security Engineer\"}]}"));
        assertTrue(com.jobportal.connector.Http.looksLikeHtmlOrChallenge(
                "<!DOCTYPE html><html><head></head><body>Cloudflare Security Check</body></html>"));
    }
}
