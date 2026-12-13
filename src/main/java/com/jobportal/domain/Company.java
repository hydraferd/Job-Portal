package com.jobportal.domain;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
public class Company {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) public Long id;
    public String name;
    @Enumerated(EnumType.STRING) public Platform platform;
    /** Board slug or company identifier required by the selected ATS connector. */
    public String boardToken;
    /** Careers page URL, required for CUSTOM. */
    public String careersUrl;
    public boolean enabled = true;
    public Instant lastSyncAt;
    @Enumerated(EnumType.STRING) public CompanyCategory category = CompanyCategory.GLOBAL_OTHER;
    public String hqCountry;
    public String syncStatus = "IDLE";
    public Long lockedByRunId;
    public String lockedByWorker;
    public Instant lockExpiresAt;
    public Long lastRunId;
    public int consecutiveFailures;
    public String lastError;
    public String disabledReason;
    public Instant nextRetryAt;
    public Integer lastHttpStatus;
}
