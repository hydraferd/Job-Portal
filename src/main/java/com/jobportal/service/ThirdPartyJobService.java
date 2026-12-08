package com.jobportal.service;

import com.jobportal.connector.OpenPortalFetcher;
import com.jobportal.connector.OpenPortalFetcher.FetchResult;
import com.jobportal.connector.OpenPortalFetcher.OpenPortalJob;
import com.jobportal.domain.Profile;
import com.jobportal.domain.ThirdPartyJob;
import com.jobportal.repo.ProfileRepo;
import com.jobportal.repo.ThirdPartyJobRepo;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ThirdPartyJobService {
    private static final Logger log = LoggerFactory.getLogger(ThirdPartyJobService.class);
    public static final List<String> PORTAL_NAMES = List.of("Remotive", "Jobicy", "Himalayas", "Arbeitnow");

    public record SyncSummary(int fetched, int saved, int matched, long totalRecent,
                              long matchedRecent, List<String> errors) {}

    private final AtomicBoolean syncing = new AtomicBoolean();
    private final ThirdPartyJobRepo repo;
    private final ProfileRepo profiles;
    private final OpenPortalFetcher fetcher;
    private final MatchService match;

    public ThirdPartyJobService(ThirdPartyJobRepo repo, ProfileRepo profiles,
                                OpenPortalFetcher fetcher, MatchService match) {
        this.repo = repo;
        this.profiles = profiles;
        this.fetcher = fetcher;
        this.match = match;
    }

    public boolean isSyncing() {
        return syncing.get();
    }

    public SyncSummary sync() {
        if (!syncing.compareAndSet(false, true)) {
            throw new IllegalStateException("3rd party portal sync is already in progress");
        }
        try {
            Profile profile = profiles.findById(1L).orElseThrow();
            Instant cutoff = JobFreshness.cutoff(profile);
            FetchResult fetchResult = fetcher.fetchAll(cutoff);
            Map<String, ThirdPartyJob> existingByKey = new HashMap<>();
            for (ThirdPartyJob existing : repo.findAll()) {
                existingByKey.put(key(existing.portalName, existing.externalId), existing);
            }

            List<ThirdPartyJob> toSave = new ArrayList<>();
            int newSaved = 0;
            for (OpenPortalJob item : fetchResult.jobs()) {
                if (!JobFreshness.isRecent(item.postedAt(), Instant.now(), cutoff)) continue;
                String boundedExternalId = boundExternalId(item.externalId());
                String k = key(item.portalName(), boundedExternalId);
                ThirdPartyJob entity = existingByKey.get(k);
                boolean isNew = entity == null;
                if (isNew) {
                    entity = new ThirdPartyJob();
                    entity.portalName = item.portalName();
                    entity.externalId = boundedExternalId;
                    entity.discoveredAt = Instant.now();
                    existingByKey.put(k, entity);
                }
                entity.companyName = item.companyName();
                entity.title = item.title();
                entity.location = item.location();
                entity.url = item.url();
                entity.description = item.description();
                if (item.postedAt() != null) entity.postedAt = item.postedAt();
                applyScore(entity, profile);
                toSave.add(entity);
                if (isNew) newSaved++;
            }

            if (!toSave.isEmpty()) repo.saveAll(toSave);
            int matchedInBatch = (int) toSave.stream().filter(j -> j.matched).count();
            long totalRecent = repo.countRecent(cutoff);
            long matchedRecent = repo.countRecentMatched(profile.minMatchScore, cutoff);
            log.info("[3RD PARTY SYNC] fetched={} | saved={} | matchedInBatch={} | errors={}",
                    fetchResult.jobs().size(), newSaved, matchedInBatch, fetchResult.errors().size());
            return new SyncSummary(fetchResult.jobs().size(), newSaved, matchedInBatch,
                    totalRecent, matchedRecent, fetchResult.errors());
        } finally {
            syncing.set(false);
        }
    }

    @Transactional
    public void rescoreAll(Profile profile) {
        List<ThirdPartyJob> all = repo.findAll();
        if (all.isEmpty()) return;
        for (ThirdPartyJob job : all) {
            applyScore(job, profile);
        }
        repo.saveAll(all);
    }

    private void applyScore(ThirdPartyJob job, Profile profile) {
        MatchService.MatchResult result = match.evaluate(job.title, job.location, job.description, profile);
        job.matchScore = result.score();
        job.matched = result.matched();
        job.profileRequirementsMet = result.profileRequirementsMet();
    }

    private static String key(String portalName, String externalId) {
        return portalName + "|" + externalId;
    }

    static String boundExternalId(String externalId) {
        if (externalId == null || externalId.length() <= 500) return externalId;
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest(externalId.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(externalId.substring(0, 200)).append('#');
            for (byte b : hash) hex.append(String.format("%02x", b));
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            return externalId.substring(0, 500);
        }
    }
}
