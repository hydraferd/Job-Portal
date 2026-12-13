package com.jobportal.web;

import com.jobportal.domain.*;
import com.jobportal.repo.CompanyRepo;
import com.jobportal.repo.JobRepo;
import com.jobportal.repo.ProfileRepo;
import com.jobportal.service.JobFreshness;
import java.time.Instant;
import java.util.Comparator;
import java.util.Map;
import java.util.List;
import java.util.stream.Collectors;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/companies")
public class CompanyController {
    public record CompanySummary(Long id, String name, Platform platform, String boardToken,
            String careersUrl, boolean enabled, Instant lastSyncAt, long openings,
            CompanyCategory category, String hqCountry, String syncStatus, String disabledReason) {}

    private final CompanyRepo repo;
    private final JobRepo jobs;
    private final ProfileRepo profiles;
    public CompanyController(CompanyRepo repo, JobRepo jobs, ProfileRepo profiles) {
        this.repo = repo;
        this.jobs = jobs;
        this.profiles = profiles;
    }

    @GetMapping
    public List<CompanySummary> list() {
        var profile = profiles.findById(1L).orElseThrow();
        Map<Long, Long> openingsByCompany = jobs.recentStatsByCompany(JobFreshness.cutoff(profile)).stream()
                .collect(Collectors.toMap(row -> ((Number) row[0]).longValue(),
                        row -> ((Number) row[2]).longValue()));
        return repo.findAll().stream()
                .map(company -> new CompanySummary(company.id, company.name, company.platform,
                        company.boardToken, company.careersUrl, company.enabled, company.lastSyncAt,
                        openingsByCompany.getOrDefault(company.id, 0L),
                        company.category, company.hqCountry, company.syncStatus, company.disabledReason))
                .sorted(Comparator.comparingLong(CompanySummary::openings)
                        .thenComparing(CompanySummary::name, String.CASE_INSENSITIVE_ORDER))
                .toList();
    }

    @PostMapping public Company create(@RequestBody Company c) { c.id = null; return repo.save(validate(c)); }

    @PutMapping("/{id}") public Company update(@PathVariable Long id, @RequestBody Company c) {
        Company e = repo.findById(id).orElseThrow(() -> new IllegalArgumentException("Company not found"));
        e.name = c.name; e.platform = c.platform; e.boardToken = c.boardToken; e.careersUrl = c.careersUrl; e.enabled = c.enabled;
        if (c.category != null) e.category = c.category;
        if (c.hqCountry != null) e.hqCountry = c.hqCountry;
        if (c.enabled) e.disabledReason = null;
        return repo.save(validate(e));
    }

    @DeleteMapping("/{id}") public void delete(@PathVariable Long id) { repo.deleteById(id); }

    private Company validate(Company c) {
        if (c.name == null || c.name.isBlank() || c.platform == null) throw new IllegalArgumentException("name and platform are required");
        if (c.platform == Platform.CUSTOM && (c.careersUrl == null || c.careersUrl.isBlank()))
            throw new IllegalArgumentException("careersUrl is required for CUSTOM");
        if (c.platform == Platform.WORKDAY
                && (c.careersUrl == null || c.careersUrl.isBlank())
                && (c.boardToken == null || c.boardToken.isBlank()))
            throw new IllegalArgumentException("careersUrl or boardToken is required for WORKDAY");
        boolean token = c.platform == Platform.GREENHOUSE || c.platform == Platform.LEVER
                || c.platform == Platform.ASHBY || c.platform == Platform.SMARTRECRUITERS
                || c.platform == Platform.WORKABLE || c.platform == Platform.RECRUITEE || c.platform == Platform.PERSONIO;
        if (token && (c.boardToken == null || c.boardToken.isBlank())) throw new IllegalArgumentException("boardToken is required for " + c.platform);
        if ((c.platform == Platform.WORKABLE || c.platform == Platform.RECRUITEE || c.platform == Platform.PERSONIO)
                && !c.boardToken.matches("[A-Za-z0-9][A-Za-z0-9_-]*"))
            throw new IllegalArgumentException("boardToken must be a company subdomain for " + c.platform);
        return c;
    }
}
