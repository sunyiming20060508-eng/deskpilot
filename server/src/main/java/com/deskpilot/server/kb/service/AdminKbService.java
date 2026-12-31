package com.deskpilot.server.kb.service;

import com.deskpilot.server.ai.client.AiEngineInternalClient;
import com.deskpilot.server.common.exception.BusinessException;
import com.deskpilot.server.common.exception.ErrorCode;
import com.deskpilot.server.common.util.SqlLikeEscaper;
import com.deskpilot.server.kb.domain.KbDocument;
import com.deskpilot.server.kb.domain.KbFaqDraft;
import com.deskpilot.server.kb.mapper.KbDocumentMapper;
import com.deskpilot.server.kb.mapper.KbFaqDraftMapper;
import com.deskpilot.server.outbox.service.OutboxService;
import com.deskpilot.server.realtime.TicketRealtimePublisher;
import com.deskpilot.server.security.TenantContext;
import com.deskpilot.server.security.TenantPrincipal;
import com.deskpilot.server.tenant.domain.Tenant;
import com.deskpilot.server.tenant.mapper.TenantMapper;
import com.deskpilot.server.ticket.domain.Ticket;
import com.deskpilot.server.ticket.mapper.TicketMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

@Service
public class AdminKbService {

    private static final Set<String> ALLOWED_DOC_STATUSES = Set.of("DRAFT", "PUBLISHED", "ARCHIVED");
    private static final Set<String> ALLOWED_INTERNAL_DRAFT_STATUSES = Set.of("PENDING_REVIEW", "DUPLICATE_SKIPPED");

    private final KbDocumentMapper kbDocumentMapper;
    private final KbFaqDraftMapper faqDraftMapper;
    private final TicketMapper ticketMapper;
    private final TenantMapper tenantMapper;
    private final OutboxService outboxService;
    private final AiEngineInternalClient aiEngineClient;
    private final TicketRealtimePublisher realtimePublisher;
    private final TransactionTemplate transactionTemplate;
    private final ObjectMapper objectMapper;

    public AdminKbService(
            KbDocumentMapper kbDocumentMapper,
            KbFaqDraftMapper faqDraftMapper,
            TicketMapper ticketMapper,
            TenantMapper tenantMapper,
            OutboxService outboxService,
            AiEngineInternalClient aiEngineClient,
            TicketRealtimePublisher realtimePublisher,
            TransactionTemplate transactionTemplate,
            ObjectMapper objectMapper
    ) {
        this.kbDocumentMapper = kbDocumentMapper;
        this.faqDraftMapper = faqDraftMapper;
        this.ticketMapper = ticketMapper;
        this.tenantMapper = tenantMapper;
        this.outboxService = outboxService;
        this.aiEngineClient = aiEngineClient;
        this.realtimePublisher = realtimePublisher;
        this.transactionTemplate = transactionTemplate;
        this.objectMapper = objectMapper;
    }

