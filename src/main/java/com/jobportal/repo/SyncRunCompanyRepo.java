package com.jobportal.repo;

import com.jobportal.domain.SyncRunCompany;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SyncRunCompanyRepo extends JpaRepository<SyncRunCompany, Long> {
    Optional<SyncRunCompany> findByRunIdAndCompanyId(Long runId, Long companyId);
    boolean existsByRunIdAndCompanyIdAndStatus(Long runId, Long companyId, String status);
}
