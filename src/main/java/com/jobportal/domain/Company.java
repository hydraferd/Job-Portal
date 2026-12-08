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
}
