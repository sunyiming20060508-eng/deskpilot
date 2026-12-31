package com.deskpilot.server.tool.controller;

import com.deskpilot.server.admin.service.AdminReportingService;
import com.deskpilot.server.common.api.ApiResponse;
import com.deskpilot.server.tool.domain.ToolApprovalRequest;
import com.deskpilot.server.tool.service.ApprovalWorkflowService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/agent/approvals")
public class AgentApprovalController {

    private final ApprovalWorkflowService approvalWorkflowService;
    private final AdminReportingService reportingService;

    public AgentApprovalController(
            ApprovalWorkflowService approvalWorkflowService,
            AdminReportingService reportingService
    ) {
        this.approvalWorkflowService = approvalWorkflowService;
        this.reportingService = reportingService;
    }

    @GetMapping
    public ApiResponse<List<ToolApprovalRequest>> listApprovals(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) Long ticketId
    ) {
        return ApiResponse.ok(approvalWorkflowService.listApprovals(status, ticketId));
    }

    @GetMapping("/page")
    public ApiResponse<Map<String, Object>> listApprovalsPaged(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) Long ticketId,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return ApiResponse.ok(reportingService.listApprovalsPaged(status, ticketId, page, size));
    }

    @PostMapping("/{id}/approve")
    @PreAuthorize("hasAnyRole('SUPERVISOR', 'ADMIN')")
    public ApiResponse<ApprovalWorkflowService.ApprovalDecisionResponse> approve(
            @PathVariable Long id,
            @RequestBody(required = false) ReviewRequest body
    ) {
        String comment = body == null ? "" : body.comment();
        return ApiResponse.ok(approvalWorkflowService.approve(id, comment));
    }

    @PostMapping("/{id}/reject")
    @PreAuthorize("hasAnyRole('SUPERVISOR', 'ADMIN')")
    public ApiResponse<ApprovalWorkflowService.ApprovalDecisionResponse> reject(
            @PathVariable Long id,
            @RequestBody(required = false) ReviewRequest body
    ) {
        String comment = body == null ? "" : body.comment();
        return ApiResponse.ok(approvalWorkflowService.reject(id, comment));
    }

    @PostMapping("/{id}/retry-resume")
    @PreAuthorize("hasAnyRole('SUPERVISOR', 'ADMIN')")
    public ApiResponse<ApprovalWorkflowService.ApprovalDecisionResponse> retryResume(
            @PathVariable Long id
    ) {
        return ApiResponse.ok(approvalWorkflowService.retryResume(id));
    }

    public record ReviewRequest(String comment) {
    }
}
