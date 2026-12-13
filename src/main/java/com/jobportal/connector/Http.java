package com.jobportal.connector;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobportal.config.AppProps;
import java.net.URI;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

@Component
public class Http {
    private static final Logger log = LoggerFactory.getLogger(Http.class);
    private static final int MAX_RETRIES = 3;
    private static final long BASE_RETRY_DELAY_MILLIS = 2000;
    private static final long MAX_RETRY_DELAY_MILLIS = 30000;
    private static final long RETRY_JITTER_MILLIS = 1000;
    private static final long MIN_HOST_INTERVAL_MILLIS = 250;

    private final RestClient rest;
    private final RestClient textRest;
    private final AppProps props;
    private final ObjectMapper mapper = new ObjectMapper();
    private final ConcurrentHashMap<String, Long> nextAllowedByHost = new ConcurrentHashMap<>();

    public static class EndpointBlockedException extends IllegalStateException {
        private final int statusCode;
        private final boolean challengeHtml;
        public EndpointBlockedException(int statusCode, boolean challengeHtml, String message) {
            super(message);
            this.statusCode = statusCode;
            this.challengeHtml = challengeHtml;
        }
        public int statusCode() { return statusCode; }
        public boolean challengeHtml() { return challengeHtml; }
    }

    public Http(AppProps props) {
        this.props = props;
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofSeconds(10));
        requestFactory.setReadTimeout(Duration.ofSeconds(30));
        this.rest = RestClient.builder()
                .requestFactory(requestFactory)
                .defaultHeader("User-Agent", "JobPortalBot/0.1 (personal job search)")
                .defaultHeader("Accept", "application/json")
                .build();
        this.textRest = RestClient.builder()
                .requestFactory(requestFactory)
                .defaultHeader("User-Agent", "JobPortalBot/0.1 (personal job search)")
                .defaultHeader("Accept", "application/xml, text/xml, text/html, */*")
                .build();
    }

    public JsonNode getJson(String url) {
        return getJson(url, MAX_RETRIES);
    }

    public JsonNode getJson(String url, int retryLimit) {
        return executeJson(url, () -> rest.get().uri(URI.create(url)).retrieve().body(String.class), retryLimit);
    }

    public JsonNode postJson(String url, Object body) {
        return postJson(url, body, MAX_RETRIES);
    }

    public JsonNode postJson(String url, Object body, int retryLimit) {
        String jsonBody;
        try {
            jsonBody = body instanceof String s ? s : mapper.writeValueAsString(body);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Failed to serialize JSON request body", e);
        }
        return executeJson(url, () -> rest.post()
                .uri(URI.create(url))
                .contentType(MediaType.APPLICATION_JSON)
                .body(jsonBody)
                .retrieve()
                .body(String.class), retryLimit);
    }

    public String getText(String url) {
        return retry(url, () -> {
            throttleHost(url);
            return textRest.get().uri(URI.create(url)).retrieve().body(String.class);
        }, MAX_RETRIES);
    }

    public String postFormText(String url, String formBody) {
        return retry(url, () -> {
            throttleHost(url);
            return textRest.post().uri(URI.create(url))
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(formBody).retrieve().body(String.class);
        }, MAX_RETRIES);
    }

    private JsonNode executeJson(String url, Supplier<String> call, int retryLimit) {
        return retry(url, () -> {
            throttleHost(url);
            long t0 = System.currentTimeMillis();
            String worker = Thread.currentThread().getName();
            log.debug("worker={} action=HTTP_REQUEST method=JSON url={}", worker, url);
            String raw = call.get();
            long elapsedMs = System.currentTimeMillis() - t0;
            if (raw == null || raw.isBlank()) {
                throw new IllegalStateException("Empty response from JSON endpoint: " + url);
            }
            String trimmed = raw.trim();
            if (looksLikeHtmlOrChallenge(trimmed)) {
                log.warn("[HTTP BLOCKED] worker={} status=200 responseTimeMs={} contentType=text/html url={} reason=HTML/challenge returned instead of JSON",
                        worker, elapsedMs, url);
                throw new EndpointBlockedException(200, true, "Challenge/HTML page returned instead of JSON from " + url);
            }
            try {
                JsonNode node = mapper.readTree(trimmed);
                log.debug("worker={} status=200 responseTimeMs={} contentType=application/json url={}",
                        worker, elapsedMs, url);
                return node;
            } catch (JsonProcessingException e) {
                throw new IllegalStateException("Invalid JSON response from " + url + ": " + e.getMessage(), e);
            }
        }, retryLimit);
    }

    private <T> T retry(String url, Supplier<T> request, int retryLimit) {
        int configuredRetries = props == null || props.scheduler() == null
                ? MAX_RETRIES : Math.max(0, props.scheduler().retries());
        int maxRetries = Math.min(MAX_RETRIES, Math.min(Math.max(0, retryLimit), configuredRetries));
        String host = hostOf(url);
        for (int retries = 0; ; retries++) {
            try {
                return request.get();
            } catch (RestClientResponseException e) {
                int code = e.getStatusCode().value();
                String body = e.getResponseBodyAsString();
                if (looksLikeHtmlOrChallenge(body)) {
                    log.warn("[HTTP CHALLENGE] host={} | status={} | url={} | reason=Cloudflare or anti-bot HTML challenge",
                            host, code, url);
                }
                if (!isRetryable(e.getStatusCode()) || retries >= maxRetries) {
                    log.error("[HTTP FAIL] host={} | status={} | url={} | retriesExhausted={}/{}",
                            host, code, url, retries, maxRetries);
                    boolean isHtml = looksLikeHtmlOrChallenge(body);
                    if (isHtml || code == 403 || code == 429) {
                        throw new EndpointBlockedException(code, isHtml,
                                "HTTP " + code + " from " + host + (isHtml ? " (Challenge HTML)" : ""));
                    }
                    throw e;
                }
                long retryAfter = retryAfterMillis(e.getResponseHeaders() == null
                        ? null : e.getResponseHeaders().getFirst("Retry-After"));
                long delay = Math.max(nextDelayMillis(retries), retryAfter);
                waitBeforeRetry(host, retries + 1, maxRetries, code, delay);
            } catch (ResourceAccessException e) {
                if (retries >= maxRetries) {
                    log.error("[HTTP TIMEOUT/NET FAIL] host={} | url={} | error={}", host, url, e.getMessage());
                    throw e;
                }
                waitBeforeRetry(host, retries + 1, maxRetries, null, nextDelayMillis(retries));
            }
        }
    }

    public static boolean looksLikeHtmlOrChallenge(String body) {
        if (body == null || body.isBlank()) return false;
        String lower = body.trim().toLowerCase(Locale.ROOT);
        if (lower.startsWith("{") || lower.startsWith("[")) {
            return false;
        }
        return lower.startsWith("<!doctype html")
                || lower.startsWith("<html")
                || lower.contains("cloudflare")
                || lower.contains("security check")
                || lower.contains("attention required")
                || lower.contains("just a moment")
                || lower.contains("verify you are human")
                || lower.contains("cf-ray");
    }

    private void throttleHost(String url) {
        String host = hostOf(url);
        if (host.isEmpty()) return;
        if (nextAllowedByHost.size() > 500) {
            nextAllowedByHost.clear();
        }
        long now = System.currentTimeMillis();
        Long prev = nextAllowedByHost.put(host, now + MIN_HOST_INTERVAL_MILLIS);
        if (prev != null && prev > now) {
            long sleepMs = Math.min(prev - now, 2000);
            try {
                Thread.sleep(sleepMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static String hostOf(String url) {
        try {
            String host = URI.create(url).getHost();
            return host == null ? "" : host.toLowerCase(Locale.ROOT);
        } catch (Exception e) {
            return "";
        }
    }

    private boolean isRetryable(HttpStatusCode status) {
        int code = status.value();
        return code == 408 || code == 429 || status.is5xxServerError();
    }

    private long nextDelayMillis(int attempt) {
        long exp = BASE_RETRY_DELAY_MILLIS * (1L << Math.min(attempt, 4));
        long jitter = ThreadLocalRandom.current().nextLong(RETRY_JITTER_MILLIS + 1);
        return Math.min(MAX_RETRY_DELAY_MILLIS, exp + jitter);
    }

    private long retryAfterMillis(String value) {
        if (value == null || value.isBlank()) return 0;
        try {
            return Math.min(MAX_RETRY_DELAY_MILLIS, Math.max(0, Math.multiplyExact(Long.parseLong(value.trim()), 1000)));
        } catch (NumberFormatException | ArithmeticException ignored) {
            try {
                long diff = ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME)
                        .toInstant().toEpochMilli() - System.currentTimeMillis();
                return Math.min(MAX_RETRY_DELAY_MILLIS, Math.max(0, diff));
            } catch (DateTimeParseException ignoredDate) {
                return 0;
            }
        }
    }

    private void waitBeforeRetry(String host, int retryNumber, int maxRetries, Integer status, long delayMillis) {
        log.warn("[HTTP RETRY] host={} | transientStatus={} | retry={}/{} | delayMs={}",
                host, status == null ? "network" : status, retryNumber, maxRetries, delayMillis);
        try {
            Thread.sleep(delayMillis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting to retry an HTTP request", e);
        }
    }
}
