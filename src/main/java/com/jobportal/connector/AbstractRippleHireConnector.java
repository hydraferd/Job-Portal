package com.jobportal.connector;

import com.jobportal.domain.*;
import com.jobportal.service.JobFreshness;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.parser.Parser;
import org.slf4j.*;

abstract class AbstractRippleHireConnector implements JobConnector {
    private static final Logger log = LoggerFactory.getLogger(AbstractRippleHireConnector.class);
    private static final int PAGE_SIZE = 100;
    private static final int MAX_PAGES = 20;

    private final Http http;
    private final String host;
    private final String token;
    private final String geo;

    AbstractRippleHireConnector(Http http, String host, String token, String geo) {
        this.http = http;
        this.host = host;
        this.token = token;
        this.geo = geo;
    }

    @Override
    public List<DiscoveredJob> fetch(Company company) {
        return fetch(company, Set.of(), Set.of());
    }

    @Override
    public List<DiscoveredJob> fetch(Company company, Set<String> existingExternalIds,
                                     Set<String> missingDescriptionExternalIds) {
        return fetch(company, existingExternalIds, missingDescriptionExternalIds, Set.of());
    }

    @Override
    public List<DiscoveredJob> fetch(Company company, Set<String> existingExternalIds,
                                     Set<String> missingDescriptionExternalIds,
                                     Set<String> staleExternalIds) {
        return fetch(company, existingExternalIds, missingDescriptionExternalIds, staleExternalIds, null);
    }

    @Override
    public List<DiscoveredJob> fetch(Company company, Set<String> existingExternalIds,
                                     Set<String> missingDescriptionExternalIds,
                                     Set<String> staleExternalIds, Profile profile) {
        List<DiscoveredJob> jobs = new ArrayList<>();
        Instant cutoff = JobFreshness.cutoff(profile);
        int total = -1;

        // RippleHire returns postings newest first; stop at the freshness boundary.
        for (int page = 0; page < MAX_PAGES; page++) {
            Document result = search(page);
            List<Element> postings = result.select("jobVoList > jobVoList");
            if (page == 0) {
                total = integer(result, "totalJobCount");
                if (total < 0 || (total + PAGE_SIZE - 1) / PAGE_SIZE > MAX_PAGES) {
                    throw new IllegalStateException("RippleHire returned an invalid or unsupported result count: " + total);
                }
            }
            if (postings.isEmpty() && page * PAGE_SIZE < total) {
                throw new IllegalStateException("RippleHire returned an empty page before all results were read");
            }

            boolean reachedStalePosting = false;
            for (Element posting : postings) {
                String externalId = value(posting, "jobSeq");
                String title = value(posting, "jobTitle");
                if (externalId.isBlank() || title.isBlank()) {
                    log.warn("[{} WARN] company={} | skipping posting={} | missing job id or title",
                            platform(), company.name, externalId);
                    continue;
                }
                String location = location(posting);
                String jobUrl = jobUrl(externalId);
                Instant listDate = Text.iso(value(posting, "jobPostingDate"));
                if (listDate != null && !JobFreshness.isRecent(listDate, null, cutoff)) {
                    if (existingExternalIds.contains(externalId)) {
                        jobs.add(new DiscoveredJob(externalId, title, location, jobUrl, "", listDate));
                    }
                    reachedStalePosting = true;
                    break;
                }
                if (staleExternalIds.contains(externalId)) {
                    reachedStalePosting = true;
                    break;
                }
                if (existingExternalIds.contains(externalId)
                        && !missingDescriptionExternalIds.contains(externalId)) {
                    jobs.add(new DiscoveredJob(externalId, title, location, jobUrl, "", listDate));
                    continue;
                }

                try {
                    Element detail = detail(externalId);
                    Instant postedAt = Text.iso(value(detail, "jobPostingDate"));
                    if (postedAt == null) {
                        log.info("[{}] company={} | skipping posting={} | reason=missing official posting date",
                                platform(), company.name, externalId);
                        continue;
                    }
                    if (!JobFreshness.isRecent(postedAt, null, cutoff)) {
                        log.info("[{}] company={} | skipping posting={} | postedAt={} | cutoff={} | reason=older than {} days",
                                platform(), company.name, externalId, postedAt, cutoff, JobFreshness.days(profile));
                        if (existingExternalIds.contains(externalId)) {
                            jobs.add(new DiscoveredJob(externalId, title, location, jobUrl, "", postedAt));
                        }
                        reachedStalePosting = true;
                        break;
                    }
                    String description = description(detail);
                    if (description.isBlank()) {
                        log.warn("[{} WARN] company={} | skipping posting={} | no job description",
                                platform(), company.name, externalId);
                        continue;
                    }
                    String detailTitle = value(detail, "jobTitle");
                    jobs.add(new DiscoveredJob(externalId, detailTitle.isBlank() ? title : detailTitle,
                            location(detail), jobUrl, description, postedAt));
                } catch (RuntimeException e) {
                    log.warn("[{} WARN] company={} | skipping posting={} | detail error={}",
                            platform(), company.name, externalId, e.getMessage());
                }
            }

            if (reachedStalePosting || (page + 1) * PAGE_SIZE >= total) break;
        }

        log.info("[{}] company={} | fetched={}", platform(), company.name, jobs.size());
        return jobs;
    }

