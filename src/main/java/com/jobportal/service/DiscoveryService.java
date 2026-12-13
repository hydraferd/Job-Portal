package com.jobportal.service;

import com.jobportal.config.AppProps;
import com.jobportal.connector.*;
import com.jobportal.domain.*;
import com.jobportal.repo.*;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DiscoveryService {
    private static final Logger log = LoggerFactory.getLogger(DiscoveryService.class);
    public static final int MAX_CONCURRENT_COMPANIES = 3;
    private static final int MAX_DESCRIPTION_CHARS = 25_000;
    private static final int PROGRESS_FLUSH_INTERVAL = 5;
    private static final Duration LOCK_TTL = Duration.ofMinutes(10);
    private static final int MAX_COMPANY_RETRIES = 1;
    private static final int AUTO_DISABLE_FAILURE_THRESHOLD = 5;

    private final AtomicBoolean running = new AtomicBoolean();
    private final Semaphore workerSemaphore = new Semaphore(MAX_CONCURRENT_COMPANIES);
    private final Set<String> inFlightCompanies = ConcurrentHashMap.newKeySet();
    private final CompanyRepo companies; private final JobRepo jobs; private final RunRepo runs;
    private final ProfileRepo profiles; private final ConnectorFactory factory;
    private final MatchService match; private final AppProps props;
    private final ThirdPartyJobService thirdPartyJobs;
    private final SyncRunCompanyRepo syncRunCompanies;

    public DiscoveryService(CompanyRepo companies, JobRepo jobs, RunRepo runs, ProfileRepo profiles,
                            ConnectorFactory factory, MatchService match, AppProps props,
                            ThirdPartyJobService thirdPartyJobs) {
        this(companies, jobs, runs, profiles, factory, match, props, thirdPartyJobs, null);
    }

    @Autowired
    public DiscoveryService(CompanyRepo companies, JobRepo jobs, RunRepo runs, ProfileRepo profiles,
                            ConnectorFactory factory, MatchService match, AppProps props,
                            ThirdPartyJobService thirdPartyJobs, SyncRunCompanyRepo syncRunCompanies) {
        this.companies = companies; this.jobs = jobs; this.runs = runs; this.profiles = profiles;
        this.factory = factory; this.match = match; this.props = props;
        this.thirdPartyJobs = thirdPartyJobs;
        this.syncRunCompanies = syncRunCompanies;
    }

    public boolean isRunning() { return running.get(); }

    enum FetchOutcome { SUCCESS, HTTP_429, HTTP_403, INVALID_HTML, INVALID_URL, RETRY_PENDING, FAILED, SKIPPED }
    record CompanyResult(int jobsFound, int newJobs, int matchedJobs, int duplicates,
                         boolean failed, FetchOutcome outcome, String logMessage) {}
    private record CompanyTask(Company company, long startedAtMs) {}

    @EventListener(ApplicationReadyEvent.class)
    @Transactional
    public void initializeOnStartup() {
        int updated = runs.markStaleRunsInterrupted();
        if (updated > 0) {
            log.warn("[STARTUP] Marked {} stale RUNNING discovery run(s) as INTERRUPTED", updated);
        }
        int released = companies.releaseStaleLocks(Instant.now(), true);
        if (released > 0) {
            log.warn("[STARTUP] Released {} stale company sync lock(s) for crash recovery", released);
        }
        ensureBuiltInCompanies();
        Profile profile = profiles.findById(1L).orElseThrow();
        match.rescoreAllJobs(jobs, profile, true);
        thirdPartyJobs.rescoreAll(profile);
    }

    public ScheduleRun runAll(String trigger) {
        if (!running.compareAndSet(false, true)) throw new IllegalStateException("A discovery run is already in progress");
        long runStartMs = System.currentTimeMillis();
        ScheduleRun run = new ScheduleRun();
        run.triggerType = trigger; run.startedAt = Instant.now(); run.status = "RUNNING";
        StringBuilder sb = new StringBuilder();
        ExecutorService workers = null;
        boolean workersCompleted = false;
        try {
            run = runs.save(run);
            Profile profile = profiles.findById(1L).orElseThrow();
            ensureBuiltInCompanies();
            Instant freshnessCutoff = JobFreshness.cutoff(profile);
            List<Company> enabled = deduplicateCompanies(companies.findByEnabledTrue());
            Instant runNow = Instant.now();
            List<Company> eligible = new ArrayList<>();
            int cooldownSkipped = 0;
            for (Company c : enabled) {
                if (c.nextRetryAt != null && c.nextRetryAt.isAfter(runNow)) {
                    cooldownSkipped++;
                    log.info("[RETRY COOLDOWN] company={} platform={} status=RETRY_PENDING nextRetry={}",
                            c.name, c.platform, c.nextRetryAt);
                    continue;
                }
                eligible.add(c);
            }
            int workerCount = Math.max(1, Math.min(MAX_CONCURRENT_COMPANIES, eligible.size()));
            workers = Executors.newFixedThreadPool(workerCount,
                    Thread.ofPlatform().name("discovery-company-", 0).factory());
            CompletionService<CompanyResult> completion = new ExecutorCompletionService<>(workers);
            Map<Future<CompanyResult>, CompanyTask> pending = new IdentityHashMap<>();
            Iterator<Company> companiesToScan = eligible.iterator();
            int activeWorkers = 0;
            boolean submittedCompany = false;
            EnumMap<FetchOutcome, Integer> outcomeCounts = new EnumMap<>(FetchOutcome.class);
            List<String> failedDetails = new ArrayList<>();

            log.info("[DISCOVERY START] trigger={} | enabledCompanies={} | eligible={} | cooldownSkipped={} | maxConcurrentCompanies={}",
                    trigger, enabled.size(), eligible.size(), cooldownSkipped, workerCount);
            while (companiesToScan.hasNext() || activeWorkers > 0) {
                while (companiesToScan.hasNext() && activeWorkers < workerCount) {
                    Company c = companiesToScan.next();
                    run.companiesScanned++;
                    String startMsg = String.format("[PULL START] company=%s | platform=%s",
                            c.name, c.platform);
                    log.info(startMsg);
                    appendBoundedLog(sb, startMsg);

                    Optional<JobConnector> connector = factory.find(c.platform);
                    if (connector.isEmpty()) {
                        run.failures++;
                        String msg = String.format(
                                "[PULL SKIP] company=%s | platform=%s | reason=discovery not supported",
                                c.name, c.platform);
                        log.warn(msg);
                        appendBoundedLog(sb, msg);
                        continue;
                    }

                    if (submittedCompany) pause();
                    submittedCompany = true;
                    JobConnector selectedConnector = connector.get();
                    final Long runId = run.id;
                    Future<CompanyResult> future = completion.submit(
                            () -> processCompany(runId, c, selectedConnector, profile, freshnessCutoff));
                    pending.put(future, new CompanyTask(c, System.currentTimeMillis()));
                    activeWorkers++;
                }

                if (activeWorkers > 0) {
                    Future<CompanyResult> completed = completion.poll(30, TimeUnit.SECONDS);
                    if (completed == null) {
                        long now = System.currentTimeMillis();
                        String activeCompanies = pending.values().stream()
                                .sorted(Comparator.comparing(task -> task.company().name))
                                .map(task -> String.format("%s=%ds", task.company().name,
                                        (now - task.startedAtMs()) / 1000))
                                .collect(java.util.stream.Collectors.joining(", "));
                        String waitMsg = "[PULL WAIT] activeCompanies=" + activeCompanies;
                        log.info(waitMsg);
                        sb.append(waitMsg).append('\n');
                        persistProgress(run, sb);
                        continue;
                    }
                    CompanyTask task = pending.remove(completed);
                    Company c = task.company();
                    activeWorkers--;
                    try {
                        CompanyResult result = completed.get();
                        run.jobsFound += result.jobsFound();
                        run.newJobs += result.newJobs();
                        run.matchedJobs += result.matchedJobs();
                        run.duplicates += result.duplicates();
                        outcomeCounts.merge(result.outcome(), 1, Integer::sum);
                        if (result.failed()) {
                            run.failures++;
                            failedDetails.add(result.logMessage());
                            log.error(result.logMessage());
                        } else {
                            log.info(result.logMessage());
                        }
                        sb.append(result.logMessage()).append('\n');
                    } catch (ExecutionException e) {
                        run.failures++;
                        String msg = String.format("[PULL FAIL] company=%s | platform=%s | error=%s",
                                c.name, c.platform, e.getCause() == null ? e.getMessage() : e.getCause().getMessage());
                        if (e.getCause() == null) log.error(msg);
                        else log.error(msg, e.getCause());
                        appendBoundedLog(sb, msg);
                    }
                    if ((run.companiesScanned % PROGRESS_FLUSH_INTERVAL) == 0 || activeWorkers == 0) {
                        persistProgress(run, sb);
                    }
                }
            }
            workersCompleted = true;
            run.status = run.failures == 0 ? "SUCCESS"
                    : run.failures < run.companiesScanned ? "PARTIAL" : "FAILED";
            String report = String.format(
                    "[FETCH REPORT] attempted=%d | success=%d | http429=%d | http403=%d | invalidHtml=%d | invalidUrl=%d | retryPending=%d | cooldownSkipped=%d | jobsFetched=%d | jobsSaved=%d | duplicatesSkipped=%d | failed=%d",
                    run.companiesScanned,
                    outcomeCounts.getOrDefault(FetchOutcome.SUCCESS, 0),
                    outcomeCounts.getOrDefault(FetchOutcome.HTTP_429, 0),
                    outcomeCounts.getOrDefault(FetchOutcome.HTTP_403, 0),
                    outcomeCounts.getOrDefault(FetchOutcome.INVALID_HTML, 0),
                    outcomeCounts.getOrDefault(FetchOutcome.INVALID_URL, 0),
                    outcomeCounts.getOrDefault(FetchOutcome.RETRY_PENDING, 0) + cooldownSkipped,
                    cooldownSkipped,
                    run.jobsFound,
                    run.newJobs,
                    run.duplicates,
                    run.failures);
            log.info(report);
            sb.append(report).append('\n');
            for (String detail : failedDetails) {
                log.warn("[FETCH REPORT DETAIL] {}", detail);
            }
        } catch (Exception e) {
            run.status = "FAILED";
            String errMsg = String.format("[DISCOVERY ERROR] error=%s", e.getMessage());
            sb.append(errMsg).append('\n');
            log.error(errMsg, e);
        } finally {
            if (workers != null) {
                if (workersCompleted) workers.shutdown();
                else workers.shutdownNow();
                try {
                    if (!workers.awaitTermination(30, TimeUnit.SECONDS)) workers.shutdownNow();
                } catch (InterruptedException e) {
                    workers.shutdownNow();
                    Thread.currentThread().interrupt();
                }
            }
            run.finishedAt = Instant.now();
            run.log = sb.length() > 20000 ? sb.substring(0, 20000) : sb.toString();
            try {
                run = runs.save(run);
            } finally {
                running.set(false);
            }
            long elapsedMs = System.currentTimeMillis() - runStartMs;
            log.info("[DISCOVERY END]   status={} | companies={} | pulled={} | saved={} | matched={} | duplicates={} | failures={} | durationMs={}",
                    run.status, run.companiesScanned, run.jobsFound, run.newJobs, run.matchedJobs, run.duplicates, run.failures, elapsedMs);
        }
        return run;
    }

    CompanyResult processCompany(Company c, JobConnector connector, Profile profile,
                                 Instant freshnessCutoff) {
        return processCompany(null, c, connector, profile, freshnessCutoff);
    }

    CompanyResult processCompany(Long runId, Company c, JobConnector connector, Profile profile,
                                 Instant freshnessCutoff) {
        long companyStartMs = System.currentTimeMillis();
        int pulled = 0;
        int saved = 0;
        int matched = 0;
        int duplicates = 0;
        int skipped = 0;

        try {
            workerSemaphore.acquire();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new CompanyResult(0, 0, 0, 0, true, FetchOutcome.FAILED,
                    String.format("[PULL FAIL] company=%s | platform=%s | error=interrupted waiting for worker slot", c.name, c.platform));
        }
        try {
            List<String> acquiredKeys = claimCompanyKeys(c);
            if (acquiredKeys.isEmpty()) {
                String msg = String.format(
                        "[PULL SKIP] company=%s | platform=%s | reason=company already being processed by another thread",
                        c.name, c.platform);
                log.warn(msg);
                return new CompanyResult(0, 0, 0, 0, false, FetchOutcome.SKIPPED, msg);
            }

            boolean dbClaimed = false;
            SyncRunCompany runItem = null;
            String workerName = Thread.currentThread().getName();
            String targetUrl = c.careersUrl != null && !c.careersUrl.isBlank() ? c.careersUrl : c.boardToken;
            log.debug("company={} platform={} slug={} worker={} action=FETCH_START url={}",
                    c.name, c.platform, c.boardToken, workerName, targetUrl);
            try {
                if (runId != null && c.id != null && syncRunCompanies != null) {
                    if (syncRunCompanies.existsByRunIdAndCompanyIdAndStatus(runId, c.id, "COMPLETED")) {
                        String msg = String.format(
                                "[PULL SKIP] company=%s | platform=%s | runId=%d | reason=already completed in this run",
                                c.name, c.platform, runId);
                        log.info(msg);
                        return new CompanyResult(0, 0, 0, 0, false, FetchOutcome.SKIPPED, msg);
                    }
                    Instant now = Instant.now();
                    Instant expiresAt = now.plus(LOCK_TTL);
                    int updated = companies.claimForRun(c.id, runId, workerName, now, expiresAt);
                    if (updated == 0) {
                        String msg = String.format(
                                "[PULL SKIP] company=%s | platform=%s | runId=%d | reason=locked by another worker or run",
                                c.name, c.platform, runId);
                        log.warn(msg);
                        return new CompanyResult(0, 0, 0, 0, false, FetchOutcome.SKIPPED, msg);
                    }
                    dbClaimed = true;
                    try {
                        Optional<SyncRunCompany> existingItem = syncRunCompanies.findByRunIdAndCompanyId(runId, c.id);
                        if (existingItem.isPresent()) {
                            runItem = existingItem.get();
                            if ("COMPLETED".equals(runItem.status)) {
                                companies.completeForRun(c.id, runId, Instant.now());
                                return new CompanyResult(0, 0, 0, 0, false, FetchOutcome.SKIPPED,
                                        String.format("[PULL SKIP] company=%s | runId=%d | reason=already completed", c.name, runId));
                            }
                            runItem.status = "CLAIMED";
                            runItem.workerName = workerName;
                            runItem.claimedAt = now;
                            runItem.lockExpiresAt = expiresAt;
                            runItem.attemptCount++;
                        } else {
                            runItem = new SyncRunCompany();
                            runItem.runId = runId;
                            runItem.companyId = c.id;
                            runItem.status = "CLAIMED";
                            runItem.workerName = workerName;
                            runItem.claimedAt = now;
                            runItem.lockExpiresAt = expiresAt;
                            runItem.attemptCount = 1;
                        }
                        runItem = syncRunCompanies.save(runItem);
                    } catch (DataIntegrityViolationException race) {
                        companies.releaseStaleLocks(Instant.now(), false);
                        String msg = String.format(
                                "[PULL SKIP] company=%s | platform=%s | runId=%d | reason=unique constraint prevented duplicate claim",
                                c.name, c.platform, runId);
                        log.warn(msg);
                        return new CompanyResult(0, 0, 0, 0, false, FetchOutcome.SKIPPED, msg);
                    }
                }

                List<Job> existingJobs = jobs.findByCompanyId(c.id);
                Map<String, Job> existingById = new HashMap<>();
                Set<String> missingDescriptionIds = new HashSet<>();
                Set<String> staleExternalIds = new HashSet<>();
                for (Job existing : existingJobs) {
                    existingById.put(existing.externalId, existing);
                    if (existing.description == null || existing.description.isBlank()
                            || existing.description.equalsIgnoreCase(existing.title)
                            || existing.postedAt == null) {
                        missingDescriptionIds.add(existing.externalId);
                    }
                    if ((existing.postedAt != null || existing.discoveredAt != null)
                            && !JobFreshness.isRecent(existing.postedAt, existing.discoveredAt, freshnessCutoff)) {
                        staleExternalIds.add(existing.externalId);
                    }
                }
                Set<String> existingIds = new HashSet<>(existingById.keySet());
                List<DiscoveredJob> found = fetchWithControlledRetry(
                        c, connector, existingIds, missingDescriptionIds, staleExternalIds, profile);
                pulled = found.size();
                List<Job> toSave = new ArrayList<>();
                List<Job> enriched = new ArrayList<>();
                for (DiscoveredJob d : found) {
                    Job existing = d.externalId() == null ? null : existingById.get(d.externalId());
                    if (existing != null) {
                        duplicates++;
                        boolean changed = false;
                        if (d.postedAt() != null && !d.postedAt().equals(existing.postedAt)) {
                            existing.postedAt = d.postedAt();
                            changed = true;
                        }
                        if (d.description() != null && !d.description().isBlank()
                                && (existing.description == null || existing.description.isBlank()
                                || existing.description.equalsIgnoreCase(existing.title))) {
                            existing.title = d.title();
                            existing.location = d.location();
                            existing.url = d.url();
                            existing.description = d.description();
                            changed = true;
                        }
                        if (changed || existing.extractedSkills == null) {
                            JdParser.populate(existing);
                        }
                        MatchService.MatchResult result = match.evaluate(existing, profile);
                        if (changed || existing.matchScore != result.score()
                                || existing.matched != result.matched()
                                || existing.profileRequirementsMet != result.profileRequirementsMet()) {
                            existing.matchScore = result.score();
                            existing.matched = result.matched();
                            existing.profileRequirementsMet = result.profileRequirementsMet();
                            enriched.add(existing);
                        }
                        continue;
                    }
                    if (!JobFreshness.isRecent(d.postedAt(), Instant.now(), freshnessCutoff)) {
                        skipped++;
                        continue;
                    }
                    Job job = prepareJob(c, d, profile, existingIds);
                    if (job == null) {
                        if (d.externalId() != null && existingIds.contains(d.externalId())) duplicates++;
                        else skipped++;
                    } else {
                        toSave.add(job);
                        existingIds.add(job.externalId);
                    }
                }
                if (!toSave.isEmpty()) {
                    jobs.saveAll(toSave);
                    saved = toSave.size();
                    matched = (int) toSave.stream().filter(job -> job.matched).count();
                }
                if (!enriched.isEmpty()) jobs.saveAll(enriched);

                Instant finishedAt = Instant.now();
                if (dbClaimed && runId != null && c.id != null) {
                    companies.completeForRun(c.id, runId, finishedAt);
                    if (runItem != null && syncRunCompanies != null) {
                        runItem.status = "COMPLETED";
                        runItem.finishedAt = finishedAt;
                        runItem.jobsFound = pulled;
                        runItem.newJobs = saved;
                        runItem.errorMessage = null;
                        syncRunCompanies.save(runItem);
                    }
                } else {
                    c.lastSyncAt = finishedAt;
                    companies.save(c);
                }
                long durationMs = System.currentTimeMillis() - companyStartMs;
                String msg = String.format(
                        "[PULL OK]   company=%s | platform=%s | worker=%s | jobsFetched=%d | jobsSaved=%d | matched=%d | duplicatesSkipped=%d | skipped=%d | durationMs=%d",
                        c.name, c.platform, workerName, pulled, saved, matched, duplicates, skipped, durationMs);
                return new CompanyResult(pulled, saved, matched, duplicates, false, FetchOutcome.SUCCESS, msg);
            } catch (Exception e) {
                long durationMs = System.currentTimeMillis() - companyStartMs;
                String err = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                if (err.length() > 950) err = err.substring(0, 950);
                FetchOutcome outcome = classifyFailure(e);
                Integer httpStatus = e instanceof Http.EndpointBlockedException b ? b.statusCode() : null;
                boolean retryPending = outcome == FetchOutcome.HTTP_429 || outcome == FetchOutcome.RETRY_PENDING;
                Instant nextRetry = retryPending ? Instant.now().plus(Duration.ofMinutes(30)) : null;
                String dbStatus = retryPending ? "RETRY_PENDING" : "FAILED";
                if (dbClaimed && runId != null && c.id != null) {
                    companies.failForRun(c.id, runId, dbStatus, err, nextRetry, httpStatus);
                    if (runItem != null && syncRunCompanies != null) {
                        runItem.status = dbStatus;
                        runItem.finishedAt = Instant.now();
                        runItem.errorMessage = err;
                        syncRunCompanies.save(runItem);
                    }
                    if (!retryPending) {
                        handleEndpointHealthFailure(c, e, err);
                    } else {
                        log.info("[RETRY_PENDING] company={} platform={} status={} nextRetry={} reason={}",
                                c.name, c.platform, httpStatus, nextRetry, err);
                    }
                }
                String msg = String.format(
                        "[PULL FAIL] company=%s | platform=%s | worker=%s | outcome=%s | durationMs=%d | error=%s",
                        c.name, c.platform, workerName, outcome, durationMs, err);
                return new CompanyResult(pulled, saved, matched, duplicates, true, outcome, msg);
            } finally {
                inFlightCompanies.removeAll(acquiredKeys);
            }
        } finally {
            workerSemaphore.release();
        }
    }

    private List<DiscoveredJob> fetchWithControlledRetry(
            Company c, JobConnector connector, Set<String> existingIds,
            Set<String> missingDescriptionIds, Set<String> staleExternalIds, Profile profile) throws Exception {
        for (int attempt = 0; ; attempt++) {
            try {
                return connector.fetch(c, existingIds, missingDescriptionIds, staleExternalIds, profile);
            } catch (Http.EndpointBlockedException blocked) {
                throw blocked;
            } catch (Exception e) {
                if (attempt >= MAX_COMPANY_RETRIES) throw e;
                log.warn("[PULL RETRY] company={} | platform={} | attempt={}/{} | error={}",
                        c.name, c.platform, attempt + 1, MAX_COMPANY_RETRIES, e.getMessage());
                Thread.sleep(1500L * (attempt + 1));
            }
        }
    }

    private FetchOutcome classifyFailure(Exception e) {
        if (e instanceof Http.EndpointBlockedException b) {
            if (b.statusCode() == 429) return FetchOutcome.HTTP_429;
            if (b.statusCode() == 403) return FetchOutcome.HTTP_403;
            if (b.challengeHtml()) return FetchOutcome.INVALID_HTML;
        }
        String msg = e.getMessage() == null ? "" : e.getMessage().toLowerCase(Locale.ROOT);
        if (msg.contains("404") || msg.contains("illegalargument")) return FetchOutcome.INVALID_URL;
        if (msg.contains("429")) return FetchOutcome.HTTP_429;
        if (msg.contains("403")) return FetchOutcome.HTTP_403;
        return FetchOutcome.FAILED;
    }

    private void handleEndpointHealthFailure(Company c, Exception e, String err) {
        if (c.id == null) return;
        companies.findById(c.id).ifPresent(fresh -> {
            if (fresh.consecutiveFailures >= AUTO_DISABLE_FAILURE_THRESHOLD) {
                fresh.enabled = false;
                fresh.disabledReason = err;
                companies.save(fresh);
                log.warn("[COMPANY DISABLED] company={} | platform={} | failures={} | reason={}",
                        fresh.name, fresh.platform, fresh.consecutiveFailures, err);
            }
        });
    }

    private List<Company> deduplicateCompanies(List<Company> enabled) {
        List<Company> unique = new ArrayList<>();
        Set<Long> seenIds = new HashSet<>();
        Set<String> seenKeys = new HashSet<>();
        for (Company c : enabled) {
            if (c.id != null && !seenIds.add(c.id)) {
                log.warn("[PULL SKIP] company={} | platform={} | reason=duplicate company id={}",
                        c.name, c.platform, c.id);
                continue;
            }
            String key = companyKey(c);
            if (!seenKeys.add(key)) {
                log.warn("[PULL SKIP] company={} | platform={} | reason=duplicate active company feed",
                        c.name, c.platform);
                continue;
            }
            unique.add(c);
        }
        return unique;
    }

    private List<String> claimCompanyKeys(Company c) {
        List<String> keys = new ArrayList<>(2);
        String feedKey = companyKey(c);
        if (!inFlightCompanies.add(feedKey)) return List.of();
        keys.add(feedKey);
        if (c.id != null) {
            String idKey = "id|" + c.id;
            if (!inFlightCompanies.add(idKey)) {
                inFlightCompanies.remove(feedKey);
                return List.of();
            }
            keys.add(idKey);
        }
        return keys;
    }

    static String companyKey(Company c) {
        if (c.boardToken != null && !c.boardToken.isBlank()) {
            return c.platform + "|token|" + c.boardToken.trim().toLowerCase(Locale.ROOT);
        }
        if (c.careersUrl != null && !c.careersUrl.isBlank()) {
            String url = c.careersUrl.trim().toLowerCase(Locale.ROOT);
            while (url.endsWith("/")) url = url.substring(0, url.length() - 1);
            return c.platform + "|url|" + url;
        }
        return c.platform + "|singleton";
    }

    private synchronized void ensureBuiltInCompanies() {
        // India-headquartered MNCs & Indian tech/fintech/SaaS
        ensureBuiltInCompany(Platform.INFOSYS, "Infosys India", CompanyCategory.INDIA_MNC, "India");
        ensureBuiltInCompany(Platform.MPHASIS, "Mphasis India", CompanyCategory.INDIA_MNC, "India");
        ensureBuiltInCompany(Platform.LTIMINDTREE, "LTIMindtree India", CompanyCategory.INDIA_MNC, "India");
        ensureBuiltInCompany(Platform.VODAFONE_IDEA, "Vodafone Idea India", CompanyCategory.INDIA_MNC, "India");
        List<Company> viCompanies = companies.findByPlatformOrderByIdAsc(Platform.VODAFONE_IDEA);
        if (!viCompanies.isEmpty()) {
            Company vi = viCompanies.get(0);
            String viUrl = "https://careers.vodafoneidea.com/go/All-Current-Job-Opportunities/4268701/";
            if (!viUrl.equals(vi.careersUrl)) {
                vi.careersUrl = viUrl;
                companies.save(vi);
            }
        }
        ensureBuiltInOracleCompany("Zensar Technologies",
                "https://fa-etvl-saasfaprod1.fa.ocs.oraclecloud.com/hcmUI/CandidateExperience/en/sites/CX_1/jobs",
                CompanyCategory.INDIA_MNC, "India");
        ensureBuiltInOracleCompany("Hexaware Technologies",
                "https://fa-etqo-saasfaprod1.fa.ocs.oraclecloud.com/hcmUI/CandidateExperience/en/sites/CX_1/jobs",
                CompanyCategory.INDIA_MNC, "India");
        ensureBuiltInOracleCompany("Kotak Mahindra Bank",
                "https://hcbt.fa.em2.oraclecloud.com/hcmUI/CandidateExperience/en/sites/CX/jobs",
                CompanyCategory.INDIA_MNC, "India");
        ensureBuiltInBoardCompany(Platform.LEVER, "Paytm", "paytm", CompanyCategory.INDIA_MNC, "India");
        ensureBuiltInBoardCompany(Platform.LEVER, "Paytm Payments Services", "paytmpayments", CompanyCategory.INDIA_MNC, "India");
        ensureBuiltInBoardCompany(Platform.SMARTRECRUITERS, "ixigo", "ixigo", CompanyCategory.INDIA_MNC, "India");
        ensureBuiltInBoardCompany(Platform.WORKABLE, "Apna", "apna", CompanyCategory.INDIA_MNC, "India");
        ensureBuiltInBoardCompany(Platform.RECRUITEE, "Infopro Learning", "infoprolearning", CompanyCategory.INDIA_MNC, "India");
        // Newly verified Indian fintech/product/SaaS
        ensureBuiltInBoardCompany(Platform.GREENHOUSE, "Razorpay", "razorpaysoftwareprivatelimited", CompanyCategory.INDIA_MNC, "India");
        ensureBuiltInBoardCompany(Platform.GREENHOUSE, "InMobi", "inmobi", CompanyCategory.INDIA_MNC, "India");
        ensureBuiltInBoardCompany(Platform.LEVER, "Meesho", "meesho", CompanyCategory.INDIA_MNC, "India");
        ensureBuiltInBoardCompany(Platform.LEVER, "CRED", "cred", CompanyCategory.INDIA_MNC, "India");
        ensureBuiltInBoardCompany(Platform.LEVER, "Hevo Data", "hevodata", CompanyCategory.INDIA_MNC, "India");
        ensureBuiltInBoardCompany(Platform.LEVER, "Zeta", "zeta", CompanyCategory.INDIA_MNC, "India");
        ensureBuiltInBoardCompany(Platform.ASHBY, "Sarvam", "sarvam", CompanyCategory.INDIA_MNC, "India");

        // USA-headquartered GCCs / Engineering Centers in India
        ensureBuiltInCompany(Platform.CISCO, "Cisco", CompanyCategory.USA_GCC, "USA");
        ensureBuiltInOracleCompany("JPMorgan Chase",
                "https://jpmc.fa.oraclecloud.com/hcmUI/CandidateExperience/en/sites/CX_1001/jobs?location=India",
                CompanyCategory.USA_GCC, "USA");
        ensureBuiltInOracleCompany("EXL",
                "https://fa-ewjt-saasfaprod1.fa.ocs.oraclecloud.com/hcmUI/CandidateExperience/en/sites/CX_2/jobs",
                CompanyCategory.USA_GCC, "USA");
        ensureBuiltInWorkdayCompany("Expedia Group", "https://expedia.wd108.myworkdayjobs.com/en-US/Search", CompanyCategory.USA_GCC, "USA");
        ensureBuiltInWorkdayCompany("Syneos Health", "https://syneoshealth.wd12.myworkdayjobs.com/en-US/Syneos_Health_External_Site", CompanyCategory.USA_GCC, "USA");
        ensureBuiltInWorkdayCompany("ReSource Pro", "https://resourcepro.wd12.myworkdayjobs.com/en-US/Career", CompanyCategory.USA_GCC, "USA");
        ensureBuiltInBoardCompany(Platform.GREENHOUSE, "MongoDB", "mongodb", CompanyCategory.USA_GCC, "USA");
        ensureBuiltInBoardCompany(Platform.GREENHOUSE, "Sumo Logic", "sumologic", CompanyCategory.USA_GCC, "USA");
        ensureBuiltInBoardCompany(Platform.GREENHOUSE, "Airbnb", "airbnb", CompanyCategory.USA_GCC, "USA");
        ensureBuiltInBoardCompany(Platform.GREENHOUSE, "Zscaler", "zscaler", CompanyCategory.USA_GCC, "USA");
        ensureBuiltInBoardCompany(Platform.GREENHOUSE, "Okta", "okta", CompanyCategory.USA_GCC, "USA");
        ensureBuiltInBoardCompany(Platform.GREENHOUSE, "Twilio", "twilio", CompanyCategory.USA_GCC, "USA");
        ensureBuiltInBoardCompany(Platform.GREENHOUSE, "Cloudflare", "cloudflare", CompanyCategory.USA_GCC, "USA");
        ensureBuiltInBoardCompany(Platform.GREENHOUSE, "Insurity India", "insurityindia", CompanyCategory.USA_GCC, "USA");
        ensureBuiltInBoardCompany(Platform.GREENHOUSE, "Zinnia", "zinnia", CompanyCategory.USA_GCC, "USA");
        ensureBuiltInBoardCompany(Platform.GREENHOUSE, "Payoneer", "payoneer", CompanyCategory.USA_GCC, "USA");
        ensureBuiltInBoardCompany(Platform.ASHBY, "Snowflake", "snowflake", CompanyCategory.USA_GCC, "USA");
        ensureBuiltInBoardCompany(Platform.ASHBY, "G2", "g2", CompanyCategory.USA_GCC, "USA");
        ensureBuiltInBoardCompany(Platform.ASHBY, "Commure", "commure", CompanyCategory.USA_GCC, "USA");
        ensureBuiltInBoardCompany(Platform.ASHBY, "Level AI", "level-ai", CompanyCategory.USA_GCC, "USA");
        // Newly verified USA GCCs in India
        ensureBuiltInBoardCompany(Platform.GREENHOUSE, "Stripe", "stripe", CompanyCategory.USA_GCC, "USA");
        ensureBuiltInBoardCompany(Platform.GREENHOUSE, "Databricks", "databricks", CompanyCategory.USA_GCC, "USA");
        ensureBuiltInBoardCompany(Platform.GREENHOUSE, "Rubrik", "rubrik", CompanyCategory.USA_GCC, "USA");
        ensureBuiltInBoardCompany(Platform.GREENHOUSE, "Datadog", "datadog", CompanyCategory.USA_GCC, "USA");
        ensureBuiltInBoardCompany(Platform.GREENHOUSE, "Elastic", "elastic", CompanyCategory.USA_GCC, "USA");
        ensureBuiltInBoardCompany(Platform.GREENHOUSE, "Druva", "druva", CompanyCategory.USA_GCC, "USA");
        ensureBuiltInBoardCompany(Platform.GREENHOUSE, "Coinbase", "coinbase", CompanyCategory.USA_GCC, "USA");
        ensureBuiltInBoardCompany(Platform.GREENHOUSE, "DoorDash", "doordashusa", CompanyCategory.USA_GCC, "USA");
        ensureBuiltInBoardCompany(Platform.GREENHOUSE, "Dropbox", "dropbox", CompanyCategory.USA_GCC, "USA");
        ensureBuiltInBoardCompany(Platform.GREENHOUSE, "Toast", "toast", CompanyCategory.USA_GCC, "USA");
        ensureBuiltInBoardCompany(Platform.GREENHOUSE, "Figma", "figma", CompanyCategory.USA_GCC, "USA");
        ensureBuiltInBoardCompany(Platform.GREENHOUSE, "GitLab", "gitlab", CompanyCategory.USA_GCC, "USA");
        ensureBuiltInBoardCompany(Platform.ASHBY, "Notion", "notion", CompanyCategory.USA_GCC, "USA");
        ensureBuiltInBoardCompany(Platform.ASHBY, "ClickHouse", "clickhouse", CompanyCategory.USA_GCC, "USA");
        ensureBuiltInBoardCompany(Platform.ASHBY, "OpenAI", "openai", CompanyCategory.USA_GCC, "USA");
        ensureBuiltInBoardCompany(Platform.ASHBY, "Supabase", "supabase", CompanyCategory.USA_GCC, "USA");
        ensureBuiltInBoardCompany(Platform.SMARTRECRUITERS, "Freshworks", "Freshworks", CompanyCategory.USA_GCC, "USA");

        // Global / Non-India, Non-USA MNCs (must NOT be classified as India MNC or USA GCC)
        ensureBuiltInCompany(Platform.CAPGEMINI, "Capgemini India", CompanyCategory.GLOBAL_OTHER, "France");
        ensureBuiltInCompany(Platform.NTT_DATA, "NTT DATA", CompanyCategory.GLOBAL_OTHER, "Japan");
        List<Company> nttDataCompanies = companies.findByPlatformOrderByIdAsc(Platform.NTT_DATA);
        if (!nttDataCompanies.isEmpty()) {
            Company nttData = nttDataCompanies.get(0);
            if (!NttDataConnector.CAREERS_URL.equals(nttData.careersUrl)) {
                nttData.careersUrl = NttDataConnector.CAREERS_URL;
                companies.save(nttData);
            }
        }
        ensureBuiltInOracleCompany("Nokia",
                "https://fa-evmr-saasfaprod1.fa.ocs.oraclecloud.com/hcmUI/CandidateExperience/en/sites/CX_1/jobs",
                CompanyCategory.GLOBAL_OTHER, "Finland");
        ensureBuiltInWorkdayCompany("AVEVA", "https://aveva.wd3.myworkdayjobs.com/en-US/AVEVA_careers", CompanyCategory.GLOBAL_OTHER, "UK");
        ensureBuiltInWorkdayCompany("Genpact", "https://genpact.wd108.myworkdayjobs.com/en-US/External_Careers", CompanyCategory.GLOBAL_OTHER, "Bermuda/USA");
        ensureBuiltInWorkdayCompany("PUMA", "https://puma.wd502.myworkdayjobs.com/en-US/Jobs_at_Puma", CompanyCategory.GLOBAL_OTHER, "Germany");
        ensureBuiltInWorkdayCompany("Fidelity International", "https://fil.wd3.myworkdayjobs.com/en-US/001", CompanyCategory.GLOBAL_OTHER, "UK");
        ensureBuiltInWorkdayCompany("Barclays", "https://barclays.wd3.myworkdayjobs.com/en-US/External_Career_Site_Barclays", CompanyCategory.GLOBAL_OTHER, "UK");
        ensureBuiltInWorkdayCompany("PwC", "https://pwc.wd3.myworkdayjobs.com/en-US/Global_Experienced_Careers", CompanyCategory.GLOBAL_OTHER, "UK");
        ensureBuiltInWorkdayCompany("Deutsche Bank", "https://db.wd3.myworkdayjobs.com/en-US/DBWebsite", CompanyCategory.GLOBAL_OTHER, "Germany");
        ensureBuiltInBoardCompany(Platform.GREENHOUSE, "Capco", "capco", CompanyCategory.GLOBAL_OTHER, "UK");
        ensureBuiltInBoardCompany(Platform.GREENHOUSE, "Tide", "tide", CompanyCategory.GLOBAL_OTHER, "UK");
        ensureBuiltInBoardCompany(Platform.GREENHOUSE, "ICG Medical", "icgmedical", CompanyCategory.GLOBAL_OTHER, "UK");
        ensureBuiltInBoardCompany(Platform.LEVER, "Welo Global", "weloglobal", CompanyCategory.GLOBAL_OTHER, "UK");
        ensureBuiltInBoardCompany(Platform.SMARTRECRUITERS, "Eurofins", "Eurofins", CompanyCategory.GLOBAL_OTHER, "Luxembourg");
        ensureBuiltInBoardCompany(Platform.SMARTRECRUITERS, "Renesas Electronics", "RenesasElectronics", CompanyCategory.GLOBAL_OTHER, "Japan");
        ensureBuiltInBoardCompany(Platform.SMARTRECRUITERS, "NielsenIQ", "NielsenIQ", CompanyCategory.USA_GCC, "USA");
        ensureBuiltInBoardCompany(Platform.ASHBY, "Passage", "passage", CompanyCategory.GLOBAL_OTHER, "Canada");
        ensureBuiltInBoardCompany(Platform.WORKABLE, "Rentokil Initial", "rentokil-initial", CompanyCategory.GLOBAL_OTHER, "UK");

        // Disabled / Removed permanently broken endpoints
        removeBuiltInCompany(Platform.MAKEMYTRIP, "MakeMyTrip");
        removeBuiltInCompany(Platform.ORACLE_RECRUITING, "Airtel Africa");
        disableBuiltInCompany(Platform.ADIDAS, "adidas", "Disabled after repeated provider errors");
        disableBuiltInCompany(Platform.WORKDAY, "AT&T", "Disabled by configuration");
        // Re-enable Workday companies so 429 rate-limits are handled via RETRY_PENDING cooldowns
        ensureBuiltInWorkdayCompany("CVS Health", "https://cvshealth.wd1.myworkdayjobs.com/en-US/CVS_Health_Careers", CompanyCategory.USA_GCC, "USA");
        ensureBuiltInWorkdayCompany("Nike", "https://nike.wd1.myworkdayjobs.com/en-US/nke", CompanyCategory.USA_GCC, "USA");
        ensureBuiltInWorkdayCompany("Mastercard", "https://mastercard.wd1.myworkdayjobs.com/en-US/CorporateCareers", CompanyCategory.USA_GCC, "USA");
        ensureBuiltInWorkdayCompany("American Express Global Business Travel", "https://travelhrportal.wd1.myworkdayjobs.com/en-US/Jobs", CompanyCategory.USA_GCC, "USA");
        ensureBuiltInWorkdayCompany("T-Mobile", "https://tmobile.wd1.myworkdayjobs.com/en-US/External", CompanyCategory.USA_GCC, "USA");
        ensureBuiltInWorkdayCompany("Wells Fargo", "https://wf.wd1.myworkdayjobs.com/en-US/WellsFargoJobs", CompanyCategory.USA_GCC, "USA");
        ensureBuiltInWorkdayCompany("BD India", "https://bdx.wd1.myworkdayjobs.com/en-IN/EXTERNAL_CAREER_SITE_INDIA", CompanyCategory.USA_GCC, "USA");
        ensureBuiltInWorkdayCompany("Assurant", "https://assurant.wd1.myworkdayjobs.com/en-US/Assurant_Careers", CompanyCategory.USA_GCC, "USA");
        ensureBuiltInWorkdayCompany("RTX", "https://globalhr.wd5.myworkdayjobs.com/en-US/REC_RTX_Ext_Gateway", CompanyCategory.USA_GCC, "USA");
        ensureBuiltInWorkdayCompany("Pfizer", "https://pfizer.wd1.myworkdayjobs.com/en-US/PfizerCareers", CompanyCategory.USA_GCC, "USA");
        ensureBuiltInWorkdayCompany("Medtronic", "https://medtronic.wd1.myworkdayjobs.com/en-US/MedtronicCareers", CompanyCategory.USA_GCC, "USA");
        ensureBuiltInWorkdayCompany("Johnson & Johnson", "https://jj.wd5.myworkdayjobs.com/en-US/JJ", CompanyCategory.USA_GCC, "USA");
        ensureBuiltInWorkdayCompany("Ensemble Health Partners", "https://ensemblehp.wd5.myworkdayjobs.com/en-US/EnsembleIndia", CompanyCategory.USA_GCC, "USA");
        ensureBuiltInWorkdayCompany("Ciena", "https://ciena.wd5.myworkdayjobs.com/en-US/Careers", CompanyCategory.USA_GCC, "USA");
        ensureBuiltInWorkdayCompany("BlackRock", "https://blackrock.wd1.myworkdayjobs.com/en-US/BlackRock_Professional", CompanyCategory.USA_GCC, "USA");
        ensureBuiltInWorkdayCompany("Adobe", "https://adobe.wd5.myworkdayjobs.com/en-US/external_experienced", CompanyCategory.USA_GCC, "USA");
        ensureBuiltInWorkdayCompany("Fractal", "https://fractal.wd1.myworkdayjobs.com/en-US/Careers", CompanyCategory.INDIA_MNC, "India");
        ensureBuiltInWorkdayCompany("S&P Global", "https://spgi.wd5.myworkdayjobs.com/en-US/SPGI_Careers", CompanyCategory.USA_GCC, "USA");
        ensureBuiltInWorkdayCompany("Fiserv", "https://fiserv.wd5.myworkdayjobs.com/en-US/EXT", CompanyCategory.USA_GCC, "USA");
        ensureBuiltInWorkdayCompany("Cadence", "https://cadence.wd1.myworkdayjobs.com/en-US/External_Careers", CompanyCategory.USA_GCC, "USA");
        ensureBuiltInWorkdayCompany("Gartner", "https://gartner.wd5.myworkdayjobs.com/en-US/EXT", CompanyCategory.USA_GCC, "USA");
        ensureBuiltInWorkdayCompany("Concentrix", "https://cnx.wd1.myworkdayjobs.com/en-US/external_global", CompanyCategory.USA_GCC, "USA");
        ensureBuiltInWorkdayCompany("IQVIA", "https://iqvia.wd1.myworkdayjobs.com/en-US/IQVIA", CompanyCategory.USA_GCC, "USA");
        ensureBuiltInWorkdayCompany("JLL", "https://jll.wd1.myworkdayjobs.com/en-US/jllcareers", CompanyCategory.USA_GCC, "USA");
        ensureBuiltInWorkdayCompany("Schneider Electric", "https://cw.wd1.myworkdayjobs.com/en-US/external", CompanyCategory.GLOBAL_OTHER, "France");
        ensureBuiltInWorkdayCompany("HPE", "https://hpe.wd5.myworkdayjobs.com/en-US/Jobsathpe", CompanyCategory.USA_GCC, "USA");
        ensureBuiltInWorkdayCompany("Accenture", "https://accenture.wd103.myworkdayjobs.com/en-US/AccentureCareers", CompanyCategory.GLOBAL_OTHER, "Ireland");
        ensureBuiltInWorkdayCompany("Teleperformance", "https://onetp.wd1.myworkdayjobs.com/en-US/Teleperformance", CompanyCategory.GLOBAL_OTHER, "France");
        ensureBuiltInWorkdayCompany("NVIDIA", "https://nvidia.wd5.myworkdayjobs.com/en-US/NVIDIAExternalCareerSite", CompanyCategory.USA_GCC, "USA");
        ensureBuiltInWorkdayCompany("Motorola Solutions", "https://motorolasolutions.wd5.myworkdayjobs.com/en-US/Careers", CompanyCategory.USA_GCC, "USA");
    }

    private void removeBuiltInCompany(Platform platform, String name) {
        List<Company> matches = companies.findByPlatformAndNameIgnoreCaseOrderByIdAsc(platform, name);
        if (matches.isEmpty()) return;
        companies.deleteAll(matches);
        log.warn("[BUILT-IN] Removed company={} platform={} count={}", name, platform, matches.size());
    }

    private void disableBuiltInCompany(Platform platform, String name, String reason) {
        for (Company company : companies.findByPlatformAndNameIgnoreCaseOrderByIdAsc(platform, name)) {
            if (!company.enabled && Objects.equals(reason, company.disabledReason)) continue;
            company.enabled = false;
            company.disabledReason = reason;
            companies.save(company);
            log.warn("[BUILT-IN] Disabled company={} platform={} reason={}",
                    company.name, platform, reason);
        }
    }

    private void ensureBuiltInCompany(Platform platform, String name, CompanyCategory category, String hqCountry) {
        List<Company> matches = companies.findByPlatformOrderByIdAsc(platform);
        if (matches.isEmpty()) {
            Company company = new Company();
            company.name = name;
            company.platform = platform;
            company.category = category;
            company.hqCountry = hqCountry;
            company.enabled = true;
            companies.save(company);
            log.info("[BUILT-IN] Added company={} platform={} category={}", name, platform, category);
            return;
        }

        Company primary = matches.get(0);
        boolean changed = false;
        if (!name.equals(primary.name)) { primary.name = name; changed = true; }
        if (primary.category != category) { primary.category = category; changed = true; }
        if (!Objects.equals(hqCountry, primary.hqCountry)) { primary.hqCountry = hqCountry; changed = true; }
        if (!primary.enabled) { primary.enabled = true; primary.disabledReason = null; changed = true; }
        if (changed) {
            companies.save(primary);
            log.info("[BUILT-IN] Ensured company={} platform={} category={} is enabled", name, platform, category);
        }

        for (int i = 1; i < matches.size(); i++) {
            Company duplicate = matches.get(i);
            if (duplicate.enabled) {
                duplicate.enabled = false;
                companies.save(duplicate);
                log.warn("[BUILT-IN] Disabled duplicate company={} platform={}", duplicate.name, platform);
            }
        }
    }

    private void ensureBuiltInWorkdayCompany(String name, String careersUrl, CompanyCategory category, String hqCountry) {
        List<Company> matches = companies.findByPlatformAndNameIgnoreCaseOrderByIdAsc(Platform.WORKDAY, name);
        Company company;
        boolean changed;
        if (matches.isEmpty()) {
            company = new Company();
            company.name = name;
            company.platform = Platform.WORKDAY;
            changed = true;
        } else {
            company = matches.get(0);
            changed = false;
        }
        if (!careersUrl.equals(company.careersUrl)) { company.careersUrl = careersUrl; changed = true; }
        if (company.category != category) { company.category = category; changed = true; }
        if (!Objects.equals(hqCountry, company.hqCountry)) { company.hqCountry = hqCountry; changed = true; }
        if (!company.enabled) { company.enabled = true; company.disabledReason = null; changed = true; }
        if (changed) {
            companies.save(company);
            log.info("[BUILT-IN] Ensured Workday company={} category={} is enabled", name, category);
        }
        for (int i = 1; i < matches.size(); i++) {
            Company duplicate = matches.get(i);
            if (duplicate.enabled) {
                duplicate.enabled = false;
                companies.save(duplicate);
                log.warn("[BUILT-IN] Disabled duplicate Workday company={}", duplicate.name);
            }
        }
    }

    private void ensureBuiltInOracleCompany(String name, String careersUrl, CompanyCategory category, String hqCountry) {
        List<Company> matches = companies.findByPlatformAndNameIgnoreCaseOrderByIdAsc(
                Platform.ORACLE_RECRUITING, name);
        Company company;
        boolean changed;
        if (matches.isEmpty()) {
            company = new Company();
            company.name = name;
            company.platform = Platform.ORACLE_RECRUITING;
            changed = true;
        } else {
            company = matches.get(0);
            changed = false;
        }
        if (!careersUrl.equals(company.careersUrl)) { company.careersUrl = careersUrl; changed = true; }
        if (company.category != category) { company.category = category; changed = true; }
        if (!Objects.equals(hqCountry, company.hqCountry)) { company.hqCountry = hqCountry; changed = true; }
        if (!company.enabled) { company.enabled = true; company.disabledReason = null; changed = true; }
        if (changed) {
            companies.save(company);
            log.info("[BUILT-IN] Ensured Oracle Recruiting company={} category={} is enabled", name, category);
        }
        for (int i = 1; i < matches.size(); i++) {
            Company duplicate = matches.get(i);
            if (duplicate.enabled) {
                duplicate.enabled = false;
                companies.save(duplicate);
                log.warn("[BUILT-IN] Disabled duplicate Oracle Recruiting company={}", duplicate.name);
            }
        }
    }

    private void ensureBuiltInBoardCompany(Platform platform, String name, String boardToken,
                                           CompanyCategory category, String hqCountry) {
        List<Company> matches = companies.findByPlatformAndNameIgnoreCaseOrderByIdAsc(platform, name);
        Company company;
        boolean changed;
        if (matches.isEmpty()) {
            company = new Company();
            company.name = name;
            company.platform = platform;
            changed = true;
        } else {
            company = matches.get(0);
            changed = false;
        }
        if (!boardToken.equals(company.boardToken)) { company.boardToken = boardToken; changed = true; }
        if (company.category != category) { company.category = category; changed = true; }
        if (!Objects.equals(hqCountry, company.hqCountry)) { company.hqCountry = hqCountry; changed = true; }
        if (!company.enabled) { company.enabled = true; company.disabledReason = null; changed = true; }
        if (changed) {
            companies.save(company);
            log.info("[BUILT-IN] Ensured company={} platform={} category={} is enabled", name, platform, category);
        }
        for (int i = 1; i < matches.size(); i++) {
            Company duplicate = matches.get(i);
            if (duplicate.enabled) {
                duplicate.enabled = false;
                companies.save(duplicate);
                log.warn("[BUILT-IN] Disabled duplicate company={} platform={}", duplicate.name, platform);
            }
        }
    }

    /** Evaluates and prepares a Job for batch save; returns null if irrelevant or duplicate. */
    private Job prepareJob(Company c, DiscoveredJob d, Profile profile, Set<String> existingIds) {
        Job j = new Job();
        j.company = c; j.externalId = d.externalId(); j.title = d.title(); j.location = d.location();
        j.url = d.url(); j.postedAt = d.postedAt(); j.discoveredAt = Instant.now();
        j.description = boundDescription(d.description());
        JdParser.populate(j);
        MatchService.MatchResult m = match.evaluate(j, profile);
        if (m.score() == 0) return null;                   // role not relevant: not stored
        if (existingIds.contains(j.externalId)) return null;
        j.matchScore = m.score();
        j.matched = m.matched();
        j.profileRequirementsMet = m.profileRequirementsMet();
        return j;
    }

    private static String boundDescription(String description) {
        if (description == null || description.length() <= MAX_DESCRIPTION_CHARS) return description;
        return description.substring(0, MAX_DESCRIPTION_CHARS);
    }

    private static void appendBoundedLog(StringBuilder sb, String line) {
        if (sb.length() >= 20000) return;
        sb.append(line).append('\n');
    }

    private void pause() {
        try { Thread.sleep(props.scheduler().delayMs()); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    private void persistProgress(ScheduleRun run, StringBuilder logOutput) {
        run.log = logOutput.length() > 20000 ? logOutput.substring(0, 20000) : logOutput.toString();
        runs.save(run);
    }
}
