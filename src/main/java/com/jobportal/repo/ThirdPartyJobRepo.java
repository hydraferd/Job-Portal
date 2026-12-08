package com.jobportal.repo;

import com.jobportal.domain.ThirdPartyJob;
import java.time.Instant;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ThirdPartyJobRepo extends JpaRepository<ThirdPartyJob, Long> {
    @Query("select j from ThirdPartyJob j where (:portal = '' or lower(j.portalName) = :portal) "
            + "and coalesce(j.postedAt, j.discoveredAt) >= :cutoff "
            + "order by coalesce(j.postedAt, j.discoveredAt) desc")
    Page<ThirdPartyJob> findRecent(@Param("portal") String portal, @Param("cutoff") Instant cutoff, Pageable pageable);

    @Query("select j from ThirdPartyJob j where (:portal = '' or lower(j.portalName) = :portal) "
            + "and j.profileRequirementsMet = true and j.matchScore > 0 and j.matchScore >= :minimumScore "
            + "and coalesce(j.postedAt, j.discoveredAt) >= :cutoff "
            + "order by coalesce(j.postedAt, j.discoveredAt) desc")
    Page<ThirdPartyJob> findRecentMatched(@Param("portal") String portal, @Param("minimumScore") int minimumScore,
            @Param("cutoff") Instant cutoff, Pageable pageable);

    @Query("select j from ThirdPartyJob j where (:portal = '' or lower(j.portalName) = :portal) "
            + "and (j.profileRequirementsMet = false or j.matchScore = 0 or j.matchScore < :minimumScore) "
            + "and coalesce(j.postedAt, j.discoveredAt) >= :cutoff "
            + "order by coalesce(j.postedAt, j.discoveredAt) desc")
    Page<ThirdPartyJob> findRecentBelowMinimumScore(@Param("portal") String portal,
            @Param("minimumScore") int minimumScore, @Param("cutoff") Instant cutoff, Pageable pageable);

    @Query("select count(j) from ThirdPartyJob j where j.profileRequirementsMet = true and j.matchScore > 0 "
            + "and j.matchScore >= :minimumScore and coalesce(j.postedAt, j.discoveredAt) >= :cutoff")
    long countRecentMatched(@Param("minimumScore") int minimumScore, @Param("cutoff") Instant cutoff);

    @Query("select count(j) from ThirdPartyJob j where coalesce(j.postedAt, j.discoveredAt) >= :cutoff")
    long countRecent(@Param("cutoff") Instant cutoff);
}
