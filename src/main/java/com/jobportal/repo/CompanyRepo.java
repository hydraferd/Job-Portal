package com.jobportal.repo;

import com.jobportal.domain.Company;
import com.jobportal.domain.Platform;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CompanyRepo extends JpaRepository<Company, Long> {
    List<Company> findByEnabledTrue();
    List<Company> findByPlatformOrderByIdAsc(Platform platform);
    List<Company> findByPlatformAndNameIgnoreCaseOrderByIdAsc(Platform platform, String name);
}
