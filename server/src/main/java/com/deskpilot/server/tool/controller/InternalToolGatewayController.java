package com.deskpilot.server.tool.controller;

import com.deskpilot.server.common.api.ApiResponse;
import com.deskpilot.server.security.InternalHmacAuthFilter;
import com.deskpilot.server.tool.domain.ToolApprovalRequest;
import com.deskpilot.server.tool.service.ToolGatewayService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/v1/internal")
public class InternalToolGatewayController {

    private final ToolGatewayService toolGatewayService;

    public InternalToolGatewayController(ToolGatewayService toolGatewayService) {
        this.toolGatewayService = toolGatewayService;
    }

    @PostMapping("/tools/execute")
    public ApiResponse<ToolGatewayService.ToolExecutionResponse> executeTool(
            @Valid @RequestBody ExecuteToolRequest body,
            HttpServletRequest request
    ) {
        Long tenantId = requireInternalTenantId(request);
        ToolGatewayService.ToolExecutionResponse result = toolGatewayService.executeTool(
                tenantId,
                new ToolGatewayService.ExecuteToolCommand(
                        body.ticketId(),
                        body.toolName(),
                        body.args(),
                        body.approvalRequestId(),
                        body.approvalToken(),
                        body.idempotencyKey()
                )
        );
        return ApiResponse.ok(result);
    }

    @PostMapping("/approvals")
    public ApiResponse<ToolApprovalRequest> createApproval(
            @Valid @RequestBody CreateApprovalRequest body,
            HttpServletRequest request
    ) {
        Long tenantId = requireInternalTenantId(request);
        ToolApprovalRequest saved = toolGatewayService.createApprovalRequest(
                tenantId,
                new ToolGatewayService.CreateApprovalCommand(
                        body.ticketId(),
                        body.threadId(),
                        body.toolName(),
                        body.args(),
                        body.idempotencyKey(),
                        body.summary()
                )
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

    public record ExecuteToolRequest(
            @NotNull(message = "ticketId 不能为空") Long ticketId,
            @NotBlank(message = "toolName 不能为空") String toolName,
            Map<String, Object> args,
            Long approvalRequestId,
            String approvalToken,
            String idempotencyKey
    ) {
    }

    public record CreateApprovalRequest(
            @NotNull(message = "ticketId 不能为空") Long ticketId,
            @NotBlank(message = "threadId 不能为空") String threadId,
            @NotBlank(message = "toolName 不能为空") String toolName,
            Map<String, Object> args,
            @NotBlank(message = "idempotencyKey 不能为空") String idempotencyKey,
            String summary
    ) {
    }
}
