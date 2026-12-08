package com.jobportal.domain;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "third_party_job")
public class ThirdPartyJob {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) public Long id;
    public String portalName;
    @Column(columnDefinition = "TEXT") public String externalId;
    @Column(columnDefinition = "TEXT") public String companyName;
    @Column(columnDefinition = "TEXT") public String title;
    @Column(columnDefinition = "TEXT") public String location;
    @Column(columnDefinition = "TEXT") public String url;
    @JsonIgnore @Column(columnDefinition = "TEXT") public String description;
    public Instant postedAt;
    public Instant discoveredAt;
    public int matchScore;
    public boolean matched;
    public boolean profileRequirementsMet;
    public boolean applied;
    public Instant appliedAt;
}
