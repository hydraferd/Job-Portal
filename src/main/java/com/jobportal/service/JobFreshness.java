package com.jobportal.service;

import com.jobportal.domain.Profile;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

public final class JobFreshness {
    public static final int DEFAULT_MAX_AGE_DAYS = 10;
    public static final long MAX_AGE_DAYS = DEFAULT_MAX_AGE_DAYS;
    private static final Instant EARLIEST_SUPPORTED_DATE = Instant.parse("0001-01-01T00:00:00Z");

    private JobFreshness() {}

    public static Instant cutoff() {
        return cutoff(DEFAULT_MAX_AGE_DAYS);
    }

    public static Instant cutoff(Profile profile) {
        return cutoff(days(profile));
    }

    public static int days(Profile profile) {
        return profile == null ? DEFAULT_MAX_AGE_DAYS : profile.freshnessDays;
    }

    public static Instant cutoff(int freshnessDays) {
        if (freshnessDays < 1) {
            throw new IllegalArgumentException("freshnessDays must be a positive whole number");
        }
        Instant now = Instant.now();
        long supportedDays = ChronoUnit.DAYS.between(EARLIEST_SUPPORTED_DATE, now);
        return freshnessDays >= supportedDays
                ? EARLIEST_SUPPORTED_DATE
                : now.minus(freshnessDays, ChronoUnit.DAYS);
    }

    public static boolean isRecent(Instant postedAt, Instant discoveredAt, Instant cutoff) {
        Instant effectiveDate = postedAt != null ? postedAt : discoveredAt;
        return effectiveDate != null && !effectiveDate.isBefore(cutoff);
    }
}
