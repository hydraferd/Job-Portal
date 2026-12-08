package com.jobportal.web;

import com.jobportal.connector.ConnectorFactory;
import com.jobportal.domain.Platform;
import com.jobportal.repo.*;
import com.jobportal.service.JobFreshness;
import java.util.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
public class StatsController {
    public record CompanyStat(String company, long openings, long matched) {}
    public record PlatformInfo(Platform platform, boolean discovery, boolean autoApply, String note) {}

    private final JobRepo jobs; private final CompanyRepo companies; private final RunRepo runs; private final ConnectorFactory factory;
    private final ProfileRepo profiles;
    public StatsController(JobRepo jobs, CompanyRepo companies, RunRepo runs, ConnectorFactory factory,
                           ProfileRepo profiles) {
        this.jobs = jobs; this.companies = companies; this.runs = runs; this.factory = factory; this.profiles = profiles;
    }

    @GetMapping("/stats")
    public Map<String, Object> stats() {
        var profile = profiles.findById(1L).orElseThrow();
        Map<Long, Object[]> recentStats = jobs.recentStatsByCompany(JobFreshness.cutoff(profile)).stream()
                .collect(java.util.stream.Collectors.toMap(r -> ((Number) r[0]).longValue(), r -> r));
        List<CompanyStat> byCompany = companies.findAll().stream()
                .map(company -> {
                    Object[] row = recentStats.get(company.id);
                    return new CompanyStat(company.name, row == null ? 0L : ((Number) row[2]).longValue(),
                            row == null ? 0L : ((Number) row[3]).longValue());
                })
                .sorted(Comparator.comparingLong(CompanyStat::openings)
                        .thenComparing(CompanyStat::company, String.CASE_INSENSITIVE_ORDER))
                .toList();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("companies", companies.count());
        m.put("discovered", jobs.count());
        m.put("matched", jobs.countByMatchedTrue());
        m.put("lastRun", runs.findTop50ByOrderByStartedAtDesc().stream().findFirst().orElse(null));
        m.put("byCompany", byCompany);
        return m;
    }

    /** Capability matrix: what is supported today. Auto-apply is not implemented in this release. */
    @GetMapping("/platforms")
    public List<PlatformInfo> platforms() {
        return Arrays.stream(Platform.values()).map(p -> new PlatformInfo(p, factory.find(p).isPresent(), false, switch (p) {
            case GREENHOUSE -> "Public Greenhouse job board. Enter the board token from boards.greenhouse.io/{token}. MongoDB, Sumo Logic, Capco, Tide, Airbnb, Zscaler, Okta, Twilio, Cloudflare, Insurity India, Zinnia, ICG Medical, and Payoneer are configured automatically.";
            case LEVER -> "Public Lever postings. Enter the slug from jobs.lever.co/{slug}. Paytm, Paytm Payments Services, and Welo Global are configured automatically.";
            case ASHBY -> "Public Ashby postings. Enter the board name from jobs.ashbyhq.com/{board}. Snowflake, G2, Commure, Passage, and Level AI are configured automatically.";
            case SMARTRECRUITERS -> "Public SmartRecruiters postings. Enter the company identifier from careers.smartrecruiters.com/{company}. Eurofins, Renesas Electronics, ixigo, and NielsenIQ are configured automatically.";
            case WORKABLE -> "Public Workable jobs API. Enter the account slug from apply.workable.com/{slug}. Apna and Rentokil Initial are configured automatically.";
            case RECRUITEE -> "Public Recruitee offers feed. Enter the careers-site subdomain, without .recruitee.com. Infopro Learning is configured automatically.";
            case PERSONIO -> "Public Personio XML careers feed. Enter the subdomain from {subdomain}.jobs.personio.de.";
            case INFOSYS -> "Built-in Infosys India IT and BPM feeds. The company is created and enabled automatically; no token or URL required.";
            case CAPGEMINI -> "Built-in Capgemini India job-search feed with official posting dates. The company is created and enabled automatically; no token or URL required.";
            case MPHASIS -> "Built-in Mphasis India RippleHire feed with official posting dates. The company is created and enabled automatically; no token or URL required.";
            case LTIMINDTREE -> "Built-in LTIMindtree India RippleHire feed with official posting dates. The company is created and enabled automatically; no token or URL required.";
            case ADIDAS -> "The adidas feed is disabled after repeated provider errors and will remain disabled during automatic discovery.";
            case VODAFONE_IDEA -> "Built-in Vodafone Idea India career feed with official posting dates and descriptions. No token or URL required.";
            case NTT_DATA -> "Built-in NTT DATA global SuccessFactors careers feed. Uses the official newest-first listing and job descriptions; no token or URL required.";
            case ORACLE_RECRUITING -> "Public Oracle Candidate Experience search and detail endpoints. JPMorgan Chase, Zensar, Hexaware, Nokia, EXL, and Kotak Mahindra Bank are configured automatically; other public sites can be configured by Careers URL.";
            case MAKEMYTRIP -> "The MakeMyTrip feed is disabled/removed from automatic discovery because its endpoint times out for JobPortalBot requests.";
            case CISCO -> "Built-in Cisco global careers feed with official posting dates and full JSON-LD job descriptions. Reads a bounded 200-listing window; no token or URL required.";
            case CUSTOM -> "Best-effort static HTML link discovery; no JavaScript rendering";
            case WORKDAY -> "Public Workday search and detail endpoints. Built-in boards include Nike, AVEVA, Genpact, Mastercard, American Express Global Business Travel, T-Mobile, CVS Health, Wells Fargo, PUMA, BD India, Syneos Health, ReSource Pro, Assurant, RTX, Pfizer, Medtronic, Johnson & Johnson, Ensemble Health Partners, Expedia Group, Ciena, BlackRock, Adobe, Fidelity International, Fractal, S&P Global, Barclays, Fiserv, Cadence, Gartner, Concentrix, IQVIA, JLL, Schneider Electric, HPE, PwC, Accenture, Teleperformance, NVIDIA, Motorola Solutions, and Deutsche Bank; other boards can be configured by Careers URL.";
            default -> "No public job API; discovery not supported in this release";
        })).toList();
    }
}
