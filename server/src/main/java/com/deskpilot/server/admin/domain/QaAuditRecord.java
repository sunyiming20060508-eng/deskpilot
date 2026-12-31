package com.deskpilot.server.admin.domain;

import java.math.BigDecimal;
import java.time.OffsetDateTime;

public class QaAuditRecord {
    private Long id;
    private Long tenantId;
    private Long ticketId;
    private String ticketNo;
    private String ticketTitle;
    private String ticketCategory;
    private String assigneeName;
    private Integer csatScore;
    private Boolean slaBreached;
    private Integer accuracyScore;
    private Integer politenessScore;
    private Integer complianceScore;
    private Integer resolutionScore;
    private BigDecimal overallScore;
    private Boolean redFlag;
    private String redFlagReason;
    private String summary;
    private String suggestionsJson;
    private OffsetDateTime createdAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public Long getTicketId() { return ticketId; }
    public void setTicketId(Long ticketId) { this.ticketId = ticketId; }
    public String getTicketNo() { return ticketNo; }
    public void setTicketNo(String ticketNo) { this.ticketNo = ticketNo; }
    public String getTicketTitle() { return ticketTitle; }
    public void setTicketTitle(String ticketTitle) { this.ticketTitle = ticketTitle; }
    public String getTicketCategory() { return ticketCategory; }
    public void setTicketCategory(String ticketCategory) { this.ticketCategory = ticketCategory; }
    public String getAssigneeName() { return assigneeName; }
    public void setAssigneeName(String assigneeName) { this.assigneeName = assigneeName; }
    public Integer getCsatScore() { return csatScore; }
    public void setCsatScore(Integer csatScore) { this.csatScore = csatScore; }
    public Boolean getSlaBreached() { return slaBreached; }
    public void setSlaBreached(Boolean slaBreached) { this.slaBreached = slaBreached; }
    public Integer getAccuracyScore() { return accuracyScore; }
    public void setAccuracyScore(Integer accuracyScore) { this.accuracyScore = accuracyScore; }
    public Integer getPolitenessScore() { return politenessScore; }
    public void setPolitenessScore(Integer politenessScore) { this.politenessScore = politenessScore; }
    public Integer getComplianceScore() { return complianceScore; }
    public void setComplianceScore(Integer complianceScore) { this.complianceScore = complianceScore; }
    public Integer getResolutionScore() { return resolutionScore; }
    public void setResolutionScore(Integer resolutionScore) { this.resolutionScore = resolutionScore; }
    public BigDecimal getOverallScore() { return overallScore; }
    public void setOverallScore(BigDecimal overallScore) { this.overallScore = overallScore; }
    public Boolean getRedFlag() { return redFlag; }
    public void setRedFlag(Boolean redFlag) { this.redFlag = redFlag; }
    public String getRedFlagReason() { return redFlagReason; }
    public void setRedFlagReason(String redFlagReason) { this.redFlagReason = redFlagReason; }
    public String getSummary() { return summary; }
    public void setSummary(String summary) { this.summary = summary; }
    public String getSuggestionsJson() { return suggestionsJson; }
    public void setSuggestionsJson(String suggestionsJson) { this.suggestionsJson = suggestionsJson; }
    public OffsetDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(OffsetDateTime createdAt) { this.createdAt = createdAt; }
}
