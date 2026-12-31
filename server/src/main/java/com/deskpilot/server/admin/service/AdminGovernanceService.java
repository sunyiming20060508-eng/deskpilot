package com.deskpilot.server.admin.service;

import com.deskpilot.server.admin.domain.EvalRunRecord;
import com.deskpilot.server.admin.domain.QaAuditRecord;
import com.deskpilot.server.admin.mapper.AdminAnalyticsMapper;
import com.deskpilot.server.ai.client.AiEngineInternalClient;
import com.deskpilot.server.common.exception.BusinessException;
import com.deskpilot.server.common.exception.ErrorCode;
import com.deskpilot.server.security.TenantContext;
import com.deskpilot.server.tenant.domain.RoutingRule;
import com.deskpilot.server.tenant.domain.SlaPolicy;
import com.deskpilot.server.ticket.domain.Ticket;
import com.deskpilot.server.ticket.mapper.TicketMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

@Service
public class AdminGovernanceService {

    private static final Set<String> ALLOWED_PRIORITIES = Set.of("P0", "P1", "P2", "P3");

    private final AdminAnalyticsMapper analyticsMapper;
    private final TicketMapper ticketMapper;
    private final JdbcTemplate jdbc;
    private final AdminReportingService reporting;
    private final AiEngineInternalClient aiEngineClient;

    public AdminGovernanceService(
            AdminAnalyticsMapper analyticsMapper,
            TicketMapper ticketMapper,
            AiEngineInternalClient aiEngineClient,
            JdbcTemplate jdbc,
            AdminReportingService reporting
    ) {
        this.reporting = reporting;
        this.jdbc = jdbc;
        this.analyticsMapper = analyticsMapper;
        this.ticketMapper = ticketMapper;
        this.aiEngineClient = aiEngineClient;
    }

    public QaAuditPageResponse listQaAudits(boolean redFlagOnly, int page, int size) {
        Long tenantId = TenantContext.requireTenantId();
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(size, 1), 100);
        int offset = (safePage - 1) * safeSize;

        List<QaAuditRecord> items = analyticsMapper.findQaAudits(tenantId, redFlagOnly, safeSize, offset);
        long total = analyticsMapper.countQaAudits(tenantId, redFlagOnly);
        Map<String, Object> summaryRow = analyticsMapper.summarizeQaAudits(tenantId);

