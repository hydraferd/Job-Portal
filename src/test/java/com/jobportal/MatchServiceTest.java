package com.jobportal;

import static org.junit.jupiter.api.Assertions.*;

import com.jobportal.domain.*;
import com.jobportal.service.MatchService;
import org.junit.jupiter.api.Test;

class MatchServiceTest {
    private final MatchService svc = new MatchService();

    private Profile profile() {
        Profile p = new Profile();
        p.skills = "java,spring boot,postgresql"; p.roles = "java developer,backend developer";
        p.locations = "bengaluru"; p.experienceYears = 5; p.minMatchScore = 60;
        return p;
    }
    private Job job(String title, String loc, String desc) {
        Job j = new Job(); j.title = title; j.location = loc; j.description = desc; return j;
    }

    @Test void strongMatch() {
        var r = svc.evaluate(job("Senior Java Developer", "Bengaluru, India", "Requires 4+ years of Java, Spring Boot and PostgreSQL"), profile());
        assertEquals(100, r.score());
        assertTrue(r.matched());
    }
    @Test void irrelevantTitleScoresZero() {
        var r = svc.evaluate(job("Marketing Manager", "Bengaluru", "Java Spring Boot PostgreSQL"), profile());
        assertEquals(0, r.score());
        assertFalse(r.matched());
    }
    @Test void roleMentionedOnlyInDescriptionDoesNotQualifyUnrelatedTitle() {
        Profile p = profile();
        p.roles = "spring boot";
        var r = svc.evaluate(job("Teamcenter CAD Integration Developer", "Bengaluru, India",
                "Your Profile: Java, Spring Boot, REST APIs and 4-6 years of Teamcenter CAD integration."), p);
        assertEquals(0, r.score());
        assertFalse(r.matched());
    }
    @Test void profileRoleMatchesEquivalentTitleWithDifferentWordOrder() {
        Profile p = profile();
        p.roles = "java developer,backend engineer";
        var r = svc.evaluate(job("Software Engineer III - Java, React, Cloud", "Bengaluru, India",
                "Requires 4 years of Java"), p);
        assertTrue(r.matched());
    }
    @Test void capgeminiTeamcenterJobDoesNotMatchJavaRolesFromDescription() {
        Profile p = profile();
        p.skills = "java,spring boot,microservices,rest,postgresql,hibernate,docker";
        p.roles = "java developer,senior java developer,spring boot,backend developer,backend engineer,"
                + "microservices,java full stack,full stack java,java engineer";
        p.locations = "india,banglore,pune,lucknow,gurugram,gurgoan,noida,ncr,delhi ncr";
        p.experienceYears = 5;
        p.minMatchScore = 70;
        Job aptiv = job("Aptiv Teamcenter EB Cable Integration Developer B2", "Bangalore, India",
                "Develop and support Teamcenter CAD integrations across NX, CATIA, Creo, and SolidWorks. "
                        + "Build integrations using Teamcenter SOA, Web Services, and REST APIs. "
                        + "Your Profile: 4-6 years of Teamcenter development with strong CAD Integration experience. "
                        + "Java, Spring Boot, JavaScript, C/C++, HTML, XML, JSON.");

        var result = svc.evaluate(aptiv, p);

        assertEquals(0, result.score());
        assertFalse(result.matched());
    }
    @Test void matcherUsesSkillsAndRolesSuppliedByTheSavedProfile() {
        Profile p = new Profile();
        p.skills = "python,fastapi,postgresql";
        p.roles = "python developer";
        p.locations = "bengaluru";
        p.experienceYears = 3;
        p.minMatchScore = 75;

        var pythonJob = svc.evaluate(job("Python Developer", "Bengaluru, India",
                "Requires 3 years of Python, FastAPI and PostgreSQL"), p);
        var unrelatedJob = svc.evaluate(job("Java Spring Boot Engineer", "Bengaluru, India",
                "Requires 3 years of Java and Spring Boot"), p);

        assertTrue(pythonJob.matched());
        assertEquals(0, unrelatedJob.score());
        assertFalse(unrelatedJob.matched());
    }
    @Test void weakMatchBelowThreshold() {
        var r = svc.evaluate(job("Java Developer", "Bengaluru", "Needs 10 years of Java"), profile());
        assertEquals(52, r.score());
        assertFalse(r.matched());
    }
    @Test void failedExperienceRequirementCannotReachSavedThreshold() {
        var r = svc.evaluate(job("Java Developer", "Bengaluru",
                "Needs 10 years of Java, Spring Boot and PostgreSQL"), profile());
        assertEquals(59, r.score());
        assertFalse(r.matched());
    }
    @Test void loweringThresholdDoesNotOverrideExperienceRequirement() {
        Job job = job("Java Developer", "Bengaluru",
                "Needs 10 years of Java, Spring Boot and PostgreSQL");
        Profile higherThreshold = profile();
        higherThreshold.minMatchScore = 80;
        Profile lowerThreshold = profile();
        lowerThreshold.minMatchScore = 40;
        var high = svc.evaluate(job, higherThreshold);
        var low = svc.evaluate(job, lowerThreshold);
        assertEquals(59, high.score());
        assertEquals(high.score(), low.score());
        assertFalse(high.matched());
        assertFalse(low.matched());
        assertFalse(low.profileRequirementsMet());
    }
    @Test void capgeminiExperienceRangeRejectsThreeYearProfileAtLowThreshold() {
        Profile p = profile();
        p.skills = "java";
        p.roles = "java solution architect";
        p.locations = "pune";
        p.experienceYears = 3;
        p.minMatchScore = 30;
        var r = svc.evaluate(job("Java Solution Architect", "Pune, IN",
                "Your Profile\nExperience - 12 - 15 Years\nStrong expertise in Java, AWS and Microservices"), p);
        assertEquals(59, r.score());
        assertFalse(r.profileRequirementsMet());
        assertFalse(r.matched());
    }
    @Test void minimumExperiencePhraseIsAppliedForAnyConnector() {
        Profile p = profile();
        p.experienceYears = 3;
        var r = svc.evaluate(job("Java Developer", "Bengaluru",
                "Minimum experience: 8 years. Requires Java, Spring Boot and PostgreSQL."), p);
        assertFalse(r.profileRequirementsMet());
        assertFalse(r.matched());
    }
    @Test void optionalExperienceDoesNotBecomeARequiredMinimum() {
        Profile p = profile();
        p.experienceYears = 3;
        var r = svc.evaluate(job("Java Developer", "Bengaluru",
                "5+ years of experience preferred. Requires Java, Spring Boot and PostgreSQL."), p);
        assertTrue(r.profileRequirementsMet());
        assertTrue(r.matched());
    }
    @Test void savedMinimumScoreControlsMatchedStatus() {
        Profile p = profile();
        p.minMatchScore = 85;
        Job job = job("Java Developer", "Bengaluru",
                "Requires 4 years of Java and Spring Boot");
        var highThreshold = svc.evaluate(job, p);
        Profile lowerThreshold = profile();
        var lowThreshold = svc.evaluate(job, lowerThreshold);
        assertEquals(83, highThreshold.score());
        assertEquals(highThreshold.score(), lowThreshold.score());
        assertFalse(highThreshold.matched());
        assertTrue(lowThreshold.matched());
    }
    @Test void partialSkillCoverageUsesSavedThresholdInsteadOfHiddenCoverageGate() {
        Profile p = profile();
        p.skills = "java,spring boot,microservices,rest,postgresql,hibernate,docker";
        p.minMatchScore = 50;
        Job job = job("Java Developer", "Bengaluru",
                "Requires 4 years of Java");

        var result = svc.evaluate(job, p);

        assertEquals(57, result.score());
        assertTrue(result.profileRequirementsMet());
        assertTrue(result.matched());

        p.minMatchScore = 60;
        assertFalse(svc.evaluate(job, p).matched());
    }
    @Test void jobsWithNoneOfTheProfileSkillsRemainIneligible() {
        Profile p = profile();
        p.skills = "kubernetes,kafka";
        p.minMatchScore = 30;

        var result = svc.evaluate(job("Java Developer", "Bengaluru",
                "Requires 4 years of Java"), p);

        assertFalse(result.profileRequirementsMet());
        assertFalse(result.matched());
    }
    @Test void locationCanBeReadFromDescriptionWhenFeedHasNoLocation() {
        var r = svc.evaluate(job("Senior Java Developer", "",
                "Location: Bengaluru\nRequires 4+ years of Java, Spring Boot and PostgreSQL"), profile());
        assertTrue(r.matched());
    }
    @Test void countryCodeAndDescriptionLocationAreCombinedWithListingLocation() {
        Profile p = profile();
        p.locations = "india";
        var r = svc.evaluate(job("Java Developer", "Pune, IN",
                "Primary Location: Pune, India\nRequires 4+ years of Java, Spring Boot and PostgreSQL"), p);
        assertTrue(r.profileRequirementsMet());
        assertTrue(r.matched());
    }
    @Test void locationMismatchScoresZero() {
        var r = svc.evaluate(job("Senior Java Developer", "Berlin, Germany", "Requires 4+ years of Java, Spring Boot and PostgreSQL"), profile());
        assertEquals(0, r.score());
        assertFalse(r.matched());
    }
    @Test void remoteRejectedWhenNotInPreferences() {
        var r = svc.evaluate(job("Senior Java Developer", "Remote", "Requires 4+ years of Java, Spring Boot and PostgreSQL"), profile());
        assertEquals(0, r.score());
        assertFalse(r.matched());
    }
    @Test void blankLocationRejectedWhenPreferencesSet() {
        var r = svc.evaluate(job("Senior Java Developer", "", "Requires 4+ years of Java, Spring Boot and PostgreSQL"), profile());
        assertEquals(0, r.score());
        assertFalse(r.matched());
    }
    @Test void remoteAcceptedWhenInPreferences() {
        Profile p = profile();
        p.locations = "bengaluru,remote";
        var r = svc.evaluate(job("Senior Java Developer", "Remote - India", "Requires 4+ years of Java, Spring Boot and PostgreSQL"), p);
        assertEquals(100, r.score());
        assertTrue(r.matched());
    }
    @Test void gurgaonAndGurugramMatchEachOther() {
        Profile gurugramProfile = profile();
        gurugramProfile.locations = "gurugram";
        var gurgaonJob = svc.evaluate(job("Senior Java Developer", "Gurgaon, Haryana",
                "Requires 4+ years of Java, Spring Boot and PostgreSQL"), gurugramProfile);
        assertEquals(100, gurgaonJob.score());
        assertTrue(gurgaonJob.matched());

        Profile gurgaonProfile = profile();
        gurgaonProfile.locations = "gurgaon";
        var gurugramJob = svc.evaluate(job("Senior Java Developer", "Gurugram, India",
                "Requires 4+ years of Java, Spring Boot and PostgreSQL"), gurgaonProfile);
        assertEquals(100, gurugramJob.score());
        assertTrue(gurugramJob.matched());
    }
    @Test void duplicateNormalizedSkillsDoNotDistortScore() {
        Profile clean = profile();
        clean.skills = "java,spring boot,nodejs";
        Profile duplicated = profile();
        duplicated.skills = "java, Java, spring boot, node.js, nodejs";
        Job j = job("Java Developer", "Bengaluru, India", "Requires 4 years of Java and Spring Boot");
        assertEquals(svc.evaluate(j, clean).score(), svc.evaluate(j, duplicated).score());
    }
    @Test void multiWordRoleRequiresAllNonGenericTerms() {
        Profile p = profile();
        p.roles = "java full stack";
        var pythonFullStack = svc.evaluate(job("Full Stack Python Developer", "Bengaluru, India",
                "Requires 4 years of Java, Spring Boot and PostgreSQL"), p);
        assertEquals(0, pythonFullStack.score());
        assertFalse(pythonFullStack.matched());

        var javaFullStack = svc.evaluate(job("Full Stack Java Engineer", "Bengaluru, India",
                "Requires 4 years of Java, Spring Boot and PostgreSQL"), p);
        assertEquals(100, javaFullStack.score());
        assertTrue(javaFullStack.matched());
    }
    @Test void enDashExperienceRangeUsesLowerBoundAndIgnoresCompanyHistory() {
        Profile p = profile();
        p.experienceYears = 5;
        var enDash = svc.evaluate(job("Senior Java Developer", "Bengaluru, India",
                "Celebrating 30 years of innovation. Requires 5\u20138 years of Java, Spring Boot and PostgreSQL."), p);
        assertEquals(100, enDash.score());
        assertTrue(enDash.profileRequirementsMet());
        assertTrue(enDash.matched());
    }
    @Test void skillAliasesMatchCommonJobDescriptionVariants() {
        Profile p = profile();
        p.skills = "postgresql,kubernetes,google cloud,microservices,rest api";
        var r = svc.evaluate(job("Java Developer", "Bengaluru, India",
                "Requires 4 years of Postgres, K8s, GCP, Microservice architecture and RESTful APIs."), p);
        assertEquals(100, r.score());
        assertTrue(r.matched());
    }
}