    private Document search(int page) {
        String params = "{\"page\":" + page + ",\"search\":\"*:*\",\"token\":\"" + token
                + "\",\"source\":\"CAREERSITE\",\"pagesize\":" + PAGE_SIZE + ",\"geo\":\"" + geo + "\"}";
        String form = "careerSiteUrlParams="
                + URLEncoder.encode(params, StandardCharsets.UTF_8) + "&lang=en";
        String response = http.postFormText("https://" + host + "/candidate/candidatejobsearch", form);
        Document document = Jsoup.parse(response, "", Parser.xmlParser());
        if (document.selectFirst("totalJobCount") == null) {
            throw new IllegalStateException("RippleHire returned an invalid search response");
        }
        return document;
    }

    private Element detail(String externalId) {
        String url = "https://" + host + "/candidate/candidatejobdetail?token=" + encode(token)
                + "&jobSeq=" + encode(externalId) + "&source=CAREERSITE&lang=en";
        String response = http.getText(url);
        Element job = Jsoup.parse(response, "", Parser.xmlParser()).selectFirst("jobVO");
        if (job == null) throw new IllegalStateException("RippleHire job detail response has no job data");
        return job;
    }

    private String description(Element job) {
        String text = Text.html(value(job, "jobDesc"));
        String experience = value(job, "jobReqExp");
        if (!experience.isBlank() && !text.toLowerCase(Locale.ROOT).contains(experience.toLowerCase(Locale.ROOT))) {
            text = text.isBlank() ? "Required experience: " + experience
                    : text + "\nRequired experience: " + experience;
        }
        return text;
    }

    private String location(Element job) {
        String city = value(job, "locations");
        if (city.isBlank() || city.equalsIgnoreCase("select location")) city = value(job, "jobLocation");
        if (city.equalsIgnoreCase("IND") || city.equalsIgnoreCase("India")) return "India";
        if (city.isBlank()) return "India";
        return city.toLowerCase(Locale.ROOT).contains("india") ? city : city + ", India";
    }

    private String jobUrl(String externalId) {
        return "https://" + host + "/candidate/?token=" + encode(token)
                + "&source=CAREERSITE#detail/job/" + encode(externalId);
    }

    private int integer(Element root, String tag) {
        try { return Integer.parseInt(value(root, tag)); }
        catch (NumberFormatException e) { return -1; }
    }

    private String value(Element element, String tag) {
        Element child = element.selectFirst(tag);
        return child == null ? "" : child.text().trim();
    }

    private String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
