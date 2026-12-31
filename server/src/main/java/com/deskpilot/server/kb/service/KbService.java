package com.deskpilot.server.kb.service;

import com.deskpilot.server.common.exception.BusinessException;
import com.deskpilot.server.common.exception.ErrorCode;
import com.deskpilot.server.common.util.SqlLikeEscaper;
import com.deskpilot.server.kb.domain.KbDocument;
import com.deskpilot.server.kb.mapper.KbDocumentMapper;
import com.deskpilot.server.security.TenantContext;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class KbService {

    private final KbDocumentMapper kbDocumentMapper;

    public KbService(KbDocumentMapper kbDocumentMapper) {
        this.kbDocumentMapper = kbDocumentMapper;
    }

    public KbArticlePageResponse listPublishedArticles(String category, String keyword, int page, int size) {
        Long tenantId = TenantContext.requireTenantId();
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(size, 1), 100);
        int offset = (safePage - 1) * safeSize;

        String cleanCategory = (category == null || category.isBlank()) ? null : category.trim();
        String cleanKeyword = SqlLikeEscaper.escape(keyword);

        List<KbDocument> items = kbDocumentMapper.searchPublished(tenantId, cleanCategory, cleanKeyword, safeSize, offset);
        long total = kbDocumentMapper.countPublished(tenantId, cleanCategory, cleanKeyword);
        List<String> categories = kbDocumentMapper.listCategories(tenantId);

        return new KbArticlePageResponse(items, total, safePage, safeSize, categories);
    }

    public KbDocument getPublishedArticle(Long docId) {
        Long tenantId = TenantContext.requireTenantId();
        KbDocument doc = kbDocumentMapper.findPublishedById(tenantId, docId);
        if (doc == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "知识库文档不存在或不属于当前租户");
        }
        return doc;
    }

    public record KbArticlePageResponse(
            List<KbDocument> items,
            long total,
            int page,
            int size,
            List<String> categories
    ) {
    }
}
