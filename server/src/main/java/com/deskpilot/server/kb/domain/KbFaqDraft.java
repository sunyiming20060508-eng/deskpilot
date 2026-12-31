package com.deskpilot.server.kb.domain;

import java.math.BigDecimal;
import java.time.OffsetDateTime;

public class KbFaqDraft {
    private Long id;
    private Long tenantId;
    private Long sourceTicketId;
    private String sourceTicketNo;
    private String title;
    private String category;
    private String question;
    private String answer;
    private BigDecimal similarityScore;
    private String status;
    private Long reviewerId;
    private String reviewerName;
    private Long publishedDocId;
    private String publishedDocCode;
    private OffsetDateTime createdAt;
    private OffsetDateTime updatedAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public Long getSourceTicketId() { return sourceTicketId; }
    public void setSourceTicketId(Long sourceTicketId) { this.sourceTicketId = sourceTicketId; }
    public String getSourceTicketNo() { return sourceTicketNo; }
    public void setSourceTicketNo(String sourceTicketNo) { this.sourceTicketNo = sourceTicketNo; }
    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }
    public String getCategory() { return category; }
    public void setCategory(String category) { this.category = category; }
    public String getQuestion() { return question; }
    public void setQuestion(String question) { this.question = question; }
    public String getAnswer() { return answer; }
    public void setAnswer(String answer) { this.answer = answer; }
    public BigDecimal getSimilarityScore() { return similarityScore; }
    public void setSimilarityScore(BigDecimal similarityScore) { this.similarityScore = similarityScore; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public Long getReviewerId() { return reviewerId; }
    public void setReviewerId(Long reviewerId) { this.reviewerId = reviewerId; }
    public String getReviewerName() { return reviewerName; }
    public void setReviewerName(String reviewerName) { this.reviewerName = reviewerName; }
    public Long getPublishedDocId() { return publishedDocId; }
    public void setPublishedDocId(Long publishedDocId) { this.publishedDocId = publishedDocId; }
    public String getPublishedDocCode() { return publishedDocCode; }
    public void setPublishedDocCode(String publishedDocCode) { this.publishedDocCode = publishedDocCode; }
    public OffsetDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(OffsetDateTime createdAt) { this.createdAt = createdAt; }
    public OffsetDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(OffsetDateTime updatedAt) { this.updatedAt = updatedAt; }
}
