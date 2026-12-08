package com.jobportal.web;

import com.jobportal.domain.ThirdPartyJob;
import com.jobportal.repo.ProfileRepo;
import com.jobportal.repo.ThirdPartyJobRepo;
import com.jobportal.service.JobFreshness;
import com.jobportal.service.ThirdPartyJobService;
import com.jobportal.service.ThirdPartyJobService.SyncSummary;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/third-party-jobs")
public class ThirdPartyJobController {
    public record Summary(long totalRecent, long matchedRecent, List<String> portals, boolean syncing) {}

    private final ThirdPartyJobRepo repo;
    private final ProfileRepo profiles;
    private final ThirdPartyJobService service;

    public ThirdPartyJobController(ThirdPartyJobRepo repo, ProfileRepo profiles, ThirdPartyJobService service) {
        this.repo = repo;
        this.profiles = profiles;
        this.service = service;
    }

    @GetMapping
    public Page<ThirdPartyJob> list(@RequestParam(required = false) Boolean matched,
                                    @RequestParam(required = false) String portal,
                                    @RequestParam(defaultValue = "0") int page,
                                    @RequestParam(defaultValue = "25") int size) {
        Pageable pageable = PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 100));
        var profile = profiles.findById(1L).orElseThrow();
        Instant cutoff = JobFreshness.cutoff(profile);
        int minimumScore = profile.minMatchScore;
        String portalFilter = portal == null ? "" : portal.trim().toLowerCase(Locale.ROOT);
        Page<ThirdPartyJob> result;
        if (matched == null) {
            result = repo.findRecent(portalFilter, cutoff, pageable);
        } else if (matched) {
            result = repo.findRecentMatched(portalFilter, minimumScore, cutoff, pageable);
        } else {
            result = repo.findRecentBelowMinimumScore(portalFilter, minimumScore, cutoff, pageable);
        }
        result.getContent().forEach(job -> job.matched = job.profileRequirementsMet
                && job.matchScore > 0 && job.matchScore >= minimumScore);
        return result;
    }

    @GetMapping("/summary")
    public Summary summary() {
        var profile = profiles.findById(1L).orElseThrow();
        Instant cutoff = JobFreshness.cutoff(profile);
        return new Summary(
                repo.countRecent(cutoff),
                repo.countRecentMatched(profile.minMatchScore, cutoff),
                ThirdPartyJobService.PORTAL_NAMES,
                service.isSyncing());
    }

    @PostMapping("/sync")
    public SyncSummary sync() {
        return service.sync();
    }

    @PatchMapping("/{id}/applied")
    public ThirdPartyJob setApplied(@PathVariable Long id, @RequestBody Map<String, Boolean> body) {
        ThirdPartyJob job = repo.findById(id).orElseThrow(() -> new IllegalArgumentException("Job not found"));
        boolean applied = Boolean.TRUE.equals(body.get("applied"));
        job.applied = applied;
        job.appliedAt = applied ? Instant.now() : null;
        return repo.save(job);
    }
}
