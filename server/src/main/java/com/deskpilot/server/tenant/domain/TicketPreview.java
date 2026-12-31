package com.deskpilot.server.tenant.domain;

import java.time.OffsetDateTime;

public class TicketPreview {
    private Long id;
    private String ticketNo;
    private String title;
    private String category;
    private String status;
    private String priority;
    private String ownerMode;
    private Long assignmentEpoch;
    private String customerName;
    private String assigneeName;
    private String skillGroupName;
    private OffsetDateTime lastMessageAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getTicketNo() { return ticketNo; }
    public void setTicketNo(String ticketNo) { this.ticketNo = ticketNo; }
    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }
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
    public String getCustomerName() { return customerName; }
    public void setCustomerName(String customerName) { this.customerName = customerName; }
    public String getAssigneeName() { return assigneeName; }
    public void setAssigneeName(String assigneeName) { this.assigneeName = assigneeName; }
    public String getSkillGroupName() { return skillGroupName; }
    public void setSkillGroupName(String skillGroupName) { this.skillGroupName = skillGroupName; }
    public OffsetDateTime getLastMessageAt() { return lastMessageAt; }
    public void setLastMessageAt(OffsetDateTime lastMessageAt) { this.lastMessageAt = lastMessageAt; }
}
