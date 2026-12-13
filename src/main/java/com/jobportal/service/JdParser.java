package com.jobportal.service;

import com.jobportal.domain.Job;
import java.util.*;
import java.util.regex.*;

/**
 * Extracts structured metadata (experience, required/preferred skills, education, seniority)
 * from job titles and descriptions using deterministic rules and canonical skill synonyms.
 */
public final class JdParser {
    public record ParsedJd(
            String experienceText,
            Integer minExperienceYears,
            Integer maxExperienceYears,
            String requiredSkills,
            String preferredSkills,
            String education,
            String seniority) {}

    private record SkillDef(String canonical, Pattern pattern) {}

    private static final List<SkillDef> SKILL_DEFINITIONS = List.of(
            skill("Java", "\\bjava\\b(?!\\s*script)"),
            skill("Spring Boot", "\\bspring\\s*boot\\b|\\bspringboot\\b"),
            skill("Spring Cloud", "\\bspring\\s*cloud\\b"),
            skill("Spring", "\\bspring\\s*(?:framework|mvc|security|data|webflux)?\\b"),
            skill("Hibernate", "\\bhibernate\\b|\\bjpa\\b"),
            skill("Microservices", "\\bmicro\\s*-?\\s*services?\\b"),
            skill("REST API", "\\brest(?:ful)?\\s*(?:apis?)?\\b"),
            skill("GraphQL", "\\bgraphql\\b"),
            skill("gRPC", "\\bgrpc\\b"),
            skill("SQL", "\\bsql\\b"),
            skill("PostgreSQL", "\\bpostgres(?:ql)?\\b"),
            skill("MySQL", "\\bmysql\\b"),
            skill("Oracle DB", "\\boracle\\s*(?:db|database|sql|pl/?sql)\\b"),
            skill("MongoDB", "\\bmongodb\\b|\\bmongo\\b"),
            skill("Redis", "\\bredis\\b"),
            skill("Kafka", "\\bkafka\\b"),
            skill("RabbitMQ", "\\brabbitmq\\b"),
            skill("Elasticsearch", "\\belasticsearch\\b|\\belastic\\s*search\\b"),
            skill("Snowflake", "\\bsnowflake\\b"),
            skill("Python", "\\bpython\\b"),
            skill("FastAPI", "\\bfastapi\\b"),
            skill("Django", "\\bdjango\\b"),
            skill("Node.js", "\\bnode\\s*\\.?\\s*js\\b|\\bnodejs\\b"),
            skill("TypeScript", "\\btypescript\\b"),
            skill("JavaScript", "\\bjavascript\\b"),
            skill("React", "\\breact\\s*\\.?\\s*js\\b|\\breactjs\\b|\\breact\\b"),
            skill("Next.js", "\\bnext\\s*\\.?\\s*js\\b|\\bnextjs\\b"),
            skill("Angular", "\\bangular\\b"),
            skill("Vue", "\\bvue\\s*\\.?\\s*js\\b|\\bvuejs\\b"),
            skill("C#", "c\\s*#|\\bcsharp\\b"),
            skill(".NET", "\\.net\\b|\\bdotnet\\b"),
            skill("C++", "c\\s*\\+\\s*\\+|\\bcpp\\b"),
            skill("Go", "\\bgolang\\b|\\bgo\\s+(?:language|programming|services|microservices)\\b"),
            skill("Rust", "\\brust\\b"),
            skill("AWS", "\\baws\\b|\\bamazon\\s+web\\s+services\\b"),
            skill("Azure", "\\bazure\\b"),
            skill("Google Cloud", "\\bgcp\\b|\\bgoogle\\s+cloud(?:\\s+platform)?\\b"),
            skill("Docker", "\\bdocker\\b"),
            skill("Kubernetes", "\\bkubernetes\\b|\\bk8s\\b"),
            skill("Terraform", "\\bterraform\\b"),
            skill("Jenkins", "\\bjenkins\\b"),
            skill("CI/CD", "\\bci\\s*/\\s*cd\\b|\\bcicd\\b"),
            skill("Maven", "\\bmaven\\b"),
            skill("Gradle", "\\bgradle\\b"),
            skill("Git", "\\bgit\\b|\\bgithub\\b|\\bgitlab\\b"),
            skill("Linux", "\\blinux\\b|\\bunix\\b"),
            skill("OAuth", "\\boauth\\b|\\boauth2\\b"),
            skill("JWT", "\\bjwt\\b"),
            skill("Prometheus", "\\bprometheus\\b"),
            skill("Grafana", "\\bgrafana\\b"),
            skill("Selenium", "\\bselenium\\b"),
            skill("Cypress", "\\bcypress\\b"),
            skill("Playwright", "\\bplaywright\\b"),
            skill("JUnit", "\\bjunit\\b"),
            skill("Mockito", "\\bmockito\\b"),
            skill("Spark", "\\bapache\\s+spark\\b|\\bpyspark\\b|\\bspark\\b"),
            skill("Hadoop", "\\bhadoop\\b"),
            skill("Machine Learning", "\\bmachine\\s+learning\\b"),
            skill("Generative AI", "\\bgenerative\\s+ai\\b|\\bgenai\\b|\\bllm\\b|\\bllms\\b"),
            skill("System Design", "\\bsystem\\s+design\\b"),
            skill("DevOps", "\\bdevops\\b")
    );

