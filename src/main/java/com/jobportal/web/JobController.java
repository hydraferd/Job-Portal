package com.jobportal.web;

import com.jobportal.domain.CompanyCategory;
import com.jobportal.domain.Job;
import com.jobportal.repo.CompanyRepo;
import com.jobportal.repo.JobRepo;
import com.jobportal.repo.ProfileRepo;
import com.jobportal.service.JobFreshness;
import jakarta.persistence.criteria.Predicate;
import java.time.Instant;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.*;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/jobs")
public class JobController {
    public record CategoryCompanyCount(Long id, String name, String hqCountry, long totalJobs, long matchedJobs) {}
    public record CategorySummary(CompanyCategory category, long totalJobs, long matchedJobs,
                                  List<CategoryCompanyCount> companies) {}

    private final JobRepo repo;
    private final ProfileRepo profiles;
    private final CompanyRepo companies;

    public JobController(JobRepo repo, ProfileRepo profiles) {
        this(repo, profiles, null);
    }

    @Autowired
    public JobController(JobRepo repo, ProfileRepo profiles, CompanyRepo companies) {
        this.repo = repo;
        this.profiles = profiles;
        this.companies = companies;
    }

    public Page<Job> list(Boolean matched, Boolean applied, boolean serviceMnc, int page, int size) {
        return list(matched, applied, serviceMnc, null, null, null, null, null, "recent", page, size);
    }

