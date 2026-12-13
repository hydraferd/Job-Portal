package com.jobportal.repo;

import com.jobportal.domain.CompanyCategory;
import com.jobportal.domain.Job;
import com.jobportal.domain.Platform;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.springframework.data.domain.*;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;

public interface JobRepo extends JpaRepository<Job, Long>, JpaSpecificationExecutor<Job> {
    boolean existsByCompanyIdAndExternalId(Long companyId, String externalId);
    List<Job> findByCompanyId(Long companyId);

    @Query("select j.externalId from Job j where j.company.id = :companyId")
    Set<String> findExternalIdsByCompanyId(@Param("companyId") Long companyId);

    @Query("select j.description from Job j where j.description is not null")
    List<String> findAllDescriptions();

    @Query("select j from Job j where j.description is not null and j.description <> '' and coalesce(j.postedAt, j.discoveredAt) >= :cutoff")
    List<Job> findRecentJobsWithDescriptions(@Param("cutoff") Instant cutoff);

    /** Recent jobs sorted by posting date, falling back to first discovery date when unavailable. */
    @Query("select j from Job j where coalesce(j.postedAt, j.discoveredAt) >= :cutoff order by coalesce(j.postedAt, j.discoveredAt) desc")
    Page<Job> findRecentSortedByRecency(@Param("cutoff") Instant cutoff, Pageable p);

    @Query("select j from Job j where j.profileRequirementsMet = true and j.matchScore > 0 and j.matchScore >= :minimumScore and coalesce(j.postedAt, j.discoveredAt) >= :cutoff order by coalesce(j.postedAt, j.discoveredAt) desc")
    Page<Job> findRecentByMinimumScoreSortedByRecency(@Param("minimumScore") int minimumScore,
            @Param("cutoff") Instant cutoff, Pageable p);

    @Query("select j from Job j where (j.profileRequirementsMet = false or j.matchScore = 0 or j.matchScore < :minimumScore) and coalesce(j.postedAt, j.discoveredAt) >= :cutoff order by coalesce(j.postedAt, j.discoveredAt) desc")
    Page<Job> findRecentBelowMinimumScoreSortedByRecency(@Param("minimumScore") int minimumScore,
            @Param("cutoff") Instant cutoff, Pageable p);

    @Query("select j from Job j where j.applied = :applied and coalesce(j.postedAt, j.discoveredAt) >= :cutoff order by coalesce(j.postedAt, j.discoveredAt) desc")
    Page<Job> findRecentByAppliedSortedByRecency(@Param("applied") boolean applied, @Param("cutoff") Instant cutoff, Pageable p);

    @Query("select j from Job j where j.applied = :applied and j.profileRequirementsMet = true and j.matchScore > 0 and j.matchScore >= :minimumScore and coalesce(j.postedAt, j.discoveredAt) >= :cutoff order by coalesce(j.postedAt, j.discoveredAt) desc")
    Page<Job> findRecentAppliedByMinimumScoreSortedByRecency(@Param("applied") boolean applied,
            @Param("minimumScore") int minimumScore, @Param("cutoff") Instant cutoff, Pageable p);

    @Query("select j from Job j where j.applied = :applied and (j.profileRequirementsMet = false or j.matchScore = 0 or j.matchScore < :minimumScore) and coalesce(j.postedAt, j.discoveredAt) >= :cutoff order by coalesce(j.postedAt, j.discoveredAt) desc")
    Page<Job> findRecentAppliedBelowMinimumScoreSortedByRecency(@Param("applied") boolean applied,
            @Param("minimumScore") int minimumScore, @Param("cutoff") Instant cutoff, Pageable p);

    @Query("select j from Job j where j.applied = :applied and j.profileRequirementsMet = true and j.matchScore > 0 and j.matchScore >= :minimumScore and j.company.category = :category and coalesce(j.postedAt, j.discoveredAt) >= :cutoff order by coalesce(j.postedAt, j.discoveredAt) desc")
    Page<Job> findRecentByCategoryAndMinimumScoreSortedByRecency(@Param("category") CompanyCategory category,
            @Param("applied") boolean applied, @Param("minimumScore") int minimumScore,
            @Param("cutoff") Instant cutoff, Pageable p);

    @Query("select j from Job j where j.applied = :applied and j.profileRequirementsMet = true and j.matchScore > 0 and j.matchScore >= :minimumScore and j.company.platform in :platforms and coalesce(j.postedAt, j.discoveredAt) >= :cutoff order by coalesce(j.postedAt, j.discoveredAt) desc")
    Page<Job> findRecentServiceMncByMinimumScoreSortedByRecency(@Param("platforms") Set<Platform> platforms,
            @Param("applied") boolean applied, @Param("minimumScore") int minimumScore,
            @Param("cutoff") Instant cutoff, Pageable p);

    long countByMatchedTrue();

    @Query("select j.company.name, count(j), sum(case when j.matched = true then 1 else 0 end) from Job j group by j.company.name order by j.company.name")
    List<Object[]> statsByCompany();

    @Query("select j.company.id, j.company.name, count(j), "
            + "sum(case when j.matched = true then 1 else 0 end) from Job j "
            + "where coalesce(j.postedAt, j.discoveredAt) >= :cutoff "
            + "group by j.company.id, j.company.name")
    List<Object[]> recentStatsByCompany(@Param("cutoff") Instant cutoff);

    @Query("select j.company.id, count(j), "
            + "sum(case when j.profileRequirementsMet = true and j.matchScore > 0 and j.matchScore >= :minimumScore then 1 else 0 end) "
            + "from Job j where j.company.category = :category and coalesce(j.postedAt, j.discoveredAt) >= :cutoff "
            + "group by j.company.id")
    List<Object[]> recentCategoryStatsByCompany(@Param("category") CompanyCategory category,
            @Param("minimumScore") int minimumScore, @Param("cutoff") Instant cutoff);

    // Delete jobs whose posting/discovery date is before the given cutoff. Returns count of deleted rows.
    // @Modifying
    // @Query("delete from Job j where coalesce(j.postedAt, j.discoveredAt) < :cutoff")
    // int deleteOlderThan(@Param("cutoff") Instant cutoff);
}
