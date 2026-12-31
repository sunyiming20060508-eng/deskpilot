package com.deskpilot.server.ai.controller;

import com.deskpilot.server.ai.service.InternalAiCallbackService;
import com.deskpilot.server.common.api.ApiResponse;
import com.deskpilot.server.security.InternalHmacAuthFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/internal/tickets")
public class InternalAiCallbackController {

    private final InternalAiCallbackService callbackService;

    public InternalAiCallbackController(InternalAiCallbackService callbackService) {
        this.callbackService = callbackService;
    }

    @GetMapping("/{ticketId}")
    public ApiResponse<InternalAiCallbackService.InternalTicketContext> getTicketContext(
            @PathVariable Long ticketId,
            HttpServletRequest request
    ) {
        Long tenantId = requireInternalTenantId(request);
        return ApiResponse.ok(callbackService.getTicketContext(tenantId, ticketId));
    }

    @PostMapping("/{ticketId}/ai-reply")
    public ApiResponse<InternalAiCallbackService.AiReplyResult> aiReply(
            @PathVariable Long ticketId,
            @Valid @RequestBody AiReplyRequest body,
            HttpServletRequest request
    ) {
        Long tenantId = requireInternalTenantId(request);
        return ApiResponse.ok(callbackService.handleAiReply(
                tenantId,
                ticketId,
                body.expectedEpoch(),
                body.expectedMsgSeq(),
                body.content(),
                body.citations(),
                body.traceId()
        ));
    }

    @PostMapping("/{ticketId}/ai-handoff")
    public ApiResponse<InternalAiCallbackService.AiHandoffResult> aiHandoff(
            @PathVariable Long ticketId,
            @Valid @RequestBody AiHandoffRequest body,
            HttpServletRequest request
    ) {
        Long tenantId = requireInternalTenantId(request);
        return ApiResponse.ok(callbackService.handleAiHandoff(
                tenantId,
                ticketId,
                body.expectedEpoch(),
                body.reason(),
                body.intent(),
                body.sentiment(),
                body.retrievedSummary(),
                body.knowledgeGap(),
                body.suggestedSkillGroupCode(),
                body.traceId()
        ));
    }

    private Long requireInternalTenantId(HttpServletRequest request) {
        Object attr = request.getAttribute(InternalHmacAuthFilter.ATTR_INTERNAL_TENANT_ID);
        if (attr instanceof Long tid) {
            return tid;
        }
        throw new IllegalStateException("Missing verified internal tenant id");
    }

    public record AiReplyRequest(
            @NotNull(message = "expectedEpoch 不能为空") Long expectedEpoch,
            @NotNull(message = "expectedMsgSeq 不能为空") Long expectedMsgSeq,
            @NotBlank(message = "回复内容不能为空") String content,
            List<Map<String, Object>> citations,
            String traceId
    ) {
    }

    public record AiHandoffRequest(
            @NotNull(message = "expectedEpoch 不能为空") Long expectedEpoch,
            String reason,
            String intent,
            String sentiment,
            String retrievedSummary,
            String knowledgeGap,
            String suggestedSkillGroupCode,
            String traceId
    ) {
    }
}
