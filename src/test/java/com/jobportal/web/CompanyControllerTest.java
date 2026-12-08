package com.jobportal.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.jobportal.domain.Company;
import com.jobportal.domain.Platform;
import com.jobportal.repo.CompanyRepo;
import com.jobportal.repo.JobRepo;
import com.jobportal.repo.ProfileRepo;
import com.jobportal.domain.Profile;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class CompanyControllerTest {
    @Test
    void listsEveryCompanyByAscendingRecentOpeningCount() {
        CompanyRepo companies = mock(CompanyRepo.class);
        JobRepo jobs = mock(JobRepo.class);
        ProfileRepo profiles = mock(ProfileRepo.class);
        when(profiles.findById(1L)).thenReturn(Optional.of(new Profile()));
        when(companies.findAll()).thenReturn(List.of(company(1L, "Zero"), company(2L, "Few"),
                company(3L, "More"), company(4L, "Also few")));
        when(jobs.recentStatsByCompany(any(Instant.class))).thenReturn(List.of(
                new Object[] {2L, "Few", 2L, 1L},
                new Object[] {3L, "More", 5L, 2L},
                new Object[] {4L, "Also few", 2L, 0L}));

        List<CompanyController.CompanySummary> result = new CompanyController(companies, jobs, profiles).list();

        assertEquals(List.of("Zero", "Also few", "Few", "More"),
                result.stream().map(CompanyController.CompanySummary::name).toList());
        assertEquals(List.of(0L, 2L, 2L, 5L),
                result.stream().map(CompanyController.CompanySummary::openings).toList());
    }

    private Company company(Long id, String name) {
        Company company = new Company();
        company.id = id;
        company.name = name;
        company.platform = Platform.CUSTOM;
        return company;
    }
}