    private static final Pattern EXP_RANGE = Pattern.compile(
            "\\b(\\d{1,2})\\s*(?:(?:[-\\u2013\\u2014]|to)\\s*(\\d{1,2}))?\\s*(\\+|plus)?\\s*(?:years?|yrs?)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern OPTIONAL_CLAUSE = Pattern.compile(
            "\\b(?:preferred|preferably|nice to have|bonus|desired|good to have|plus)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern REQUIRED_CLAUSE = Pattern.compile(
            "\\b(?:required|minimum|at least|must have|must possess)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern NON_CANDIDATE_YEARS = Pattern.compile(
            "\\b(?:ago|founded|established|history|heritage|in business|celebrating|anniversary|serving|since|warranty)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern EXPERIENCE_CONTEXT = Pattern.compile(
            "\\b(?:experience|exp|expertise|background|hands[-\\s]?on)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern PREFERRED_SECTION = Pattern.compile(
            "(?is)(?:nice\\s+to\\s+have|preferred\\s+(?:qualifications|skills|experience)|good\\s+to\\s+have|bonus\\s+(?:points|skills))[:\\s]*(.{0,800})");

    private static final List<Map.Entry<String, Pattern>> EDUCATION_PATTERNS = List.of(
            Map.entry("B.Tech / B.E.", Pattern.compile("\\bb\\.?\\s*tech\\b|\\bb\\.?\\s*e\\.?\\b|\\bbachelor\\s+of\\s+(?:technology|engineering)\\b", Pattern.CASE_INSENSITIVE)),
            Map.entry("M.Tech / M.E.", Pattern.compile("\\bm\\.?\\s*tech\\b|\\bm\\.?\\s*e\\.?\\b|\\bmaster\\s+of\\s+(?:technology|engineering)\\b", Pattern.CASE_INSENSITIVE)),
            Map.entry("MCA", Pattern.compile("\\bmca\\b|\\bmaster\\s+of\\s+computer\\s+applications\\b", Pattern.CASE_INSENSITIVE)),
            Map.entry("Bachelor's Degree", Pattern.compile("\\bbachelor'?s\\b|\\bbs\\b|\\bb\\.s\\.\\b|\\bundergraduate\\s+degree\\b", Pattern.CASE_INSENSITIVE)),
            Map.entry("Master's Degree", Pattern.compile("\\bmaster'?s\\b|\\bms\\b|\\bm\\.s\\.\\b|\\bmba\\b", Pattern.CASE_INSENSITIVE)),
            Map.entry("PhD", Pattern.compile("\\bph\\.?d\\.?\\b|\\bdoctorate\\b", Pattern.CASE_INSENSITIVE)),
            Map.entry("Computer Science / IT", Pattern.compile("\\bcomputer\\s+science\\b|\\binformation\\s+technology\\b|\\bsoftware\\s+engineering\\b", Pattern.CASE_INSENSITIVE))
    );

    private JdParser() {}

    private static SkillDef skill(String canonical, String regex) {
        return new SkillDef(canonical, Pattern.compile(regex, Pattern.CASE_INSENSITIVE));
    }