        QaAuditSummary summary = new QaAuditSummary(
                toLong(summaryRow, "total_audited"),
                toDouble(summaryRow, "avg_score"),
                toLong(summaryRow, "red_flag_count")
        );
        return new QaAuditPageResponse(items, total, safePage, safeSize, summary);
    }

    public AiEngineInternalClient.PostCloseResult triggerTicketQa(Long ticketId) {
        Long tenantId = TenantContext.requireTenantId();
        Ticket ticket = ticketMapper.findByTenantAndId(tenantId, ticketId);
        if (ticket == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "工单不存在或不属于当前租户");
        }
        if (!"CLOSED".equals(ticket.getStatus()) && !"RESOLVED".equals(ticket.getStatus())) {
            throw new BusinessException(ErrorCode.CONFLICT, "仅已解决或已关闭工单允许触发 AI 质检");
        }
        UUID runId = UUID.randomUUID();
        var result = aiEngineClient.triggerPostClose(tenantId, ticketId, runId);
        if (!result.triggered()) {
            // The engine owns accepted runs, even if HTTP timed out after dispatch.
            jdbc.update("""
                    INSERT INTO ai_qa_run(run_id, tenant_id, ticket_id, source, status, finished_at)
                    SELECT ?, ?, ?, 'MANUAL', 'FAILED', now()
                    WHERE NOT EXISTS (SELECT 1 FROM ai_qa_run WHERE tenant_id=? AND ticket_id=? AND status='RUNNING')
                    ON CONFLICT DO NOTHING
                    """, runId, tenantId, ticketId, tenantId, ticketId);
        }
        return result;
    }

    public DashboardAnalyticsResponse getDashboardAnalytics() {
        Long tenantId = TenantContext.requireTenantId();

        Map<String, Object> ticketRow = reporting.dashboardTotals(tenantId);
        Map<String, Object> qaRow = analyticsMapper.summarizeQaAudits(tenantId);

        long totalTickets = toLong(ticketRow, "total_tickets");
        long openTickets = toLong(ticketRow, "open_tickets");
        long closedTickets = toLong(ticketRow, "closed_tickets");
        long completedTickets = toLong(ticketRow, "completed_tickets");
        long aiAutoResolvedCount = toLong(ticketRow, "ai_auto_resolved_count");
        long slaCompliantCount = toLong(ticketRow, "sla_compliant_count");

        long eligible = toLong(ticketRow, "sla_eligible_count");
        Double aiAutoResolutionRate = completedTickets > 0
                ? round2((aiAutoResolvedCount * 100.0) / completedTickets)
                : null;
        Double slaComplianceRate = eligible > 0
                ? round2((slaCompliantCount * 100.0) / eligible)
                : null;

        DashboardKpis kpis = new DashboardKpis(
                totalTickets,
                openTickets,
                closedTickets,
                aiAutoResolvedCount,
                aiAutoResolutionRate,
                slaComplianceRate,
                slaCompliantCount,
                eligible,
                toDouble(ticketRow, "avg_csat"),
                toLong(qaRow, "total_audited"),
                toDouble(qaRow, "avg_score"),
                toLong(qaRow, "red_flag_count"),
                analyticsMapper.countPendingFaqDrafts(tenantId),
                analyticsMapper.countPendingApprovals(tenantId),
                analyticsMapper.countMinedKbDocs(tenantId)
        );

        List<CategoryCount> ticketsByCategory = analyticsMapper.countTicketsByCategory(tenantId).stream()
                .map(r -> new CategoryCount(String.valueOf(r.get("category")), toLong(r, "cnt")))
                .toList();

        List<StatusCount> ticketsByStatus = analyticsMapper.countTicketsByStatus(tenantId).stream()
                .map(r -> new StatusCount(String.valueOf(r.get("status")), toLong(r, "cnt")))
                .toList();

        List<PriorityCount> ticketsByPriority = analyticsMapper.countTicketsByPriority(tenantId).stream()
                .map(r -> new PriorityCount(String.valueOf(r.get("priority")), toLong(r, "cnt")))
                .toList();

        QaDimensionAverages qaDimensionAverages = new QaDimensionAverages(
                toDouble(qaRow, "avg_accuracy"),
                toDouble(qaRow, "avg_politeness"),
                toDouble(qaRow, "avg_compliance"),
                toDouble(qaRow, "avg_resolution"),
                toDouble(qaRow, "avg_score")
        );

        List<AgentLeaderboardRow> agentLeaderboard = analyticsMapper.findAgentLeaderboard(tenantId).stream()
                .map(r -> new AgentLeaderboardRow(
                        toLong(r, "user_id"),
                        String.valueOf(r.get("display_name")),
                        String.valueOf(r.get("role")),
                        toLong(r, "handled_count"),
                        toLong(r, "resolved_count"),
                        toDouble(r, "avg_csat"),
                        toDouble(r, "avg_qa_score")
                ))
                .toList();

        List<KbSourceStat> kbSourceStats = analyticsMapper.countKbBySourceType(tenantId).stream()
                .map(r -> new KbSourceStat(String.valueOf(r.get("source_type")), toLong(r, "cnt")))
                .toList();

        return new DashboardAnalyticsResponse(
                kpis,
                ticketsByCategory,
                ticketsByStatus,
                ticketsByPriority,
                qaDimensionAverages,
                agentLeaderboard,
                kbSourceStats
        );
    }

    @Transactional
    public SlaPolicy updateSlaPolicy(
            Long policyId,
            Integer firstResponseMinutes,
            Integer resolveMinutes,
            BigDecimal warnRatio,
            Boolean active
    ) {
        Long tenantId = TenantContext.requireTenantId();
        SlaPolicy existing = analyticsMapper.findSlaPolicyByTenantAndId(tenantId, policyId);
        if (existing == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "SLA 策略不存在或不属于当前租户");
        }
        int frt = firstResponseMinutes != null ? firstResponseMinutes : existing.getFirstResponseMinutes();
        int ttr = resolveMinutes != null ? resolveMinutes : existing.getResolveMinutes();
        BigDecimal ratio = warnRatio != null ? warnRatio : existing.getWarnRatio();
        boolean isActive = active != null ? active : Boolean.TRUE.equals(existing.getActive());

        if (frt <= 0 || ttr <= 0) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "首次响应与解决时限必须为正整数");
        }
        if (ttr < frt) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "解决时限(TTR)不能小于首次响应时限(FRT)");
        }
        if (ratio == null || ratio.compareTo(new BigDecimal("0.10")) < 0 || ratio.compareTo(new BigDecimal("0.99")) > 0) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "预警水位 warnRatio 必须在 0.10 到 0.99 之间");
        }

        analyticsMapper.updateSlaPolicy(tenantId, policyId, frt, ttr, ratio.setScale(2, RoundingMode.HALF_UP), isActive);
        return analyticsMapper.findSlaPolicyByTenantAndId(tenantId, policyId);
    }

    @Transactional
    public RoutingRule updateRoutingRule(
            Long ruleId,
            String defaultPriority,
            Boolean autoAiEnabled,
            Boolean active
    ) {
        Long tenantId = TenantContext.requireTenantId();
        RoutingRule existing = analyticsMapper.findRoutingRuleByTenantAndId(tenantId, ruleId);
        if (existing == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "路由规则不存在或不属于当前租户");
        }

        String nextPriority = (defaultPriority == null || defaultPriority.isBlank())
                ? existing.getDefaultPriority()
                : defaultPriority.trim().toUpperCase(Locale.ROOT);
        if (!ALLOWED_PRIORITIES.contains(nextPriority)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "非法默认优先级，允许值: P0/P1/P2/P3");
        }
        boolean nextAutoAi = autoAiEnabled != null ? autoAiEnabled : Boolean.TRUE.equals(existing.getAutoAiEnabled());
        boolean nextActive = active != null ? active : Boolean.TRUE.equals(existing.getActive());

        analyticsMapper.updateRoutingRule(tenantId, ruleId, nextPriority, nextAutoAi, nextActive);
        return analyticsMapper.findRoutingRuleByTenantAndId(tenantId, ruleId);
    }

    public List<EvalRunRecord> listEvalRuns(int limit) {
        Long tenantId = TenantContext.requireTenantId();
        int safeLimit = Math.min(Math.max(limit, 1), 50);
        return analyticsMapper.findRecentEvalRuns(tenantId, safeLimit);
    }

    private long toLong(Map<String, Object> row, String key) {
        if (row == null) return 0L;
        Object v = row.get(key);
        return v instanceof Number n ? n.longValue() : 0L;
    }

    private double toDouble(Map<String, Object> row, String key) {
        if (row == null) return 0.0;
        Object v = row.get(key);
        return v instanceof Number n ? round2(n.doubleValue()) : 0.0;
    }

    private double round2(double v) {
        return BigDecimal.valueOf(v).setScale(2, RoundingMode.HALF_UP).doubleValue();
    }

    public record QaAuditSummary(
            long totalAudited,
            double avgScore,
            long redFlagCount
    ) {
    }

    public record QaAuditPageResponse(
            List<QaAuditRecord> items,
            long total,
            int page,
            int size,
            QaAuditSummary summary
    ) {
    }

    public record DashboardKpis(
            long totalTickets,
            long openTickets,
            long closedTickets,
            long aiAutoResolvedCount,
            Double aiAutoResolutionRate,
            Double slaComplianceRate,
            long slaMetCount,
            long slaEligibleCount,
            double avgCsat,
            long qaAuditedCount,
            double avgQaScore,
            long redFlagCount,
            long pendingFaqDraftCount,
            long pendingApprovalCount,
            long minedKbDocCount
    ) {
    }

    public record CategoryCount(String category, long count) {
    }

    public record StatusCount(String status, long count) {
    }

    public record PriorityCount(String priority, long count) {
    }

    public record QaDimensionAverages(
            double accuracy,
            double politeness,
            double compliance,
            double resolution,
            double overall
    ) {
    }

    public record AgentLeaderboardRow(
            Long userId,
            String displayName,
            String role,
            long handledCount,
            long resolvedCount,
            double avgCsat,
            double avgQaScore
    ) {
    }

    public record KbSourceStat(String sourceType, long count) {
    }

    public record DashboardAnalyticsResponse(
            DashboardKpis kpis,
            List<CategoryCount> ticketsByCategory,
            List<StatusCount> ticketsByStatus,
            List<PriorityCount> ticketsByPriority,
            QaDimensionAverages qaDimensionAverages,
            List<AgentLeaderboardRow> agentLeaderboard,
            List<KbSourceStat> kbSourceStats
    ) {
    }
}
