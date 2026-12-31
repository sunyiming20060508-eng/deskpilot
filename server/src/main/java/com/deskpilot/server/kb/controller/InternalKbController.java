package com.deskpilot.server.kb.controller;

import com.deskpilot.server.common.api.ApiResponse;
import com.deskpilot.server.kb.domain.KbFaqDraft;
import com.deskpilot.server.kb.service.AdminKbService;
import com.deskpilot.server.security.InternalHmacAuthFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;

@RestController
@RequestMapping("/api/v1/internal/kb")
public class InternalKbController {

    private final AdminKbService adminKbService;

    public InternalKbController(AdminKbService adminKbService) {
        this.adminKbService = adminKbService;
    }

    @PostMapping("/faq-drafts")
    public ApiResponse<KbFaqDraft> createOrUpdateFaqDraft(
            @Valid @RequestBody CreateFaqDraftRequest body,
            HttpServletRequest request
    ) {
        Long tenantId = requireInternalTenantId(request);
        KbFaqDraft saved = adminKbService.upsertFaqDraftFromInternal(
                tenantId,
                body.sourceTicketId(),
                body.title(),
                body.category(),
                body.question(),
                body.answer(),
                body.similarityScore(),
                body.status()
        );
        return ApiResponse.ok(saved);
    }

    private Long requireInternalTenantId(HttpServletRequest request) {
        Object attr = request.getAttribute(InternalHmacAuthFilter.ATTR_INTERNAL_TENANT_ID);
        if (attr instanceof Long tid) {
            return tid;
        }
        throw new IllegalStateException("Missing verified internal tenant id");
    }

    public record CreateFaqDraftRequest(
            @NotNull(message = "sourceTicketId 不能为空") Long sourceTicketId,
            @NotBlank(message = "标题不能为空") String title,
            String category,
            @NotBlank(message = "问题内容不能为空") String question,
            @NotBlank(message = "解答内容不能为空") String answer,
            BigDecimal similarityScore,
            String status
    ) {
    }
}
