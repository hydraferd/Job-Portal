package com.jobportal.connector;

import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import org.jsoup.Jsoup;

final class Text {
    private Text() {}
    static String html(String s) { return s == null ? "" : Jsoup.parse(s).text(); }
    static Instant iso(String s) {
        if (s == null || s.isBlank()) return null;
        try { return OffsetDateTime.parse(s).toInstant(); } catch (Exception ignored) {}
        try { return LocalDateTime.parse(s, DateTimeFormatter.ISO_LOCAL_DATE_TIME).toInstant(ZoneOffset.UTC); }
        catch (Exception ignored) {}
        try { return ZonedDateTime.parse(s,
                DateTimeFormatter.ofPattern("EEE MMM d HH:mm:ss z yyyy", Locale.US)).toInstant(); }
        catch (Exception ignored) {}
        try { return LocalDateTime.parse(s, DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss 'UTC'", Locale.ROOT))
                .toInstant(ZoneOffset.UTC); } catch (Exception ignored) {}
        try { return LocalDate.parse(s).atStartOfDay(ZoneOffset.UTC).toInstant(); } catch (Exception ignored) {}
        try { return LocalDate.parse(s, DateTimeFormatter.ofPattern("dd-MMM-yyyy", Locale.US))
                .atStartOfDay(ZoneOffset.UTC).toInstant(); } catch (Exception ignored) {}
        return null;
    }
    static Instant millis(long ms) { return ms > 0 ? Instant.ofEpochMilli(ms) : null; }
}