    @Transactional
    public KbFaqDraft upsertFaqDraftFromInternal(
            Long tenantId,
            Long sourceTicketId,
            String title,
            String category,
            String question,
            String answer,
            BigDecimal similarityScore,
            String status
    ) {
        if (sourceTicketId == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "sourceTicketId 不能为空");
        }
        Ticket ticket = ticketMapper.findByTenantAndId(tenantId, sourceTicketId);
        if (ticket == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "来源工单不存在或不属于当前租户");
        }

        String normalizedStatus = status == null ? "PENDING_REVIEW" : status.trim().toUpperCase(Locale.ROOT);
        if (!ALLOWED_INTERNAL_DRAFT_STATUSES.contains(normalizedStatus)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "非法草案状态，仅允许 PENDING_REVIEW 或 DUPLICATE_SKIPPED");
        }

        BigDecimal sim = similarityScore == null
                ? BigDecimal.ZERO.setScale(4, RoundingMode.HALF_UP)
                : similarityScore.setScale(4, RoundingMode.HALF_UP);

        String cleanCategory = (category == null || category.isBlank())
                ? ticket.getCategory()
                : category.trim().toUpperCase(Locale.ROOT);

        KbFaqDraft existing = faqDraftMapper.findByTenantAndSourceTicket(tenantId, sourceTicketId);
        Long draftId;
        if (existing != null) {
            if ("APPROVED".equals(existing.getStatus()) || "REJECTED".equals(existing.getStatus())) {
                return faqDraftMapper.findByTenantAndId(tenantId, existing.getId());
            }
            faqDraftMapper.updateFromCallback(
                    tenantId,
                    existing.getId(),
                    title.trim(),
                    cleanCategory,
                    question.trim(),
                    answer.trim(),
                    sim,
                    normalizedStatus
            );
            draftId = existing.getId();
        } else {
            KbFaqDraft draft = new KbFaqDraft();
            draft.setTenantId(tenantId);
            draft.setSourceTicketId(sourceTicketId);
            draft.setTitle(title.trim());
            draft.setCategory(cleanCategory);
            draft.setQuestion(question.trim());
            draft.setAnswer(answer.trim());
            draft.setSimilarityScore(sim);
            draft.setStatus(normalizedStatus);
            faqDraftMapper.insert(draft);
            draftId = draft.getId();
        }

        KbFaqDraft saved = faqDraftMapper.findByTenantAndId(tenantId, draftId);
        if (existing == null && "PENDING_REVIEW".equals(saved.getStatus())) {
            Map<String, Object> extra = new LinkedHashMap<>();
            extra.put("draftId", saved.getId());
            extra.put("sourceTicketId", saved.getSourceTicketId());
            extra.put("sourceTicketNo", saved.getSourceTicketNo());
            extra.put("title", saved.getTitle());
            extra.put("similarityScore", saved.getSimilarityScore());
            realtimePublisher.publishQueueEvent(tenantId, "FAQ_DRAFT_CREATED", extra);
        }
        return saved;
    }

    public AdminKbDocPage listDocuments(
            String category,
            String keyword,
            String status,
            String sourceType,
            int page,
            int size
    ) {
        Long tenantId = TenantContext.requireTenantId();
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(size, 1), 100);
        int offset = (safePage - 1) * safeSize;

        String escapedKeyword = SqlLikeEscaper.escape(keyword);
        List<KbDocument> items = kbDocumentMapper.searchAdmin(
                tenantId, blankToNull(category), escapedKeyword,
                blankToNull(status), blankToNull(sourceType), safeSize, offset
        );
        long total = kbDocumentMapper.countAdmin(
                tenantId, blankToNull(category), escapedKeyword,
                blankToNull(status), blankToNull(sourceType)
        );
        List<String> categories = kbDocumentMapper.listCategories(tenantId);
        return new AdminKbDocPage(items, total, safePage, safeSize, categories);
    }

    public KbDocMutationResult createDocument(
            String docCode,
            String title,
            String category,
            String summary,
            String content,
            List<String> tags,
            String status
    ) {
        TenantPrincipal principal = TenantContext.require();
        Long tenantId = principal.tenantId();
        String normalizedStatus = (status == null || status.isBlank())
                ? "PUBLISHED"
                : status.trim().toUpperCase(Locale.ROOT);
        if (!ALLOWED_DOC_STATUSES.contains(normalizedStatus)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "非法文档状态，允许值: DRAFT/PUBLISHED/ARCHIVED");
        }

        KbDocument saved = transactionTemplate.execute(tx -> {
            String code = (docCode == null || docCode.isBlank())
                    ? generateUniqueDocCode(tenantId, "KB")
                    : docCode.trim().toUpperCase(Locale.ROOT);
            if (kbDocumentMapper.countByTenantAndDocCode(tenantId, code) > 0) {
                throw new BusinessException(ErrorCode.CONFLICT, "文档编码在本租户内已存在: " + code);
            }

            KbDocument doc = new KbDocument();
            doc.setTenantId(tenantId);
            doc.setDocCode(code);
            doc.setTitle(title.trim());
            doc.setCategory(category.trim().toUpperCase(Locale.ROOT));
            doc.setSummary(summary == null ? "" : summary.trim());
            doc.setContent(content.trim());
            doc.setTagsJson(toTagsJson(tags));
            doc.setStatus(normalizedStatus);
            doc.setVersion(1);
            doc.setSourceType("MANUAL");
            doc.setCreatedBy(principal.userId());
            kbDocumentMapper.insert(doc);
            KbDocument created = kbDocumentMapper.findByTenantAndId(tenantId, doc.getId());
            outboxService.appendEvent(tenantId, "KB_DOCUMENT", created.getId(), "KB_DOCUMENT_CHANGED", Map.of(
                    "docId", created.getId(),
                    "version", created.getVersion(),
                    "status", created.getStatus()
            ));
            return created;
        });

        AiEngineInternalClient.KbSyncResult sync = aiEngineClient.syncKbDocument(tenantId, saved.getId());
        return new KbDocMutationResult(saved, sync.synced(), sync.message());
    }

    public KbDocMutationResult updateDocument(
            Long docId,
            String title,
            String category,
            String summary,
            String content,
            List<String> tags
    ) {
        Long tenantId = TenantContext.requireTenantId();
        KbDocument updated = transactionTemplate.execute(tx -> {
            KbDocument existing = kbDocumentMapper.findByTenantAndId(tenantId, docId);
            if (existing == null) {
                throw new BusinessException(ErrorCode.NOT_FOUND, "知识库文档不存在或不属于当前租户");
            }
            existing.setTitle(title.trim());
            existing.setCategory(category.trim().toUpperCase(Locale.ROOT));
            existing.setSummary(summary == null ? "" : summary.trim());
            existing.setContent(content.trim());
            existing.setTagsJson(toTagsJson(tags));
            kbDocumentMapper.updateContent(existing);
            KbDocument refreshed = kbDocumentMapper.findByTenantAndId(tenantId, docId);
            outboxService.appendEvent(tenantId, "KB_DOCUMENT", refreshed.getId(), "KB_DOCUMENT_CHANGED", Map.of(
                    "docId", refreshed.getId(),
                    "version", refreshed.getVersion(),
                    "status", refreshed.getStatus()
            ));
            return refreshed;
        });

        AiEngineInternalClient.KbSyncResult sync = aiEngineClient.syncKbDocument(tenantId, updated.getId());
        return new KbDocMutationResult(updated, sync.synced(), sync.message());
    }

    public KbDocMutationResult updateDocumentStatus(Long docId, String status) {
        Long tenantId = TenantContext.requireTenantId();
        String normalized = status == null ? "" : status.trim().toUpperCase(Locale.ROOT);
        if (!ALLOWED_DOC_STATUSES.contains(normalized)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "非法文档状态，允许值: DRAFT/PUBLISHED/ARCHIVED");
        }

        KbDocument updated = transactionTemplate.execute(tx -> {
            KbDocument existing = kbDocumentMapper.findByTenantAndId(tenantId, docId);
            if (existing == null) {
                throw new BusinessException(ErrorCode.NOT_FOUND, "知识库文档不存在或不属于当前租户");
            }
            kbDocumentMapper.updateStatus(tenantId, docId, normalized);
            KbDocument refreshed = kbDocumentMapper.findByTenantAndId(tenantId, docId);
            outboxService.appendEvent(tenantId, "KB_DOCUMENT", refreshed.getId(), "KB_DOCUMENT_CHANGED", Map.of(
                    "docId", refreshed.getId(),
                    "version", refreshed.getVersion(),
                    "status", refreshed.getStatus()
            ));
            return refreshed;
        });

        AiEngineInternalClient.KbSyncResult sync = aiEngineClient.syncKbDocument(tenantId, updated.getId());
        return new KbDocMutationResult(updated, sync.synced(), sync.message());
    }

    public AiEngineInternalClient.KbSyncResult syncTenantKb() {
        Long tenantId = TenantContext.requireTenantId();
        return aiEngineClient.syncKbDocument(tenantId, null);
    }

    public List<KbFaqDraft> listFaqDrafts(String status) {
        Long tenantId = TenantContext.requireTenantId();
        return faqDraftMapper.findByTenant(tenantId, blankToNull(status));
    }

    public ApproveFaqDraftResult approveFaqDraft(
            Long draftId,
            String titleOverride,
            String categoryOverride,
            String answerOverride
    ) {
        TenantPrincipal principal = TenantContext.require();
        Long tenantId = principal.tenantId();

        // Commit DB transaction first so Python indexer can immediately read the newly published kb_document
        ApproveTxOutput txOut = transactionTemplate.execute(tx -> {
            Long locked = faqDraftMapper.lockByTenantAndId(tenantId, draftId);
            if (locked == null) {
                throw new BusinessException(ErrorCode.NOT_FOUND, "FAQ 草案不存在或不属于当前租户");
            }
            KbFaqDraft draft = faqDraftMapper.findByTenantAndId(tenantId, draftId);
            if (!"PENDING_REVIEW".equals(draft.getStatus())) {
                throw new BusinessException(ErrorCode.CONFLICT, "仅 PENDING_REVIEW 状态的草案允许批准发布，当前状态: " + draft.getStatus());
            }

            String finalTitle = (titleOverride != null && !titleOverride.isBlank()) ? titleOverride.trim() : draft.getTitle();
            String finalCategory = (categoryOverride != null && !categoryOverride.isBlank())
                    ? categoryOverride.trim().toUpperCase(Locale.ROOT)
                    : draft.getCategory();
            String finalAnswer = (answerOverride != null && !answerOverride.isBlank()) ? answerOverride.trim() : draft.getAnswer();

            String docCode = generateUniqueDocCode(tenantId, "FAQ");
            String summary = draft.getQuestion().length() > 160
                    ? draft.getQuestion().substring(0, 160) + "..."
                    : draft.getQuestion();
            String fullContent = "【常见问题】\n" + draft.getQuestion() + "\n\n【标准解答】\n" + finalAnswer;

            KbDocument doc = new KbDocument();
            doc.setTenantId(tenantId);
            doc.setDocCode(docCode);
            doc.setTitle(finalTitle);
            doc.setCategory(finalCategory);
            doc.setSummary(summary);
            doc.setContent(fullContent);
            doc.setTagsJson(toTagsJson(List.of("FAQ_MINED", finalCategory)));
            doc.setStatus("PUBLISHED");
            doc.setVersion(1);
            doc.setSourceType("FAQ_MINED");
            doc.setCreatedBy(principal.userId());
            kbDocumentMapper.insert(doc);

            faqDraftMapper.markApproved(
                    tenantId, draftId, finalTitle, finalCategory, finalAnswer, principal.userId(), doc.getId()
            );

            KbFaqDraft updatedDraft = faqDraftMapper.findByTenantAndId(tenantId, draftId);
            KbDocument publishedDoc = kbDocumentMapper.findByTenantAndId(tenantId, doc.getId());
            outboxService.appendEvent(tenantId, "KB_DOCUMENT", publishedDoc.getId(), "KB_DOCUMENT_CHANGED", Map.of(
                    "docId", publishedDoc.getId(),
                    "version", publishedDoc.getVersion(),
                    "status", publishedDoc.getStatus()
            ));
            return new ApproveTxOutput(updatedDraft, publishedDoc);
        });

        AiEngineInternalClient.KbSyncResult sync = aiEngineClient.syncKbDocument(tenantId, txOut.publishedDoc().getId());
        return new ApproveFaqDraftResult(
                txOut.draft(),
                txOut.publishedDoc(),
                sync.synced(),
                sync.message()
        );
    }

    @Transactional
    public KbFaqDraft rejectFaqDraft(Long draftId) {
        TenantPrincipal principal = TenantContext.require();
        Long tenantId = principal.tenantId();
        Long locked = faqDraftMapper.lockByTenantAndId(tenantId, draftId);
        if (locked == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "FAQ 草案不存在或不属于当前租户");
        }
        KbFaqDraft draft = faqDraftMapper.findByTenantAndId(tenantId, draftId);
        if (!"PENDING_REVIEW".equals(draft.getStatus())) {
            throw new BusinessException(ErrorCode.CONFLICT, "仅 PENDING_REVIEW 状态的草案允许驳回，当前状态: " + draft.getStatus());
        }
        faqDraftMapper.markRejected(tenantId, draftId, principal.userId());
        return faqDraftMapper.findByTenantAndId(tenantId, draftId);
    }

    private String generateUniqueDocCode(Long tenantId, String middleSegment) {
        Tenant tenant = tenantMapper.findById(tenantId);
        String tenantPrefix = "KB";
        if (tenant != null && tenant.getTenantCode() != null) {
            String tc = tenant.getTenantCode().trim().toLowerCase(Locale.ROOT);
            if ("yunfan".equals(tc)) {
                tenantPrefix = "YF";
            } else if ("xinghe".equals(tc)) {
                tenantPrefix = "XH";
            } else {
                tenantPrefix = tc.substring(0, Math.min(2, tc.length())).toUpperCase(Locale.ROOT);
            }
        }
        String prefix = tenantPrefix + "-" + middleSegment + "-";
        for (int attempt = 0; attempt < 5; attempt++) {
            long seq = kbDocumentMapper.nextDocCodeSeq();
            String candidate = String.format("%s%04d", prefix, seq);
            if (kbDocumentMapper.countByTenantAndDocCode(tenantId, candidate) == 0) {
                return candidate;
            }
        }
        return prefix + kbDocumentMapper.nextDocCodeSeq();
    }

    private String toTagsJson(List<String> tags) {
        if (tags == null || tags.isEmpty()) {
            return "[]";
        }
        try {
            List<String> cleaned = tags.stream()
                    .filter(t -> t != null && !t.isBlank())
                    .map(String::trim)
                    .distinct()
                    .toList();
            return objectMapper.writeValueAsString(cleaned);
        } catch (JsonProcessingException ex) {
            return "[]";
        }
    }

    private String blankToNull(String value) {
        return (value == null || value.isBlank()) ? null : value.trim();
    }

    private record ApproveTxOutput(KbFaqDraft draft, KbDocument publishedDoc) {
    }

    public record AdminKbDocPage(
            List<KbDocument> items,
            long total,
            int page,
            int size,
            List<String> categories
    ) {
    }

    public record KbDocMutationResult(
            KbDocument document,
            boolean vectorSynced,
            String syncMessage
    ) {
    }

    public record ApproveFaqDraftResult(
            KbFaqDraft draft,
            KbDocument publishedDoc,
            boolean vectorSynced,
            String syncMessage
    ) {
    }
}