    @GetMapping
    public Page<Job> list(@RequestParam(required = false) Boolean matched,
                          @RequestParam(required = false) Boolean applied,
                          @RequestParam(defaultValue = "false") boolean serviceMnc,
                          @RequestParam(required = false) CompanyCategory category,
                          @RequestParam(required = false) Long companyId,
                          @RequestParam(required = false) String q,
                          @RequestParam(required = false) String location,
                          @RequestParam(required = false) String skill,
                          @RequestParam(defaultValue = "recent") String sort,
                          @RequestParam(defaultValue = "0") int page,
                          @RequestParam(defaultValue = "25") int size) {
        var profile = profiles.findById(1L).orElseThrow();
        Instant cutoff = JobFreshness.cutoff(profile);
        int minimumScore = profile.minMatchScore;

        CompanyCategory effectiveCategory = serviceMnc ? CompanyCategory.INDIA_MNC : category;
        Boolean effectiveMatched = serviceMnc ? Boolean.TRUE : matched;
        Boolean effectiveApplied = serviceMnc ? Boolean.FALSE : applied;

        boolean hasAdvancedFilter = effectiveCategory != null || companyId != null
                || (q != null && !q.isBlank()) || (location != null && !location.isBlank())
                || (skill != null && !skill.isBlank()) || !"recent".equalsIgnoreCase(sort);

        Page<Job> result;
        if (!hasAdvancedFilter) {
            Pageable p = PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 100));
            if (effectiveApplied != null && effectiveMatched != null) {
                result = effectiveMatched
                        ? repo.findRecentAppliedByMinimumScoreSortedByRecency(effectiveApplied, minimumScore, cutoff, p)
                        : repo.findRecentAppliedBelowMinimumScoreSortedByRecency(effectiveApplied, minimumScore, cutoff, p);
            } else if (effectiveApplied != null) {
                result = repo.findRecentByAppliedSortedByRecency(effectiveApplied, cutoff, p);
            } else if (effectiveMatched != null) {
                result = effectiveMatched
                        ? repo.findRecentByMinimumScoreSortedByRecency(minimumScore, cutoff, p)
                        : repo.findRecentBelowMinimumScoreSortedByRecency(minimumScore, cutoff, p);
            } else {
                result = repo.findRecentSortedByRecency(cutoff, p);
            }
        } else {
            Sort jpaSort = switch (sort == null ? "recent" : sort.toLowerCase(Locale.ROOT)) {
                case "score" -> Sort.by(Sort.Order.desc("matchScore"), Sort.Order.desc("postedAt"), Sort.Order.desc("discoveredAt"));
                case "company" -> Sort.by(Sort.Order.asc("company.name"), Sort.Order.desc("matchScore"));
                case "title" -> Sort.by(Sort.Order.asc("title"), Sort.Order.desc("matchScore"));
                default -> Sort.by(Sort.Order.desc("postedAt"), Sort.Order.desc("discoveredAt"));
            };
            Pageable p = PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 100), jpaSort);
            Specification<Job> spec = buildSpec(effectiveCategory, effectiveMatched, effectiveApplied,
                    companyId, q, location, skill, minimumScore, cutoff);
            result = repo.findAll(spec, p);
        }

        result.getContent().forEach(job -> job.matched = job.profileRequirementsMet
                && job.matchScore > 0 && job.matchScore >= minimumScore);
        return result;
    }

    @GetMapping("/category-summary")
    public CategorySummary categorySummary(@RequestParam CompanyCategory category) {
        var profile = profiles.findById(1L).orElseThrow();
        Instant cutoff = JobFreshness.cutoff(profile);
        int minimumScore = profile.minMatchScore;

        Specification<Job> spec = buildSpec(category, null, null, null, null, null, null, minimumScore, cutoff);
        List<Job> recentJobs = repo.findAll(spec);

        Map<Long, long[]> countsByCompany = new HashMap<>();
        long total = 0;
        long matchedTotal = 0;
        for (Job j : recentJobs) {
            total++;
            boolean isMatched = j.profileRequirementsMet && j.matchScore > 0 && j.matchScore >= minimumScore;
            if (isMatched) matchedTotal++;
            long[] arr = countsByCompany.computeIfAbsent(j.company.id, k -> new long[2]);
            arr[0]++;
            if (isMatched) arr[1]++;
        }

        List<CategoryCompanyCount> companyCounts = companies.findByCategoryAndEnabledTrue(category).stream()
                .map(c -> {
                    long[] arr = countsByCompany.getOrDefault(c.id, new long[] {0, 0});
                    return new CategoryCompanyCount(c.id, c.name, c.hqCountry, arr[0], arr[1]);
                })
                .sorted(Comparator.comparingLong(CategoryCompanyCount::totalJobs).reversed()
                        .thenComparing(CategoryCompanyCount::name, String.CASE_INSENSITIVE_ORDER))
                .toList();

        return new CategorySummary(category, total, matchedTotal, companyCounts);
    }

    private Specification<Job> buildSpec(CompanyCategory category, Boolean matched, Boolean applied,
                                         Long companyId, String q, String location, String skill,
                                         int minimumScore, Instant cutoff) {
        return (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            predicates.add(cb.greaterThanOrEqualTo(
                    cb.coalesce(root.get("postedAt"), root.get("discoveredAt")), cutoff));

            if (category != null) {
                predicates.add(cb.equal(root.get("company").get("category"), category));
            }
            if (companyId != null) {
                predicates.add(cb.equal(root.get("company").get("id"), companyId));
            }
            if (applied != null) {
                predicates.add(cb.equal(root.get("applied"), applied));
            }
            if (matched != null) {
                if (matched) {
                    predicates.add(cb.isTrue(root.get("profileRequirementsMet")));
                    predicates.add(cb.greaterThan(root.get("matchScore"), 0));
                    predicates.add(cb.greaterThanOrEqualTo(root.get("matchScore"), minimumScore));
                } else {
                    predicates.add(cb.or(
                            cb.isFalse(root.get("profileRequirementsMet")),
                            cb.equal(root.get("matchScore"), 0),
                            cb.lessThan(root.get("matchScore"), minimumScore)));
                }
            }
            if (q != null && !q.isBlank()) {
                String pattern = "%" + q.trim().toLowerCase(Locale.ROOT) + "%";
                predicates.add(cb.or(
                        cb.like(cb.lower(root.get("title")), pattern),
                        cb.like(cb.lower(root.get("company").get("name")), pattern),
                        cb.like(cb.lower(cb.coalesce(root.get("location"), "")), pattern),
                        cb.like(cb.lower(cb.coalesce(root.get("extractedSkills"), "")), pattern)
                ));
            }
            if (location != null && !location.isBlank()) {
                String locPattern = "%" + location.trim().toLowerCase(Locale.ROOT) + "%";
                predicates.add(cb.like(cb.lower(cb.coalesce(root.get("location"), "")), locPattern));
            }
            if (skill != null && !skill.isBlank()) {
                String skillPattern = "%" + skill.trim().toLowerCase(Locale.ROOT) + "%";
                predicates.add(cb.or(
                        cb.like(cb.lower(cb.coalesce(root.get("extractedSkills"), "")), skillPattern),
                        cb.like(cb.lower(cb.coalesce(root.get("preferredSkills"), "")), skillPattern),
                        cb.like(cb.lower(root.get("title")), skillPattern)
                ));
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };
    }

    @PatchMapping("/{id}/applied")
    public Job setApplied(@PathVariable Long id, @RequestBody Map<String, Boolean> body) {
        Job j = repo.findById(id).orElseThrow(() -> new IllegalArgumentException("Job not found"));
        boolean applied = Boolean.TRUE.equals(body.get("applied"));
        j.applied = applied;
        j.appliedAt = applied ? Instant.now() : null;
        return repo.save(j);
    }
}
