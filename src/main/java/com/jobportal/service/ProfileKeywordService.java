package com.jobportal.service;

import com.jobportal.domain.Profile;
import com.jobportal.domain.Job;
import com.jobportal.repo.JobRepo;
import com.jobportal.repo.ProfileRepo;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ProfileKeywordService {
    private static final double SKILL_SCORE_WEIGHT = 50.0;
    private static final List<String> SKILL_CATALOG = List.of(
            "Java", "Spring Boot", "Spring", "Spring Cloud", "Hibernate", "Microservices", "REST API",
            "GraphQL", "gRPC", "SQL", "PostgreSQL", "MySQL", "Oracle", "MongoDB", "Redis", "Kafka",
            "RabbitMQ", "Elasticsearch", "Snowflake", "Python", "FastAPI", "Django", "Node.js",
            "TypeScript", "JavaScript", "React", "Next.js", "Angular", "Vue", "C#", ".NET", "C++", "Go",
            "AWS", "Azure", "Google Cloud", "Docker", "Kubernetes", "Terraform", "Jenkins",
            "CI/CD", "Maven", "Gradle", "Git", "Linux", "OAuth", "JWT", "Prometheus", "Grafana",
            "Selenium", "Cypress", "Playwright", "JUnit", "Mockito",
            "Machine Learning", "Artificial Intelligence", "Generative AI", "Data Analysis",
            "Data Engineering", "Spark", "Hadoop", "Power BI", "Tableau", "Agile", "Scrum",
            "DevOps", "system design", "problem solving", "communication");

    public record KeywordSuggestion(String keyword, int jobCount) {}
    public record ProfileSkillCoverage(String keyword, int jobsWithKeyword, int jobsMissingKeyword,
                                       double pointsLostPerMissingJob) {}
    public record KeywordSummary(String profileKeywords, int jobsAnalyzed,
                                 List<ProfileSkillCoverage> profileSkillCoverage,
                                 List<KeywordSuggestion> missingCommonKeywords) {}

    private final ProfileRepo profiles;
    private final JobRepo jobs;
    private final MatchService match;
    private final ThirdPartyJobService thirdPartyJobs;

    public ProfileKeywordService(ProfileRepo profiles, JobRepo jobs) {
        this(profiles, jobs, new MatchService(), null);
    }

    @Autowired
    public ProfileKeywordService(ProfileRepo profiles, JobRepo jobs, MatchService match,
                                 ThirdPartyJobService thirdPartyJobs) {
        this.profiles = profiles;
        this.jobs = jobs;
        this.match = match;
        this.thirdPartyJobs = thirdPartyJobs;
    }

    @Transactional
    public KeywordSummary addKeyword(String rawKeyword) {
        String keyword = rawKeyword == null ? "" : rawKeyword.trim();
        if (keyword.isBlank()) {
            throw new IllegalArgumentException("keyword is required");
        }
        String normalizedNew = MatchService.normalize(keyword);
        if (normalizedNew.isBlank()) {
            throw new IllegalArgumentException("keyword must contain alphanumeric characters");
        }
        Profile profile = profiles.findById(1L).orElseThrow();
        List<String> preserved = new ArrayList<>();
        Set<String> seenNormalized = new LinkedHashSet<>();
        if (profile.skills != null && !profile.skills.isBlank()) {
            for (String part : profile.skills.split(",")) {
                String trimmed = part.trim();
                if (trimmed.isEmpty()) continue;
                String norm = MatchService.normalize(trimmed);
                if (!norm.isBlank() && seenNormalized.add(norm)) {
                    preserved.add(trimmed);
                }
            }
        }
        if (seenNormalized.add(normalizedNew)) {
            preserved.add(keyword);
            profile.skills = String.join(", ", preserved);
            profile = profiles.save(profile);
            List<Job> existingJobs = jobs.findAll();
            for (Job job : existingJobs) {
                MatchService.MatchResult result = match.evaluate(job, profile);
                job.matchScore = result.score();
                job.matched = result.matched();
                job.profileRequirementsMet = result.profileRequirementsMet();
            }
            jobs.saveAll(existingJobs);
            if (thirdPartyJobs != null) {
                thirdPartyJobs.rescoreAll(profile);
            }
        }
        return getKeywords();
    }

    public KeywordSummary getKeywords() {
        Profile profile = profiles.findById(1L).orElseThrow();
        List<Job> recentJobs = jobs.findRecentJobsWithDescriptions(JobFreshness.cutoff(profile)).stream()
                .filter(job -> job.description != null && !job.description.isBlank())
                .filter(job -> MatchService.titleCompatible(job.title, profile)
                        && MatchService.locationCompatible(job.location, job.description, profile))
                .toList();
        List<String> jobText = recentJobs.stream()
                .map(job -> MatchService.normalize(job.title + " " + job.description)).toList();
        Map<String, String> uniqueSkillsByNormalized = new LinkedHashMap<>();
        for (String skill : MatchService.csv(profile.skills)) {
            String normalized = MatchService.normalize(skill);
            if (!normalized.isBlank()) {
                uniqueSkillsByNormalized.putIfAbsent(normalized, skill);
            }
        }
        Set<String> existing = uniqueSkillsByNormalized.keySet();
        List<ProfileSkillCoverage> coverage = uniqueSkillsByNormalized.entrySet().stream()
                .map(entry -> {
                    String normalized = entry.getKey();
                    int matchingJobs = (int) jobText.stream()
                            .filter(text -> MatchService.containsTerm(text, normalized)).count();
                    int missingJobs = jobText.size() - matchingJobs;
                    double penalty = uniqueSkillsByNormalized.isEmpty() ? 0
                            : Math.round(SKILL_SCORE_WEIGHT / uniqueSkillsByNormalized.size() * 10.0) / 10.0;
                    return new ProfileSkillCoverage(entry.getValue(), matchingJobs, missingJobs, penalty);
                })
                .sorted(Comparator.comparingInt(ProfileSkillCoverage::jobsMissingKeyword).reversed()
                        .thenComparing(ProfileSkillCoverage::keyword))
                .toList();
        List<KeywordSuggestion> missingCommonKeywords = SKILL_CATALOG.stream()
                .filter(keyword -> !existing.contains(MatchService.normalize(keyword)))
                .map(keyword -> new KeywordSuggestion(keyword, (int) jobText.stream()
                        .filter(text -> MatchService.containsTerm(text, MatchService.normalize(keyword))).count()))
                .filter(suggestion -> suggestion.jobCount() > 0)
                .sorted(Comparator.comparingInt(KeywordSuggestion::jobCount).reversed()
                        .thenComparing(KeywordSuggestion::keyword))
                .limit(40)
                .toList();
        return new KeywordSummary(profile.skills, recentJobs.size(), coverage, missingCommonKeywords);
    }
}