    public static ParsedJd parse(String title, String description) {
        String safeTitle = title == null ? "" : title;
        String safeDesc = description == null ? "" : description;
        String combined = safeTitle + "\n" + safeDesc;

        // Experience extraction
        Integer minExp = null;
        Integer maxExp = null;
        String expText = null;
        String lowerDesc = safeDesc.toLowerCase(Locale.ROOT);
        Matcher m = EXP_RANGE.matcher(lowerDesc);
        while (m.find()) {
            int clauseStart = Math.max(
                    lowerDesc.lastIndexOf('.', m.start() - 1),
                    Math.max(lowerDesc.lastIndexOf(';', m.start() - 1),
                            Math.max(lowerDesc.lastIndexOf('\n', m.start() - 1),
                                    lowerDesc.lastIndexOf('\r', m.start() - 1)))) + 1;
            int clauseEnd = lowerDesc.length();
            for (char boundary : new char[] {'.', ';', '\n', '\r'}) {
                int next = lowerDesc.indexOf(boundary, m.end());
                if (next >= 0) clauseEnd = Math.min(clauseEnd, next);
            }
            String clause = lowerDesc.substring(clauseStart, clauseEnd);
            String prefix = lowerDesc.substring(Math.max(clauseStart, m.start() - 70), m.start());
            String suffix = lowerDesc.substring(m.end(), Math.min(lowerDesc.length(), m.end() + 30));
            boolean optionalOnly = OPTIONAL_CLAUSE.matcher(clause).find()
                    && !REQUIRED_CLAUSE.matcher(clause).find();
            int low = Integer.parseInt(m.group(1));
            Integer high = m.group(2) != null ? Integer.parseInt(m.group(2)) : null;
            boolean companyHistory = NON_CANDIDATE_YEARS.matcher(clause).find()
                    && !EXPERIENCE_CONTEXT.matcher(clause).find();
            boolean implausible = low > 20
                    && !EXPERIENCE_CONTEXT.matcher(clause).find()
                    && !REQUIRED_CLAUSE.matcher(clause).find();
            if (prefix.matches("(?s).*\\b(?:up to|maximum|max)\\s*$")
                    || optionalOnly
                    || companyHistory
                    || implausible
                    || suffix.matches("(?s)^\\s*(?:of\\s+)?(?:age|years old)\\b.*")) {
                continue;
            }
            if (minExp == null || low > minExp) {
                minExp = low;
                maxExp = high;
                expText = high != null ? (low + "-" + high + " years")
                        : (m.group(3) != null ? (low + "+ years") : (low + " years"));
            }
        }

        // Preferred skills block
        StringBuilder prefBlock = new StringBuilder();
        Matcher prefMatcher = PREFERRED_SECTION.matcher(safeDesc);
        while (prefMatcher.find()) {
            prefBlock.append(' ').append(prefMatcher.group(1));
        }
        String prefText = prefBlock.toString();

        Set<String> allSkills = new LinkedHashSet<>();
        Set<String> prefSkills = new LinkedHashSet<>();
        for (SkillDef def : SKILL_DEFINITIONS) {
            if (def.pattern().matcher(combined).find()) {
                allSkills.add(def.canonical());
            }
            if (!prefText.isEmpty() && def.pattern().matcher(prefText).find()) {
                prefSkills.add(def.canonical());
            }
        }
        Set<String> reqSkills = new LinkedHashSet<>(allSkills);
        reqSkills.removeAll(prefSkills);
        if (reqSkills.isEmpty() && !allSkills.isEmpty()) {
            reqSkills.addAll(allSkills);
        }

        Set<String> eduSet = new LinkedHashSet<>();
        for (var entry : EDUCATION_PATTERNS) {
            if (entry.getValue().matcher(combined).find()) {
                eduSet.add(entry.getKey());
            }
        }

        String seniority = detectSeniority(safeTitle, minExp);

        return new ParsedJd(
                expText,
                minExp,
                maxExp,
                String.join(", ", reqSkills),
                String.join(", ", prefSkills),
                String.join(", ", eduSet),
                seniority
        );
    }

    public static void populate(Job job) {
        if (job == null) return;
        ParsedJd parsed = parse(job.title, job.description);
        job.experienceText = parsed.experienceText();
        job.minExperienceYears = parsed.minExperienceYears();
        job.maxExperienceYears = parsed.maxExperienceYears();
        job.extractedSkills = parsed.requiredSkills();
        job.preferredSkills = parsed.preferredSkills();
        job.education = parsed.education();
        job.seniority = parsed.seniority();
    }

    public static String detectSeniority(String title, Integer minExp) {
        String lower = title == null ? "" : title.toLowerCase(Locale.ROOT);
        if (lower.matches(".*\\b(?:intern|internship|trainee|apprentice|fresher|campus)\\b.*")) {
            return "INTERN";
        }
        if (lower.matches(".*\\b(?:director|vp|vice president|head of|distinguished|fellow)\\b.*")) {
            return "EXECUTIVE";
        }
        if (lower.matches(".*\\b(?:principal|staff|architect)\\b.*")) {
            return "STAFF_PRINCIPAL";
        }
        if (lower.matches(".*\\b(?:lead|tech lead|team lead|manager|engineering manager)\\b.*")) {
            return "LEAD_MANAGER";
        }
        if (lower.matches(".*\\b(?:senior|sr\\.?|iii|iv|sde\\s*2|sde\\s*3|sde-2|sde-3|l4|l5)\\b.*")) {
            return "SENIOR";
        }
        if (lower.matches(".*\\b(?:junior|jr\\.?|associate|entry|i|sde\\s*1|sde-1)\\b.*")) {
            return "JUNIOR";
        }
        if (minExp != null) {
            if (minExp >= 7) return "STAFF_PRINCIPAL";
            if (minExp >= 4) return "SENIOR";
            if (minExp <= 2) return "JUNIOR";
        }
        return "MID";
    }
}
