package com.jobportal.service;

import com.jobportal.domain.*;
import com.jobportal.repo.JobRepo;
import java.util.*;
import java.util.regex.*;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

/** Deterministic scoring (0-100): title 20, skills 50, location 15, experience 15. */
@Service
public class MatchService {
    public record MatchResult(int score, boolean matched, boolean profileRequirementsMet) {}
    private static final Pattern EXPERIENCE = Pattern.compile(
            "\\b(\\d{1,2})\\s*(?:\\+|plus)?\\s*(?:(?:[\\-\\u2013\\u2014]|to)\\s*\\d{1,2}\\s*)?(?:years?|yrs?)\\b");
    private static final Pattern DESCRIPTION_LOCATION = Pattern.compile(
            "(?im)(?:^|[\\r\\n•])\\s*(?:primary\\s+)?(?:job\\s+)?location\\s*[:\\-]\\s*([^\\r\\n|;]{2,100})");
    private static final Pattern OPTIONAL_EXPERIENCE = Pattern.compile(
            "\\b(?:preferred|preferably|nice to have|bonus|desired)\\b");
    private static final Pattern REQUIRED_EXPERIENCE = Pattern.compile(
            "\\b(?:required|minimum|at least|must have|must possess)\\b");
    private static final Pattern NON_CANDIDATE_YEARS = Pattern.compile(
            "\\b(?:ago|founded|established|history|heritage|in business|celebrating|anniversary|serving|since|warranty)\\b");
    private static final Pattern EXPERIENCE_CONTEXT = Pattern.compile(
            "\\b(?:experience|exp|expertise|background|hands[-\\s]?on)\\b");
    private static final int HARD_GATE_SCORE_CAP = 59;
    private static final Set<String> GENERIC_ROLE_TERMS = Set.of(
            "associate", "architect", "analyst", "consultant", "developer", "engineer",
            "intern", "junior", "lead", "manager", "principal", "professional",
            "senior", "software", "specialist", "staff", "i", "ii", "iii", "iv");

    public MatchResult evaluate(Job j, Profile p) {
        return evaluate(j.title, j.location, j.description, p);
    }

    /** Re-scores all persisted jobs in bounded batches to avoid loading the full table into memory. */
    public void rescoreAllJobs(JobRepo jobs, Profile profile, boolean populateJd) {
        final int batchSize = 200;
        Page<Job> page = jobs.findAll(PageRequest.of(0, batchSize));
        if (page == null) {
            List<Job> all = jobs.findAll();
            if (all.isEmpty()) return;
            for (Job job : all) {
                if (populateJd) JdParser.populate(job);
                MatchResult result = evaluate(job, profile);
                job.matchScore = result.score();
                job.matched = result.matched();
                job.profileRequirementsMet = result.profileRequirementsMet();
            }
            jobs.saveAll(all);
            return;
        }
        int pageIndex = 0;
        while (!page.isEmpty()) {
            List<Job> content = page.getContent();
            for (Job job : content) {
                if (populateJd) JdParser.populate(job);
                MatchResult result = evaluate(job, profile);
                job.matchScore = result.score();
                job.matched = result.matched();
                job.profileRequirementsMet = result.profileRequirementsMet();
            }
            jobs.saveAll(content);
            if (!page.hasNext()) break;
            page = jobs.findAll(PageRequest.of(++pageIndex, batchSize));
        }
    }

    public MatchResult evaluate(String rawTitle, String rawLocation, String rawDescription, Profile p) {
        String title = normalize(rawTitle), desc = normalize(rawDescription), text = title + " " + desc;
        if (!titleCompatible(rawTitle, p))
            return new MatchResult(0, false, false);

        if (!locationCompatible(rawLocation, rawDescription, p))
            return new MatchResult(0, false, false);

        int score = 20 + 15;
        List<String> skills = csv(p.skills).stream()
                .map(MatchService::normalize)
                .filter(s -> !s.isBlank())
                .distinct()
                .toList();
        long matchingSkills = skills.stream().filter(skill -> containsTerm(text, skill)).count();
        if (skills.isEmpty()) score += 25;
        else score += (int) Math.round(50.0 * matchingSkills / skills.size());

        OptionalInt requiredYears = requiredExperienceYears(rawDescription);
        boolean experienceCompatible = requiredYears.isEmpty() || requiredYears.getAsInt() <= p.experienceYears;
        if (requiredYears.isEmpty()) score += 8;
        else if (experienceCompatible) score += 15;
        boolean seniorityCompatible = seniorityCompatible(rawTitle, requiredYears.isPresent() ? requiredYears.getAsInt() : null, p);
        boolean skillsCompatible = skills.isEmpty() || matchingSkills > 0;
        boolean profileRequirementsMet = skillsCompatible && experienceCompatible && seniorityCompatible;
        if (!skillsCompatible || !experienceCompatible || !seniorityCompatible)
            score = Math.min(score, HARD_GATE_SCORE_CAP);
        boolean matched = profileRequirementsMet && score > 0 && score >= p.minMatchScore;
        return new MatchResult(score, matched, profileRequirementsMet);
    }

