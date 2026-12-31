package com.deskpilot.server.tenant.domain;

import java.time.OffsetDateTime;

public class UserAccount {
    private Long id;
    private Long tenantId;
    private String username;
    private String email;
    private String displayName;
    private String passwordHash;
    private String role;
    private String agentStatus;
    private Integer maxConcurrentTickets;
    private Boolean active;
    private long sessionVersion;

    public long getSessionVersion() { return sessionVersion; }
    public void setSessionVersion(long sessionVersion) { this.sessionVersion = sessionVersion; }
    private OffsetDateTime createdAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public String getUsername() { return username; }
    public void setUsername(String username) { this.username = username; }
    public String getEmail() { return email; }
    public void setEmail(String email) { this.email = email; }
    public String getDisplayName() { return displayName; }
    public void setDisplayName(String displayName) { this.displayName = displayName; }
    public String getPasswordHash() { return passwordHash; }
    public void setPasswordHash(String passwordHash) { this.passwordHash = passwordHash; }
    public String getRole() { return role; }
    public void setRole(String role) { this.role = role; }
    public String getAgentStatus() { return agentStatus; }
    public void setAgentStatus(String agentStatus) { this.agentStatus = agentStatus; }
    public Integer getMaxConcurrentTickets() { return maxConcurrentTickets; }
    public void setMaxConcurrentTickets(Integer maxConcurrentTickets) { this.maxConcurrentTickets = maxConcurrentTickets; }
    public Boolean getActive() { return active; }
    public void setActive(Boolean active) { this.active = active; }
    public OffsetDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(OffsetDateTime createdAt) { this.createdAt = createdAt; }
}
