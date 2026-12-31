package com.deskpilot.server.tenant.domain;

import java.math.BigDecimal;

public class SlaPolicy {
    private Long id;
    private Long tenantId;
    private String priority;
    private String name;
    private Integer firstResponseMinutes;
    private Integer resolveMinutes;
    private BigDecimal warnRatio;
    private Long escalationGroupId;
    private Boolean active;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public String getPriority() { return priority; }
    public void setPriority(String priority) { this.priority = priority; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public Integer getFirstResponseMinutes() { return firstResponseMinutes; }
    public void setFirstResponseMinutes(Integer firstResponseMinutes) { this.firstResponseMinutes = firstResponseMinutes; }
    public Integer getResolveMinutes() { return resolveMinutes; }
    public void setResolveMinutes(Integer resolveMinutes) { this.resolveMinutes = resolveMinutes; }
    public BigDecimal getWarnRatio() { return warnRatio; }
    public void setWarnRatio(BigDecimal warnRatio) { this.warnRatio = warnRatio; }
    public Long getEscalationGroupId() { return escalationGroupId; }
    public void setEscalationGroupId(Long escalationGroupId) { this.escalationGroupId = escalationGroupId; }
    public Boolean getActive() { return active; }
    public void setActive(Boolean active) { this.active = active; }
}
