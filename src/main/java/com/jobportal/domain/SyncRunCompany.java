package com.jobportal.domain;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "sync_run_company", uniqueConstraints = {
        @UniqueConstraint(name = "uq_sync_run_company", columnNames = {"run_id", "company_id"})
})
public class SyncRunCompany {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    public Long id;

    @Column(name = "run_id", nullable = false)
    public Long runId;

    @Column(name = "company_id", nullable = false)
    public Long companyId;

    @Column(nullable = false)
    public String status;

    public String workerName;
    @Column(nullable = false)
    public Instant claimedAt;
    @Column(nullable = false)
    public Instant lockExpiresAt;
    public Instant finishedAt;
    public int attemptCount = 1;
    public int jobsFound;
    public int newJobs;
    public String errorMessage;
}
