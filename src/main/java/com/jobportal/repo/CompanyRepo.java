package com.jobportal.repo;

import com.jobportal.domain.Company;
import com.jobportal.domain.CompanyCategory;
import com.jobportal.domain.Platform;
import java.time.Instant;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface CompanyRepo extends JpaRepository<Company, Long> {
    List<Company> findByEnabledTrue();
    List<Company> findByCategoryAndEnabledTrue(CompanyCategory category);
    List<Company> findByPlatformOrderByIdAsc(Platform platform);
    List<Company> findByPlatformAndNameIgnoreCaseOrderByIdAsc(Platform platform, String name);

    @Modifying
    @Transactional
    @Query("update Company c set c.lockedByRunId = :runId, c.lockedByWorker = :worker, "
            + "c.lockExpiresAt = :expiresAt, c.syncStatus = 'CLAIMED' "
            + "where c.id = :companyId and c.enabled = true "
            + "and (c.lockedByRunId is null or c.lockExpiresAt < :now) "
            + "and (c.lastRunId is null or c.lastRunId <> :runId)")
    int claimForRun(@Param("companyId") Long companyId,
                    @Param("runId") Long runId,
                    @Param("worker") String worker,
                    @Param("now") Instant now,
                    @Param("expiresAt") Instant expiresAt);

    @Modifying
    @Transactional
    @Query("update Company c set c.lockedByRunId = null, c.lockedByWorker = null, "
            + "c.lockExpiresAt = null, c.syncStatus = 'COMPLETED', c.lastRunId = :runId, "
            + "c.lastSyncAt = :finishedAt, c.consecutiveFailures = 0, c.lastError = null, "
            + "c.nextRetryAt = null, c.lastHttpStatus = 200 "
            + "where c.id = :companyId and c.lockedByRunId = :runId")
    int completeForRun(@Param("companyId") Long companyId,
                       @Param("runId") Long runId,
                       @Param("finishedAt") Instant finishedAt);

    @Modifying
    @Transactional
    @Query("update Company c set c.lockedByRunId = null, c.lockedByWorker = null, "
            + "c.lockExpiresAt = null, c.syncStatus = :status, "
            + "c.consecutiveFailures = c.consecutiveFailures + 1, c.lastError = :error, "
            + "c.nextRetryAt = :nextRetryAt, c.lastHttpStatus = :httpStatus "
            + "where c.id = :companyId and c.lockedByRunId = :runId")
    int failForRun(@Param("companyId") Long companyId,
                   @Param("runId") Long runId,
                   @Param("status") String status,
                   @Param("error") String error,
                   @Param("nextRetryAt") Instant nextRetryAt,
                   @Param("httpStatus") Integer httpStatus);

    @Modifying
    @Transactional
    @Query("update Company c set c.lockedByRunId = null, c.lockedByWorker = null, "
            + "c.lockExpiresAt = null, c.syncStatus = 'IDLE' "
            + "where c.lockedByRunId is not null and (c.lockExpiresAt is null or c.lockExpiresAt < :now or :force = true)")
    int releaseStaleLocks(@Param("now") Instant now, @Param("force") boolean force);
}
