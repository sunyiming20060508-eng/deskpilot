package com.deskpilot.server.tenant.domain;

public class SkillGroup {
    private Long id;
    private Long tenantId;
    private String groupCode;
    private String name;
    private String description;
    private Integer tier;
    private Long escalationGroupId;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public String getGroupCode() { return groupCode; }
    public void setGroupCode(String groupCode) { this.groupCode = groupCode; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }
    public Integer getTier() { return tier; }
    public void setTier(Integer tier) { this.tier = tier; }
    public Long getEscalationGroupId() { return escalationGroupId; }
    public void setEscalationGroupId(Long escalationGroupId) { this.escalationGroupId = escalationGroupId; }
}
