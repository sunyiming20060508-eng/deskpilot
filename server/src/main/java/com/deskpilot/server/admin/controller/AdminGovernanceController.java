package com.deskpilot.server.admin.controller;

import com.deskpilot.server.admin.domain.EvalRunRecord;
import com.deskpilot.server.admin.service.AdminGovernanceService;
import com.deskpilot.server.admin.service.AdminReportingService;
import com.deskpilot.server.ai.client.AiEngineInternalClient;
import com.deskpilot.server.common.api.ApiResponse;
import com.deskpilot.server.tenant.domain.RoutingRule;
import com.deskpilot.server.tenant.domain.SlaPolicy;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/admin")
public class AdminGovernanceController {

    private final AdminGovernanceService governanceService;
    private final AdminReportingService reportingService;

    public AdminGovernanceController(
            AdminGovernanceService governanceService,
            AdminReportingService reportingService
    ) {
        this.governanceService = governanceService;
        this.reportingService = reportingService;
    }

    @GetMapping("/qa/audits")
    public ApiResponse<AdminGovernanceService.QaAuditPageResponse> listQaAudits(
            @RequestParam(defaultValue = "false") boolean redFlagOnly,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return ApiResponse.ok(governanceService.listQaAudits(redFlagOnly, page, size));
    }

    @GetMapping("/qa/unaudited")
    public ApiResponse<Map<String, Object>> listUnauditedClosedTickets(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return ApiResponse.ok(reportingService.listUnauditedClosedTickets(page, size));
    }

    @PostMapping("/qa/tickets/{ticketId}/trigger")
    public ApiResponse<AiEngineInternalClient.PostCloseResult> triggerTicketQa(@PathVariable Long ticketId) {
        return ApiResponse.ok(governanceService.triggerTicketQa(ticketId));
    }

    @GetMapping("/analytics/dashboard")
    public ApiResponse<AdminGovernanceService.DashboardAnalyticsResponse> getDashboardAnalytics() {
        return ApiResponse.ok(governanceService.getDashboardAnalytics());
    }

    @GetMapping("/analytics/report")
    public ApiResponse<Map<String, Object>> getAuditableReport(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime to,
            @RequestParam(required = false) Long skillGroupId,
            @RequestParam(required = false) Long assigneeId,
            @RequestParam(required = false) String detail,
            @RequestParam(defaultValue = "1") int page
    ) {
        return ApiResponse.ok(reportingService.getAuditableOperationsReport(
                from, to, skillGroupId, assigneeId, detail, page));
    }

    @GetMapping("/eval/runs")
    public ApiResponse<java.util.List<EvalRunRecord>> listEvalRuns(
            @RequestParam(defaultValue = "10") int limit
    ) {
        return ApiResponse.ok(governanceService.listEvalRuns(limit));
    }

    @PutMapping("/sla-policies/{id}")
    public ApiResponse<SlaPolicy> updateSlaPolicy(
            @PathVariable Long id,
            @RequestBody UpdateSlaPolicyRequest body
    ) {
        return ApiResponse.ok(governanceService.updateSlaPolicy(
                id,
                body.firstResponseMinutes(),
                body.resolveMinutes(),
                body.warnRatio(),
                body.active()
        ));
    }

    @PatchMapping("/routing-rules/{id}")
    public ApiResponse<RoutingRule> updateRoutingRule(
            @PathVariable Long id,
            @RequestBody UpdateRoutingRuleRequest body
    ) {
        return ApiResponse.ok(governanceService.updateRoutingRule(
                id,
                body.defaultPriority(),
                body.autoAiEnabled(),
                body.active()
        ));
    }

    public record UpdateSlaPolicyRequest(
            Integer firstResponseMinutes,
            Integer resolveMinutes,
            BigDecimal warnRatio,
            Boolean active
    ) {
    }

    public record UpdateRoutingRuleRequest(
            String defaultPriority,
            Boolean autoAiEnabled,
            Boolean active
    ) {
    }
}
