package com.deskpilot.server.ticket.domain;

import java.time.OffsetDateTime;

public class Ticket {
    private Long id;
    private Long tenantId;
    private String ticketNo;
    private String title;
    private String description;
    private String category;
    private String status;
    private String priority;
    private String ownerMode;
    private Long assignmentEpoch;
    private Long version;
    private Long customerId;
    private String customerName;
    private String customerEmail;
    private Long assigneeId;
    private String assigneeName;
    private Long skillGroupId;
    private String skillGroupName;
    private String tagsJson;
    private String handoffBriefJson;
    private Integer csatScore;
    private String csatComment;
    private OffsetDateTime firstResponseDueAt;
    private OffsetDateTime firstRespondedAt;
    private OffsetDateTime resolveDueAt;
    private OffsetDateTime resolvedAt;
    private OffsetDateTime closedAt;
    private Boolean slaWarned;
    private Boolean slaBreached;
    private Boolean slaEscalated;
    private Boolean frtWarned;
    private Boolean frtBreached;
    private Boolean ttrWarned;
    private Boolean ttrBreached;
    private Long pendingCustomerMsgSeq;
    private OffsetDateTime aiTurnStartedAt;
    private OffsetDateTime lastMessageAt;
    private OffsetDateTime createdAt;
    private OffsetDateTime updatedAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public String getTicketNo() { return ticketNo; }
    public void setTicketNo(String ticketNo) { this.ticketNo = ticketNo; }
    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }
    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }
    public String getCategory() { return category; }
    public void setCategory(String category) { this.category = category; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getPriority() { return priority; }
    public void setPriority(String priority) { this.priority = priority; }
    public String getOwnerMode() { return ownerMode; }
    public void setOwnerMode(String ownerMode) { this.ownerMode = ownerMode; }
    public Long getAssignmentEpoch() { return assignmentEpoch; }
    public void setAssignmentEpoch(Long assignmentEpoch) { this.assignmentEpoch = assignmentEpoch; }
    public Long getVersion() { return version; }
    public void setVersion(Long version) { this.version = version; }
    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long customerId) { this.customerId = customerId; }
    public String getCustomerName() { return customerName; }
    public void setCustomerName(String customerName) { this.customerName = customerName; }
    public String getCustomerEmail() { return customerEmail; }
    public void setCustomerEmail(String customerEmail) { this.customerEmail = customerEmail; }
    public Long getAssigneeId() { return assigneeId; }
    public void setAssigneeId(Long assigneeId) { this.assigneeId = assigneeId; }
    public String getAssigneeName() { return assigneeName; }
    public void setAssigneeName(String assigneeName) { this.assigneeName = assigneeName; }
    public Long getSkillGroupId() { return skillGroupId; }
    public void setSkillGroupId(Long skillGroupId) { this.skillGroupId = skillGroupId; }
    public String getSkillGroupName() { return skillGroupName; }
    public void setSkillGroupName(String skillGroupName) { this.skillGroupName = skillGroupName; }
    public String getTagsJson() { return tagsJson; }
    public void setTagsJson(String tagsJson) { this.tagsJson = tagsJson; }
    public String getHandoffBriefJson() { return handoffBriefJson; }
    public void setHandoffBriefJson(String handoffBriefJson) { this.handoffBriefJson = handoffBriefJson; }
    public Integer getCsatScore() { return csatScore; }
    public void setCsatScore(Integer csatScore) { this.csatScore = csatScore; }
    public String getCsatComment() { return csatComment; }
    public void setCsatComment(String csatComment) { this.csatComment = csatComment; }
    public OffsetDateTime getFirstResponseDueAt() { return firstResponseDueAt; }
    public void setFirstResponseDueAt(OffsetDateTime firstResponseDueAt) { this.firstResponseDueAt = firstResponseDueAt; }
    public OffsetDateTime getFirstRespondedAt() { return firstRespondedAt; }
    public void setFirstRespondedAt(OffsetDateTime firstRespondedAt) { this.firstRespondedAt = firstRespondedAt; }
    public OffsetDateTime getResolveDueAt() { return resolveDueAt; }
    public void setResolveDueAt(OffsetDateTime resolveDueAt) { this.resolveDueAt = resolveDueAt; }
    public OffsetDateTime getResolvedAt() { return resolvedAt; }
    public void setResolvedAt(OffsetDateTime resolvedAt) { this.resolvedAt = resolvedAt; }
    public OffsetDateTime getClosedAt() { return closedAt; }
    public void setClosedAt(OffsetDateTime closedAt) { this.closedAt = closedAt; }
    public Boolean getSlaWarned() { return slaWarned; }
    public void setSlaWarned(Boolean slaWarned) { this.slaWarned = slaWarned; }
    public Boolean getSlaBreached() { return slaBreached; }
    public void setSlaBreached(Boolean slaBreached) { this.slaBreached = slaBreached; }
    public Boolean getSlaEscalated() { return slaEscalated; }
    public void setSlaEscalated(Boolean slaEscalated) { this.slaEscalated = slaEscalated; }
    public Boolean getFrtWarned() { return frtWarned; }
    public void setFrtWarned(Boolean frtWarned) { this.frtWarned = frtWarned; }
    public Boolean getFrtBreached() { return frtBreached; }
    public void setFrtBreached(Boolean frtBreached) { this.frtBreached = frtBreached; }
    public Boolean getTtrWarned() { return ttrWarned; }
    public void setTtrWarned(Boolean ttrWarned) { this.ttrWarned = ttrWarned; }
    public Boolean getTtrBreached() { return ttrBreached; }
    public void setTtrBreached(Boolean ttrBreached) { this.ttrBreached = ttrBreached; }
    public Long getPendingCustomerMsgSeq() { return pendingCustomerMsgSeq; }
    public void setPendingCustomerMsgSeq(Long pendingCustomerMsgSeq) { this.pendingCustomerMsgSeq = pendingCustomerMsgSeq; }
    public OffsetDateTime getAiTurnStartedAt() { return aiTurnStartedAt; }
    public void setAiTurnStartedAt(OffsetDateTime aiTurnStartedAt) { this.aiTurnStartedAt = aiTurnStartedAt; }
    public OffsetDateTime getLastMessageAt() { return lastMessageAt; }
    public void setLastMessageAt(OffsetDateTime lastMessageAt) { this.lastMessageAt = lastMessageAt; }
    public OffsetDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(OffsetDateTime createdAt) { this.createdAt = createdAt; }
    public OffsetDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(OffsetDateTime updatedAt) { this.updatedAt = updatedAt; }
}
