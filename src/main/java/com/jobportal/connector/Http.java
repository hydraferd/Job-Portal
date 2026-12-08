package com.jobportal.connector;

import com.fasterxml.jackson.databind.JsonNode;
import com.jobportal.config.AppProps;
import java.net.URI;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.client.RestClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Component
public class Http {
    private static final Logger log = LoggerFactory.getLogger(Http.class);
    private static final int MAX_RETRIES = 3;
    private static final long RETRY_DELAY_MILLIS = 3000;
    private static final long RETRY_JITTER_MILLIS = 1000;

    private final RestClient rest;
    private final RestClient textRest;
    private final AppProps props;

    public Http(AppProps props) {
        this.props = props;
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofSeconds(10));
        requestFactory.setReadTimeout(Duration.ofSeconds(30));
        this.rest = RestClient.builder()
                .requestFactory(requestFactory)
                .defaultHeader("User-Agent", "JobPortalBot/0.1 (personal job search)")
                .defaultHeader("Accept", "application/json").build();
        this.textRest = RestClient.builder()
                .requestFactory(requestFactory)
                .defaultHeader("User-Agent", "JobPortalBot/0.1 (personal job search)")
                .defaultHeader("Accept", "application/xml, text/xml, */*").build();
    }

    public JsonNode getJson(String url) {
        return get(url, JsonNode.class, rest);
    }

    public JsonNode getJson(String url, int retryLimit) {
        return get(url, JsonNode.class, rest, retryLimit);
    }

    public String getText(String url) {
        return get(url, String.class, textRest);
    }

    private <T> T get(String url, Class<T> type, RestClient client) {
        return retry(() -> client.get().uri(URI.create(url)).retrieve().body(type));
    }

    private <T> T get(String url, Class<T> type, RestClient client, int retryLimit) {
        return retry(() -> client.get().uri(URI.create(url)).retrieve().body(type), retryLimit);
    }

    public String postFormText(String url, String formBody) {
        return retry(() -> textRest.post().uri(URI.create(url))
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(formBody).retrieve().body(String.class));
    }

    private <T> T retry(Supplier<T> request) {
        return retry(request, MAX_RETRIES);
    }

    private <T> T retry(Supplier<T> request, int retryLimit) {
        int maxRetries = Math.min(MAX_RETRIES,
                Math.min(Math.max(0, retryLimit), Math.max(0, props.scheduler().retries())));
        for (int retries = 0; ; retries++) {
            try {
                return request.get();
            } catch (RestClientResponseException e) {
                if (!isRetryable(e.getStatusCode()) || retries >= maxRetries) throw e;
                long retryAfter = retryAfterMillis(e.getResponseHeaders() == null
                        ? null : e.getResponseHeaders().getFirst("Retry-After"));
                waitBeforeRetry(retries + 1, maxRetries, e.getStatusCode().value(),
                        Math.max(nextDelayMillis(), retryAfter));
            } catch (ResourceAccessException e) {
                if (retries >= maxRetries) throw e;
                waitBeforeRetry(retries + 1, maxRetries, null, nextDelayMillis());
            }
        }
    }

    private boolean isRetryable(HttpStatusCode status) {
        int code = status.value();
        return code == 408 || code == 429 || status.is5xxServerError();
    }

    private long nextDelayMillis() {
        return RETRY_DELAY_MILLIS + ThreadLocalRandom.current().nextLong(RETRY_JITTER_MILLIS + 1);
    }

    private long retryAfterMillis(String value) {
        if (value == null || value.isBlank()) return 0;
        try {
            return Math.max(0, Math.multiplyExact(Long.parseLong(value.trim()), 1000));
        } catch (NumberFormatException | ArithmeticException ignored) {
            try {
                return Math.max(0, ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME)
                        .toInstant().toEpochMilli() - System.currentTimeMillis());
            } catch (DateTimeParseException ignoredDate) {
                return 0;
            }
        }
    }

    private void waitBeforeRetry(int retryNumber, int maxRetries, Integer status, long delayMillis) {
        log.warn("[HTTP RETRY] transientStatus={} retry={}/{} delayMs={}",
                status == null ? "network" : status, retryNumber, maxRetries, delayMillis);
        try {
            Thread.sleep(delayMillis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting to retry an HTTP request", e);
        }
    }
}
