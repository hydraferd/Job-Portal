package com.jobportal.service;

import com.jobportal.config.AppProps;
import com.jobportal.connector.*;
import com.jobportal.domain.*;
import com.jobportal.repo.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.*;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DiscoveryService {
    private static final Logger log = LoggerFactory.getLogger(DiscoveryService.class);
    private static final int MAX_CONCURRENT_COMPANIES = 10;
    private final AtomicBoolean running = new AtomicBoolean();
    private final Set<String> inFlightCompanies = ConcurrentHashMap.newKeySet();
    private final CompanyRepo companies; private final JobRepo jobs; private final RunRepo runs;
    private final ProfileRepo profiles; private final ConnectorFactory factory;
    private final MatchService match; private final AppProps props;
    private final ThirdPartyJobService thirdPartyJobs;

    public DiscoveryService(CompanyRepo companies, JobRepo jobs, RunRepo runs, ProfileRepo profiles,
                            ConnectorFactory factory, MatchService match, AppProps props,
                            ThirdPartyJobService thirdPartyJobs) {
        this.companies = companies; this.jobs = jobs; this.runs = runs; this.profiles = profiles;
        this.factory = factory; this.match = match; this.props = props;
        this.thirdPartyJobs = thirdPartyJobs;
    }

    public boolean isRunning() { return running.get(); }

    record CompanyResult(int jobsFound, int newJobs, int matchedJobs, int duplicates,
                         boolean failed, String logMessage) {}
    private record CompanyTask(Company company, long startedAtMs) {}

    @EventListener(ApplicationReadyEvent.class)
    @Transactional
    public void initializeOnStartup() {
        int updated = runs.markStaleRunsInterrupted();
        if (updated > 0) {
            log.warn("[STARTUP] Marked {} stale RUNNING discovery run(s) as INTERRUPTED", updated);
        }
        ensureBuiltInCompanies();
        Profile profile = profiles.findById(1L).orElseThrow();
        List<Job> existingJobs = jobs.findAll();
        for (Job job : existingJobs) {
            MatchService.MatchResult result = match.evaluate(job, profile);
            job.matchScore = result.score();
            job.matched = result.matched();
            job.profileRequirementsMet = result.profileRequirementsMet();
        }
        jobs.saveAll(existingJobs);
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
            int workerCount = Math.max(1, Math.min(MAX_CONCURRENT_COMPANIES, enabled.size()));
            workers = Executors.newFixedThreadPool(workerCount,
                    Thread.ofPlatform().name("discovery-company-", 0).factory());
            CompletionService<CompanyResult> completion = new ExecutorCompletionService<>(workers);
            Map<Future<CompanyResult>, CompanyTask> pending = new IdentityHashMap<>();
            Iterator<Company> companiesToScan = enabled.iterator();
            int activeWorkers = 0;
            boolean submittedCompany = false;

            log.info("[DISCOVERY START] trigger={} | enabledCompanies={} | maxConcurrentCompanies={}",
                    trigger, enabled.size(), workerCount);
            while (companiesToScan.hasNext() || activeWorkers > 0) {
                while (companiesToScan.hasNext() && activeWorkers < workerCount) {
                    Company c = companiesToScan.next();
                    run.companiesScanned++;
                    String startMsg = String.format("[PULL START] company=%s | platform=%s",
                            c.name, c.platform);
                    log.info(startMsg);
                    sb.append(startMsg).append('\n');
                    persistProgress(run, sb);

                    Optional<JobConnector> connector = factory.find(c.platform);
                    if (connector.isEmpty()) {
                        run.failures++;
                        String msg = String.format(
                                "[PULL SKIP] company=%s | platform=%s | reason=discovery not supported",
                                c.name, c.platform);
                        log.warn(msg);
                        sb.append(msg).append('\n');
                        persistProgress(run, sb);
                        continue;
                    }

                    if (submittedCompany) pause();
                    submittedCompany = true;
                    JobConnector selectedConnector = connector.get();
                    Future<CompanyResult> future = completion.submit(
                            () -> processCompany(c, selectedConnector, profile, freshnessCutoff));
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
                        if (result.failed()) {
                            run.failures++;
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
                        sb.append(msg).append('\n');
                    }
                    persistProgress(run, sb);
                }
            }
            workersCompleted = true;
            run.status = run.failures == 0 ? "SUCCESS"
                    : run.failures < run.companiesScanned ? "PARTIAL" : "FAILED";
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
        long companyStartMs = System.currentTimeMillis();
        int pulled = 0;
        int saved = 0;
        int matched = 0;
        int duplicates = 0;
        int skipped = 0;
        List<String> acquiredKeys = claimCompanyKeys(c);
        if (acquiredKeys.isEmpty()) {
            String msg = String.format(
                    "[PULL SKIP] company=%s | platform=%s | reason=company already being processed by another thread",
                    c.name, c.platform);
            log.warn(msg);
            return new CompanyResult(0, 0, 0, 0, false, msg);
        }
        try {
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
            List<DiscoveredJob> found = connector.fetch(
                    c, existingIds, missingDescriptionIds, staleExternalIds, profile);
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
            c.lastSyncAt = Instant.now();
            companies.save(c);
            long durationMs = System.currentTimeMillis() - companyStartMs;
            String msg = String.format(
                    "[PULL OK]   company=%s | platform=%s | pulled=%d | saved=%d | matched=%d | duplicates=%d | skipped=%d | durationMs=%d",
                    c.name, c.platform, pulled, saved, matched, duplicates, skipped, durationMs);
            return new CompanyResult(pulled, saved, matched, duplicates, false, msg);
        } catch (Exception e) {
            long durationMs = System.currentTimeMillis() - companyStartMs;
            String msg = String.format(
                    "[PULL FAIL] company=%s | platform=%s | durationMs=%d | error=%s",
                    c.name, c.platform, durationMs, e.getMessage());
            return new CompanyResult(pulled, saved, matched, duplicates, true, msg);
        } finally {
            inFlightCompanies.removeAll(acquiredKeys);
        }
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
        ensureBuiltInCompany(Platform.INFOSYS, "Infosys India");
        ensureBuiltInCompany(Platform.CAPGEMINI, "Capgemini India");
        ensureBuiltInCompany(Platform.MPHASIS, "Mphasis India");
        ensureBuiltInCompany(Platform.LTIMINDTREE, "LTIMindtree India");
        removeBuiltInCompany(Platform.MAKEMYTRIP, "MakeMyTrip");
        ensureBuiltInCompany(Platform.CISCO, "Cisco");
        disableBuiltInCompany(Platform.ADIDAS, "adidas");
        ensureBuiltInCompany(Platform.VODAFONE_IDEA, "Vodafone Idea India");
        ensureBuiltInCompany(Platform.NTT_DATA, "NTT DATA");
        List<Company> nttDataCompanies = companies.findByPlatformOrderByIdAsc(Platform.NTT_DATA);
        Company nttData = nttDataCompanies.get(0);
        if (!NttDataConnector.CAREERS_URL.equals(nttData.careersUrl)) {
            nttData.careersUrl = NttDataConnector.CAREERS_URL;
            companies.save(nttData);
        }
        ensureBuiltInOracleCompany("JPMorgan Chase",
                "https://jpmc.fa.oraclecloud.com/hcmUI/CandidateExperience/en/sites/CX_1001/jobs?location=India");
        ensureBuiltInOracleCompany("Zensar Technologies",
                "https://fa-etvl-saasfaprod1.fa.ocs.oraclecloud.com/hcmUI/CandidateExperience/en/sites/CX_1/jobs");
        ensureBuiltInOracleCompany("Hexaware Technologies",
                "https://fa-etqo-saasfaprod1.fa.ocs.oraclecloud.com/hcmUI/CandidateExperience/en/sites/CX_1/jobs");
        ensureBuiltInOracleCompany("Nokia",
                "https://fa-evmr-saasfaprod1.fa.ocs.oraclecloud.com/hcmUI/CandidateExperience/en/sites/CX_1/jobs");
        removeBuiltInCompany(Platform.ORACLE_RECRUITING, "Airtel Africa");
        ensureBuiltInOracleCompany("EXL",
                "https://fa-ewjt-saasfaprod1.fa.ocs.oraclecloud.com/hcmUI/CandidateExperience/en/sites/CX_2/jobs");
        ensureBuiltInOracleCompany("Kotak Mahindra Bank",
                "https://hcbt.fa.em2.oraclecloud.com/hcmUI/CandidateExperience/en/sites/CX/jobs");
        ensureBuiltInWorkdayCompany("Nike", "https://nike.wd1.myworkdayjobs.com/en-US/nke");
        ensureBuiltInWorkdayCompany("AVEVA", "https://aveva.wd3.myworkdayjobs.com/en-US/AVEVA_careers");
        ensureBuiltInWorkdayCompany("Genpact", "https://genpact.wd108.myworkdayjobs.com/en-US/External_Careers");
        ensureBuiltInWorkdayCompany("Mastercard", "https://mastercard.wd1.myworkdayjobs.com/en-US/CorporateCareers");
        ensureBuiltInWorkdayCompany("American Express Global Business Travel",
                "https://travelhrportal.wd1.myworkdayjobs.com/en-US/Jobs");
        disableBuiltInCompany(Platform.WORKDAY, "AT&T");
        ensureBuiltInWorkdayCompany("T-Mobile", "https://tmobile.wd1.myworkdayjobs.com/en-US/External");
        ensureBuiltInWorkdayCompany("CVS Health", "https://cvshealth.wd1.myworkdayjobs.com/en-US/CVS_Health_Careers");
        ensureBuiltInWorkdayCompany("Wells Fargo", "https://wf.wd1.myworkdayjobs.com/en-US/WellsFargoJobs");
        ensureBuiltInWorkdayCompany("PUMA", "https://puma.wd502.myworkdayjobs.com/en-US/Jobs_at_Puma");
        ensureBuiltInWorkdayCompany("BD India", "https://bdx.wd1.myworkdayjobs.com/en-IN/EXTERNAL_CAREER_SITE_INDIA");
        ensureBuiltInWorkdayCompany("Syneos Health", "https://syneoshealth.wd12.myworkdayjobs.com/en-US/Syneos_Health_External_Site");
        ensureBuiltInWorkdayCompany("ReSource Pro", "https://resourcepro.wd12.myworkdayjobs.com/en-US/Career");
        ensureBuiltInWorkdayCompany("Assurant", "https://assurant.wd1.myworkdayjobs.com/en-US/Assurant_Careers");
        ensureBuiltInWorkdayCompany("RTX", "https://globalhr.wd5.myworkdayjobs.com/en-US/REC_RTX_Ext_Gateway");
        ensureBuiltInWorkdayCompany("Pfizer", "https://pfizer.wd1.myworkdayjobs.com/en-US/PfizerCareers");
        ensureBuiltInWorkdayCompany("Medtronic", "https://medtronic.wd1.myworkdayjobs.com/en-US/MedtronicCareers");
        ensureBuiltInWorkdayCompany("Johnson & Johnson", "https://jj.wd5.myworkdayjobs.com/en-US/JJ");
        ensureBuiltInWorkdayCompany("Ensemble Health Partners", "https://ensemblehp.wd5.myworkdayjobs.com/en-US/EnsembleIndia");
        ensureBuiltInWorkdayCompany("Expedia Group", "https://expedia.wd108.myworkdayjobs.com/en-US/Search");
        ensureBuiltInWorkdayCompany("Ciena", "https://ciena.wd5.myworkdayjobs.com/en-US/Careers");
        ensureBuiltInWorkdayCompany("BlackRock", "https://blackrock.wd1.myworkdayjobs.com/en-US/BlackRock_Professional");
        ensureBuiltInWorkdayCompany("Adobe", "https://adobe.wd5.myworkdayjobs.com/en-US/external_experienced");
        ensureBuiltInWorkdayCompany("Fidelity International", "https://fil.wd3.myworkdayjobs.com/en-US/001");
        ensureBuiltInWorkdayCompany("Fractal", "https://fractal.wd1.myworkdayjobs.com/en-US/Careers");
        ensureBuiltInWorkdayCompany("S&P Global", "https://spgi.wd5.myworkdayjobs.com/en-US/SPGI_Careers");
        ensureBuiltInWorkdayCompany("Barclays", "https://barclays.wd3.myworkdayjobs.com/en-US/External_Career_Site_Barclays");
        ensureBuiltInWorkdayCompany("Fiserv", "https://fiserv.wd5.myworkdayjobs.com/en-US/EXT");
        ensureBuiltInWorkdayCompany("Cadence", "https://cadence.wd1.myworkdayjobs.com/en-US/External_Careers");
        ensureBuiltInWorkdayCompany("Gartner", "https://gartner.wd5.myworkdayjobs.com/en-US/EXT");
        ensureBuiltInWorkdayCompany("Concentrix", "https://cnx.wd1.myworkdayjobs.com/en-US/external_global");
        ensureBuiltInWorkdayCompany("IQVIA", "https://iqvia.wd1.myworkdayjobs.com/en-US/IQVIA");
        ensureBuiltInWorkdayCompany("JLL", "https://jll.wd1.myworkdayjobs.com/en-US/jllcareers");
        ensureBuiltInWorkdayCompany("Schneider Electric", "https://cw.wd1.myworkdayjobs.com/en-US/external");
        ensureBuiltInWorkdayCompany("HPE", "https://hpe.wd5.myworkdayjobs.com/en-US/Jobsathpe");
        ensureBuiltInWorkdayCompany("PwC", "https://pwc.wd3.myworkdayjobs.com/en-US/Global_Experienced_Careers");
        ensureBuiltInWorkdayCompany("Accenture", "https://accenture.wd103.myworkdayjobs.com/en-US/AccentureCareers");
        ensureBuiltInWorkdayCompany("Teleperformance", "https://onetp.wd1.myworkdayjobs.com/en-US/Teleperformance");
        ensureBuiltInWorkdayCompany("NVIDIA", "https://nvidia.wd5.myworkdayjobs.com/en-US/NVIDIAExternalCareerSite");
        ensureBuiltInWorkdayCompany("Motorola Solutions", "https://motorolasolutions.wd5.myworkdayjobs.com/en-US/Careers");
        ensureBuiltInWorkdayCompany("Deutsche Bank", "https://db.wd3.myworkdayjobs.com/en-US/DBWebsite");
        ensureBuiltInBoardCompany(Platform.GREENHOUSE, "MongoDB", "mongodb");
        ensureBuiltInBoardCompany(Platform.GREENHOUSE, "Sumo Logic", "sumologic");
        ensureBuiltInBoardCompany(Platform.GREENHOUSE, "Capco", "capco");
        ensureBuiltInBoardCompany(Platform.GREENHOUSE, "Tide", "tide");
        ensureBuiltInBoardCompany(Platform.GREENHOUSE, "Airbnb", "airbnb");
        ensureBuiltInBoardCompany(Platform.GREENHOUSE, "Zscaler", "zscaler");
        ensureBuiltInBoardCompany(Platform.GREENHOUSE, "Okta", "okta");
        ensureBuiltInBoardCompany(Platform.GREENHOUSE, "Twilio", "twilio");
        ensureBuiltInBoardCompany(Platform.GREENHOUSE, "Cloudflare", "cloudflare");
        ensureBuiltInBoardCompany(Platform.GREENHOUSE, "Insurity India", "insurityindia");
        ensureBuiltInBoardCompany(Platform.GREENHOUSE, "Zinnia", "zinnia");
        ensureBuiltInBoardCompany(Platform.GREENHOUSE, "ICG Medical", "icgmedical");
        ensureBuiltInBoardCompany(Platform.GREENHOUSE, "Payoneer", "payoneer");
        ensureBuiltInBoardCompany(Platform.LEVER, "Paytm", "paytm");
        ensureBuiltInBoardCompany(Platform.LEVER, "Paytm Payments Services", "paytmpayments");
        ensureBuiltInBoardCompany(Platform.LEVER, "Welo Global", "weloglobal");
        ensureBuiltInBoardCompany(Platform.SMARTRECRUITERS, "Eurofins", "Eurofins");
        ensureBuiltInBoardCompany(Platform.SMARTRECRUITERS, "Renesas Electronics", "RenesasElectronics");
        ensureBuiltInBoardCompany(Platform.SMARTRECRUITERS, "ixigo", "ixigo");
        ensureBuiltInBoardCompany(Platform.SMARTRECRUITERS, "NielsenIQ", "NielsenIQ");
        ensureBuiltInBoardCompany(Platform.ASHBY, "Snowflake", "snowflake");
        ensureBuiltInBoardCompany(Platform.ASHBY, "G2", "g2");
        ensureBuiltInBoardCompany(Platform.ASHBY, "Commure", "commure");
        ensureBuiltInBoardCompany(Platform.ASHBY, "Passage", "passage");
        ensureBuiltInBoardCompany(Platform.ASHBY, "Level AI", "level-ai");
        ensureBuiltInBoardCompany(Platform.WORKABLE, "Apna", "apna");
        ensureBuiltInBoardCompany(Platform.WORKABLE, "Rentokil Initial", "rentokil-initial");
        ensureBuiltInBoardCompany(Platform.RECRUITEE, "Infopro Learning", "infoprolearning");
    }

    private void removeBuiltInCompany(Platform platform, String name) {
        List<Company> matches = companies.findByPlatformAndNameIgnoreCaseOrderByIdAsc(platform, name);
        if (matches.isEmpty()) return;
        companies.deleteAll(matches);
        log.warn("[BUILT-IN] Removed company={} platform={} count={}", name, platform, matches.size());
    }

    private void disableBuiltInCompany(Platform platform, String name) {
        for (Company company : companies.findByPlatformAndNameIgnoreCaseOrderByIdAsc(platform, name)) {
            if (!company.enabled) continue;
            company.enabled = false;
            companies.save(company);
            log.warn("[BUILT-IN] Disabled company={} platform={}",
                    company.name, platform);
        }
    }

    private void ensureBuiltInCompany(Platform platform, String name) {
        List<Company> matches = companies.findByPlatformOrderByIdAsc(platform);
        if (matches.isEmpty()) {
            Company company = new Company();
            company.name = name;
            company.platform = platform;
            company.enabled = true;
            companies.save(company);
            log.info("[BUILT-IN] Added company={} platform={}", name, platform);
            return;
        }

        Company primary = matches.get(0);
        boolean changed = false;
        if (!name.equals(primary.name)) {
            primary.name = name;
            changed = true;
        }
        if (!primary.enabled) {
            primary.enabled = true;
            changed = true;
        }
        if (changed) {
            companies.save(primary);
            log.info("[BUILT-IN] Ensured company={} platform={} is enabled", name, platform);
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

    private void ensureBuiltInWorkdayCompany(String name, String careersUrl) {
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
        if (!careersUrl.equals(company.careersUrl)) {
            company.careersUrl = careersUrl;
            changed = true;
        }
        if (!company.enabled) {
            company.enabled = true;
            changed = true;
        }
        if (changed) {
            companies.save(company);
            log.info("[BUILT-IN] Ensured Workday company={} is enabled", name);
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

    private void ensureBuiltInOracleCompany(String name, String careersUrl) {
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
        if (!careersUrl.equals(company.careersUrl)) {
            company.careersUrl = careersUrl;
            changed = true;
        }
        if (!company.enabled) {
            company.enabled = true;
            changed = true;
        }
        if (changed) {
            companies.save(company);
            log.info("[BUILT-IN] Ensured Oracle Recruiting company={} is enabled", name);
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

    private void ensureBuiltInBoardCompany(Platform platform, String name, String boardToken) {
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
        if (!boardToken.equals(company.boardToken)) {
            company.boardToken = boardToken;
            changed = true;
        }
        if (!company.enabled) {
            company.enabled = true;
            changed = true;
        }
        if (changed) {
            companies.save(company);
            log.info("[BUILT-IN] Ensured company={} platform={} is enabled", name, platform);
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
        j.description = d.description();
        MatchService.MatchResult m = match.evaluate(j, profile);
        if (m.score() == 0) return null;                   // role not relevant: not stored
        if (existingIds.contains(j.externalId)) return null;
        j.matchScore = m.score();
        j.matched = m.matched();
        j.profileRequirementsMet = m.profileRequirementsMet();
        return j;
    }

    private void pause() {
        try { Thread.sleep(props.scheduler().delayMs()); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    private void persistProgress(ScheduleRun run, StringBuilder logOutput) {
        run.log = logOutput.length() > 20000 ? logOutput.substring(0, 20000) : logOutput.toString();
        runs.save(run);
    }
}
