package com.deskpilot.server.tenant.domain;

public class RoutingRule {
    private Long id;
    private Long tenantId;
    private String name;
    private String category;
    private String keywordsJson;
    private Long targetSkillGroupId;
    private String targetSkillGroupName;
    private String defaultPriority;
    private Boolean autoAiEnabled;
    private Integer ruleOrder;
    private Boolean active;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getCategory() { return category; }
    public void setCategory(String category) { this.category = category; }
    public String getKeywordsJson() { return keywordsJson; }
    public void setKeywordsJson(String keywordsJson) { this.keywordsJson = keywordsJson; }
    public Long getTargetSkillGroupId() { return targetSkillGroupId; }
    public void setTargetSkillGroupId(Long targetSkillGroupId) { this.targetSkillGroupId = targetSkillGroupId; }
    public String getTargetSkillGroupName() { return targetSkillGroupName; }
    public void setTargetSkillGroupName(String targetSkillGroupName) { this.targetSkillGroupName = targetSkillGroupName; }
    public String getDefaultPriority() { return defaultPriority; }
    public void setDefaultPriority(String defaultPriority) { this.defaultPriority = defaultPriority; }
    public Boolean getAutoAiEnabled() { return autoAiEnabled; }
    public void setAutoAiEnabled(Boolean autoAiEnabled) { this.autoAiEnabled = autoAiEnabled; }
    public Integer getRuleOrder() { return ruleOrder; }
    public void setRuleOrder(Integer ruleOrder) { this.ruleOrder = ruleOrder; }
    public Boolean getActive() { return active; }
    public void setActive(Boolean active) { this.active = active; }
}
