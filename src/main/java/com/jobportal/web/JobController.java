package com.jobportal.web;

import com.jobportal.domain.Job;
import com.jobportal.domain.Platform;
import com.jobportal.repo.JobRepo;
import com.jobportal.repo.ProfileRepo;
import com.jobportal.service.JobFreshness;
import java.time.Instant;
import java.util.Set;
import java.util.Map;
import org.springframework.data.domain.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/jobs")
public class JobController {
    private static final Set<Platform> SERVICE_MNC_PLATFORMS = Set.of(
            Platform.INFOSYS, Platform.CAPGEMINI, Platform.MPHASIS, Platform.LTIMINDTREE);
    private final JobRepo repo;
    private final ProfileRepo profiles;
    public JobController(JobRepo repo, ProfileRepo profiles) {
        this.repo = repo;
        this.profiles = profiles;
    }

    @GetMapping
    public Page<Job> list(@RequestParam(required = false) Boolean matched,
                          @RequestParam(required = false) Boolean applied,
                          @RequestParam(defaultValue = "false") boolean serviceMnc,
                          @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size) {
        Pageable p = PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 100));
        var profile = profiles.findById(1L).orElseThrow();
        Instant cutoff = JobFreshness.cutoff(profile);
        int minimumScore = profile.minMatchScore;
        Page<Job> result;
        if (serviceMnc) {
            result = repo.findRecentServiceMncByMinimumScoreSortedByRecency(
                    SERVICE_MNC_PLATFORMS, Boolean.TRUE.equals(applied), minimumScore, cutoff, p);
        } else if (applied != null && matched != null) {
            result = matched
                    ? repo.findRecentAppliedByMinimumScoreSortedByRecency(applied, minimumScore, cutoff, p)
                    : repo.findRecentAppliedBelowMinimumScoreSortedByRecency(applied, minimumScore, cutoff, p);
        } else if (applied != null) {
            result = repo.findRecentByAppliedSortedByRecency(applied, cutoff, p);
        } else if (matched != null) {
            result = matched
                    ? repo.findRecentByMinimumScoreSortedByRecency(minimumScore, cutoff, p)
                    : repo.findRecentBelowMinimumScoreSortedByRecency(minimumScore, cutoff, p);
        } else {
            result = repo.findRecentSortedByRecency(cutoff, p);
        }
        result.getContent().forEach(job -> job.matched = job.profileRequirementsMet
                && job.matchScore > 0 && job.matchScore >= minimumScore);
        return result;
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