    private static boolean seniorityCompatible(String rawTitle, Integer minExp, Profile p) {
        if (p == null) return true;
        String seniority = JdParser.detectSeniority(rawTitle, minExp);
        String rolesLower = p.roles == null ? "" : p.roles.toLowerCase(Locale.ROOT);
        if ("INTERN".equals(seniority) && p.experienceYears >= 2
                && !rolesLower.contains("intern") && !rolesLower.contains("fresher") && !rolesLower.contains("trainee")) {
            return false;
        }
        if ("EXECUTIVE".equals(seniority) && p.experienceYears < 7
                && !rolesLower.contains("director") && !rolesLower.contains("vp") && !rolesLower.contains("head")) {
            return false;
        }
        return true;
    }

    public static boolean locationCompatible(String rawLocation, String rawDescription, Profile profile) {
        if (profile == null) return true;
        List<String> locs = csv(profile.locations);
        if (locs.isEmpty()) return true;
        String listedLocation = rawLocation == null ? "" : rawLocation;
        String describedLocation = locationFromDescription(rawDescription);
        String loc = normalizeLocation(listedLocation + " " + describedLocation);
        return !loc.isBlank() && locs.stream().map(MatchService::normalizeLocation)
                .anyMatch(preferred -> containsTerm(loc, preferred) || containsTerm(preferred, loc));
    }

    public static boolean titleCompatible(String jobTitle, Profile profile) {
        if (profile == null) return true;
        List<String> roles = csv(profile.roles).stream().map(MatchService::normalize).toList();
        String title = normalize(jobTitle);
        return roles.isEmpty() || roles.stream().anyMatch(role -> roleMatchesTitle(title, role));
    }

    private static boolean roleMatchesTitle(String title, String role) {
        if (containsTerm(title, role)) return true;
        List<String> roleTerms = Arrays.stream(role.split(" "))
                .filter(term -> !GENERIC_ROLE_TERMS.contains(term))
                .toList();
        return roleTerms.isEmpty()
                ? false
                : roleTerms.stream().allMatch(term -> containsTerm(title, term));
    }

    static List<String> csv(String s) {
        if (s == null) return List.of();
        return Arrays.stream(s.split(",")).map(x -> x.trim().toLowerCase(Locale.ROOT)).filter(x -> !x.isEmpty()).toList();
    }

    private OptionalInt requiredExperienceYears(String description) {
        String normalizedDescription = description == null ? "" : description.toLowerCase(Locale.ROOT);
        Matcher matcher = EXPERIENCE.matcher(normalizedDescription);
        int requiredYears = 0;
        while (matcher.find()) {
            int clauseStart = Math.max(
                    normalizedDescription.lastIndexOf('.', matcher.start() - 1),
                    Math.max(normalizedDescription.lastIndexOf(';', matcher.start() - 1),
                            Math.max(normalizedDescription.lastIndexOf('\n', matcher.start() - 1),
                                    normalizedDescription.lastIndexOf('\r', matcher.start() - 1)))) + 1;
            int clauseEnd = normalizedDescription.length();
            for (char boundary : new char[] {'.', ';', '\n', '\r'}) {
                int next = normalizedDescription.indexOf(boundary, matcher.end());
                if (next >= 0) clauseEnd = Math.min(clauseEnd, next);
            }
            String clause = normalizedDescription.substring(clauseStart, clauseEnd);
            String prefix = normalizedDescription.substring(Math.max(clauseStart, matcher.start() - 70), matcher.start());
            String suffix = normalizedDescription.substring(matcher.end(),
                    Math.min(normalizedDescription.length(), matcher.end() + 30));
            boolean optionalOnly = OPTIONAL_EXPERIENCE.matcher(clause).find()
                    && !REQUIRED_EXPERIENCE.matcher(clause).find();
            int years = Integer.parseInt(matcher.group(1));
            boolean companyHistory = NON_CANDIDATE_YEARS.matcher(clause).find()
                    && !EXPERIENCE_CONTEXT.matcher(clause).find();
            boolean implausibleWithoutContext = years > 20
                    && !EXPERIENCE_CONTEXT.matcher(clause).find()
                    && !REQUIRED_EXPERIENCE.matcher(clause).find();
            if (prefix.matches("(?s).*\\b(?:up to|maximum|max)\\s*$")
                    || optionalOnly
                    || companyHistory
                    || implausibleWithoutContext
                    || suffix.matches("(?s)^\\s*(?:of\\s+)?(?:age|years old)\\b.*")) continue;
            requiredYears = Math.max(requiredYears, years);
        }
        return requiredYears == 0 ? OptionalInt.empty() : OptionalInt.of(requiredYears);
    }

    static boolean containsTerm(String text, String term) {
        return !term.isBlank() && (" " + text + " ").contains(" " + term + " ");
    }

    static String normalize(String text) {
        if (text == null) return "";
        return text.toLowerCase(Locale.ROOT)
                .replaceAll("\\bnode\\s*\\.?\\s*js\\b", " nodejs ")
                .replaceAll("\\btypescript\\b|\\bts\\b", " typescript ")
                .replaceAll("\\bjavascript\\b|\\bjs\\b", " javascript ")
                .replaceAll("\\breact\\s*\\.?\\s*js\\b|\\breactjs\\b", " react ")
                .replaceAll("\\.net\\b|\\bdot\\s*net\\b", " dotnet ")
                .replaceAll("c\\s*\\+\\s*\\+", " cpp ")
                .replaceAll("c\\s*#", " csharp ")
                .replaceAll("\\bpostgres(?:ql)?\\b", " postgresql ")
                .replaceAll("\\bk8s\\b", " kubernetes ")
                .replaceAll("\\bgcp\\b|\\bgoogle\\s+cloud\\s+platform\\b", " google cloud ")
                .replaceAll("\\bamazon\\s+web\\s+services\\b", " aws ")
                .replaceAll("\\bspringboot\\b", " spring boot ")
                .replaceAll("\\bmicro\\s*-?\\s*services?\\b", " microservice ")
                .replaceAll("\\bci\\s*/\\s*cd\\b|\\bcicd\\b", " ci cd ")
                .replaceAll("\\bgolang\\b", " go ")
                .replaceAll("\\bmongo\\b", " mongodb ")
                .replaceAll("\\bgenai\\b", " generative ai ")
                .replaceAll("\\brestful\\b", " rest ")
                .replaceAll("\\bapis\\b", " api ")
                .replaceAll("[^a-z0-9]+", " ")
                .trim()
                .replaceAll("\\s+", " ");
    }

    static String normalizeLocation(String text) {
        return normalize(text)
                .replaceAll("\\bbangalore\\b", "bengaluru")
                .replaceAll("\\bgurgaon\\b", "gurugram")
                .replaceAll("\\bbombay\\b", "mumbai")
                .replaceAll("\\bmadras\\b", "chennai")
                .replaceAll("\\bcalcutta\\b", "kolkata")
                .replaceAll("\\b(?:united states of america|u s a|usa|u s)\\b", "united states")
                .replaceAll("\\bunited kingdom\\b|\\bgreat britain\\b", "uk")
                .replaceAll("\\baustralia\\b", "australia")
                .replaceAll("\\bin\\b", "india")
                .replaceAll("\\bus\\b", "united states")
                .replaceAll("\\buk\\b", "uk")
                .replaceAll("\\bau\\b", "australia");
    }

    private static String locationFromDescription(String description) {
        if (description == null) return "";
        Matcher matcher = DESCRIPTION_LOCATION.matcher(description);
        return matcher.find() ? matcher.group(1).trim() : "";
    }
}
