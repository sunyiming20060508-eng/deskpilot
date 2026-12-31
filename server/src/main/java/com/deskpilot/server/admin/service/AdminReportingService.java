package com.deskpilot.server.admin.service;

import com.deskpilot.server.common.exception.BusinessException;
import com.deskpilot.server.common.exception.ErrorCode;
import com.deskpilot.server.security.TenantContext;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * D06/D07: 审批队列分页、未质检已关闭工单列表、可核对的运营指标报表（显式分子分母与空分母 null 语义）。
 */
@Service
public class AdminReportingService {

    private static final String NOTIFIED = """
            EXISTS (SELECT 1 FROM tkt_message m
                    WHERE m.tenant_id=a.tenant_id AND m.ticket_id=a.ticket_id AND m.visibility='PUBLIC'
                      AND m.metadata_json->>'approvalRequestId'=a.id::text
                      AND m.metadata_json->>'approvalDecision'=a.status)
            """;

    private final JdbcTemplate jdbcTemplate;

    public AdminReportingService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * D06: 租户范围审批分页队列（支持状态和工单号筛选）。
     */
    public Map<String, Object> listApprovalsPaged(String status, Long ticketId, int page, int size) {
        Long tenantId = TenantContext.requireTenantId();
        int safePage = Math.max(1, page);
        int safeSize = Math.min(Math.max(1, size), 100);
        int offset = (safePage - 1) * safeSize;

        StringBuilder where = new StringBuilder(" WHERE a.tenant_id = ?");
        List<Object> params = new ArrayList<>();
        params.add(tenantId);

        if (status != null && !status.isBlank()) {
            String filter = status.trim().toUpperCase(Locale.ROOT);
            switch (filter) {
                case "NOTIFY_PENDING" -> where.append(" AND a.status IN ('EXECUTED','REJECTED') AND NOT ").append(NOTIFIED);
                case "COMPLETED" -> where.append(" AND a.status IN ('EXECUTED','REJECTED') AND ").append(NOTIFIED);
                default -> {
                    where.append(" AND a.status = ?");
                    params.add(filter);
                }
            }
        }
        if (ticketId != null) {
            where.append(" AND a.ticket_id = ?");
            params.add(ticketId);
        }

        Long total = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM tool_approval_request a" + where,
                Long.class,
                params.toArray()
        );
        Long pendingCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM tool_approval_request WHERE tenant_id = ? AND status = 'PENDING'",
                Long.class,
                tenantId
        );

        List<Object> queryParams = new ArrayList<>(params);
        queryParams.add(safeSize);
        queryParams.add(offset);
        List<Map<String, Object>> items = jdbcTemplate.queryForList("""
                SELECT a.id, a.tenant_id AS "tenantId", a.ticket_id AS "ticketId",
                       t.ticket_no AS "ticketNo", t.title AS "ticketTitle", t.status AS "ticketStatus",
                       a.tool_name AS "toolName", a.args_json::text AS "argsJson",
                       a.risk_level AS "riskLevel", a.status,
                       a.reviewer_id AS "reviewerId", a.review_comment AS "reviewComment",
                       a.reviewed_at AS "reviewedAt", a.executed_at AS "executedAt",
                       a.created_at AS "createdAt"
                FROM tool_approval_request a
                JOIN tkt_ticket t ON t.id = a.ticket_id AND t.tenant_id = a.tenant_id
                """ + where + """
                 ORDER BY CASE WHEN a.status = 'PENDING' THEN 0 ELSE 1 END,
                          CASE WHEN a.status = 'PENDING' THEN a.created_at END ASC,
                          CASE WHEN a.status = 'PENDING' THEN a.id END ASC,
                          a.created_at DESC, a.id DESC
                 LIMIT ? OFFSET ?
                """,
                queryParams.toArray()
        );

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("items", items);
        result.put("total", total == null ? 0L : total);
        result.put("pendingCount", pendingCount == null ? 0L : pendingCount);
        result.put("page", safePage);
        result.put("size", safeSize);
        return result;
    }

    /**
     * D06: 未质检的已关闭工单分页列表（tkt_ticket CLOSED 与 ai_qa_audit 差集）。
     */
    public Map<String, Object> listUnauditedClosedTickets(int page, int size) {
        Long tenantId = TenantContext.requireTenantId();
        int safePage = Math.max(1, page);
        int safeSize = Math.min(Math.max(1, size), 100);
        int offset = (safePage - 1) * safeSize;

        Long total = jdbcTemplate.queryForObject("""
                SELECT COUNT(*)
                FROM tkt_ticket t
                WHERE t.tenant_id = ?
                  AND t.status = 'CLOSED'
                  AND NOT EXISTS (
                      SELECT 1 FROM ai_qa_audit q
                      WHERE q.tenant_id = t.tenant_id AND q.ticket_id = t.id
                  )
                """, Long.class, tenantId);

        List<Map<String, Object>> items = jdbcTemplate.queryForList("""
                SELECT t.id AS "ticketId", t.ticket_no AS "ticketNo", t.title, t.category,
                       t.priority, t.assignee_id AS "assigneeId", u.display_name AS "assigneeName",
                       t.closed_at AS "closedAt", t.updated_at AS "updatedAt",
                       COALESCE(r.attempts, 0) AS "attemptCount",
                       CASE WHEN r.status IS NULL THEN 'NOT_RUN'
                            WHEN r.status='RUNNING' AND r.started_at < now() - interval '10 minutes' THEN 'FAILED'
                            ELSE r.status END AS "qaStatus"
                FROM tkt_ticket t
                LEFT JOIN LATERAL (
                    SELECT status, started_at, count(*) OVER () AS attempts FROM ai_qa_run
                    WHERE tenant_id=t.tenant_id AND ticket_id=t.id
                    ORDER BY (status='RUNNING') DESC, id DESC LIMIT 1
                ) r ON true
                LEFT JOIN sys_user u ON u.id = t.assignee_id
                WHERE t.tenant_id = ?
                  AND t.status = 'CLOSED'
                  AND NOT EXISTS (
                      SELECT 1 FROM ai_qa_audit q
                      WHERE q.tenant_id = t.tenant_id AND q.ticket_id = t.id
                  )
                ORDER BY COALESCE(t.closed_at, t.updated_at) DESC, t.id DESC
                LIMIT ? OFFSET ?
                """, tenantId, safeSize, offset);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("items", items);
        result.put("total", total == null ? 0L : total);
        result.put("page", safePage);
        result.put("size", safeSize);
        return result;
    }

    /**
     * D07: 可核对的运营指标报表（显式分子、分母、样本数与统计截止时间；空分母返回 null 而非虚高 100%）。
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<String, Object> getAuditableOperationsReport(
            OffsetDateTime from, OffsetDateTime to, Long skillGroupId, Long assigneeId,
            String detail, int page
    ) {
        if (from != null && to != null && !from.isBefore(to)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "结束时间必须晚于开始时间");
        }
        if (page < 1) throw new BusinessException(ErrorCode.BAD_REQUEST, "页码必须为正数");
        OffsetDateTime asOf = jdbcTemplate.queryForObject("SELECT now()", OffsetDateTime.class);
        List<Object> params = new ArrayList<>();
        params.add(from);
        params.add(to);
        params.add(TenantContext.requireTenantId());
        StringBuilder scope = new StringBuilder(" WHERE t.tenant_id = ? AND t.created_at < b.stop_at");
        if (from != null) {
            scope.append("""
                     AND (t.created_at >= b.start_at OR t.resolved_at >= b.start_at OR EXISTS (
                         SELECT 1 FROM tkt_event_log candidate
                         WHERE candidate.tenant_id = t.tenant_id AND candidate.ticket_id = t.id
                           AND candidate.event_type = 'TICKET_RESOLVED'
                           AND candidate.created_at >= b.start_at AND candidate.created_at < b.stop_at
                     ))
                    """);
        }
        if (skillGroupId != null) {
            scope.append(" AND t.skill_group_id = ?");
            params.add(skillGroupId);
        }
        if (assigneeId != null) {
            scope.append(" AND t.assignee_id = ?");
            params.add(assigneeId);
        }

        // Both queries share the same snapshot, ticket flags and half-open event window.
        String rows = reportRows(scope.toString());
        Map<String, Object> agg = jdbcTemplate.queryForMap(rows + """
                SELECT COUNT(*) FILTER (WHERE created) AS total_created,
                       COUNT(*) FILTER (WHERE created AND NOT done) AS backlog_count,
                       COUNT(*) FILTER (WHERE created AND done) AS completed_count,
                       COUNT(wait_sec) FILTER (WHERE created) AS pending_count,
                       FLOOR(MAX(wait_sec) FILTER (WHERE created)) AS longest_wait,
                       COUNT(*) FILTER (WHERE created AND NOT done AND frt_ok IS NULL AND first_response_due_at > as_of) AS frt_pending,
                       COUNT(*) FILTER (WHERE created AND NOT done AND ttr_ok IS NULL AND resolve_due_at > as_of) AS ttr_pending,
                       COUNT(response_sec) FILTER (WHERE created) AS response_samples,
                       ROUND(AVG(response_sec) FILTER (WHERE created), 2) AS response_avg,
                       COUNT(*) FILTER (WHERE created AND responder='AI') AS ai_first,
                       COUNT(*) FILTER (WHERE created AND responder='AGENT') AS human_first,
                       COUNT(first_sec) FILTER (WHERE created) AS first_samples,
                       ROUND(AVG(first_sec) FILTER (WHERE created), 2) AS first_avg,
                       COUNT(final_sec) FILTER (WHERE created) AS final_samples,
                       ROUND(AVG(final_sec) FILTER (WHERE created), 2) AS final_avg,
                       COUNT(frt_ok) FILTER (WHERE created) AS frt_eligible,
                       COUNT(*) FILTER (WHERE created AND frt_ok) AS frt_met,
                       COUNT(ttr_ok) FILTER (WHERE created) AS ttr_eligible,
                       COUNT(*) FILTER (WHERE created AND ttr_ok) AS ttr_met,
                       COUNT(csat_score) FILTER (WHERE created) AS csat_sample_count,
                       ROUND(AVG(csat_score) FILTER (WHERE created), 2) AS csat_avg,
                       COUNT(solved) AS ever_resolved_count, COUNT(reopened) AS reopened_count,
                       COUNT(*) FILTER (WHERE resolution_kind = '纯 AI') AS pure_ai_count,
                       COUNT(*) FILTER (WHERE resolution_kind = '辅助') AS ai_assisted_count,
                       COUNT(*) FILTER (WHERE resolution_kind = '人工') AS pure_human_count,
                       COUNT(*) FILTER (WHERE resolution_kind = '未知') AS unknown_count
                FROM facts
                """, params.toArray());

        long totalCreated = toLong(agg.get("total_created"));
        long backlog = toLong(agg.get("backlog_count"));
        long completed = toLong(agg.get("completed_count"));
        long frtEligible = toLong(agg.get("frt_eligible"));
        long frtMet = toLong(agg.get("frt_met"));
        long ttrEligible = toLong(agg.get("ttr_eligible"));
        long ttrMet = toLong(agg.get("ttr_met"));
        long csatSamples = toLong(agg.get("csat_sample_count"));
        Double csatAvg = csatSamples > 0 && agg.get("csat_avg") != null
                ? ((Number) agg.get("csat_avg")).doubleValue()
                : null;
        long everResolved = toLong(agg.get("ever_resolved_count"));
        long reopened = toLong(agg.get("reopened_count"));

        Map<String, Object> filters = new LinkedHashMap<>();
        filters.put("from", from);
        filters.put("to", to);
        filters.put("skillGroupId", skillGroupId);
        filters.put("assigneeId", assigneeId);

        Map<String, Object> frt = new LinkedHashMap<>();
        frt.put("metCount", frtMet);
        frt.put("eligibleCount", frtEligible);
        frt.put("rate", computePercentOrNull(frtMet, frtEligible));

        Map<String, Object> ttr = new LinkedHashMap<>();
        ttr.put("metCount", ttrMet);
        ttr.put("eligibleCount", ttrEligible);
        ttr.put("rate", computePercentOrNull(ttrMet, ttrEligible));

        Map<String, Object> reopen = new LinkedHashMap<>();
        reopen.put("reopenedCount", reopened);
        reopen.put("everResolvedCount", everResolved);
        reopen.put("completedCount", completed);
        reopen.put("rate", computePercentOrNull(reopened, everResolved));
        reopen.put("definition", "期内解决后、期内再次打开的工单数 / 期内解决工单数，按单去重，含跨期建单。无解决事件时用解决时间，时间未知不计。");

        Map<String, Object> csat = new LinkedHashMap<>();
        csat.put("averageScore", csatAvg);
        csat.put("sampleCount", csatSamples);

        Map<String, Object> resolutionBreakdown = new LinkedHashMap<>();
        resolutionBreakdown.put("pureAiCount", toLong(agg.get("pure_ai_count")));
        resolutionBreakdown.put("aiAssistedCount", toLong(agg.get("ai_assisted_count")));
        resolutionBreakdown.put("pureHumanCount", toLong(agg.get("pure_human_count")));
        resolutionBreakdown.put("unknownCount", toLong(agg.get("unknown_count")));

        Map<String, Object> report = new LinkedHashMap<>();
        report.put("asOf", asOf);
        report.put("filters", filters);
        report.put("totalCreated", totalCreated);
        report.put("backlogCount", backlog);
        report.put("completedCount", completed);
        report.put("pendingReplyCount", toLong(agg.get("pending_count")));
        report.put("longestWaitSeconds", agg.get("longest_wait"));
        frt.put("pendingCount", toLong(agg.get("frt_pending")));
        ttr.put("pendingCount", toLong(agg.get("ttr_pending")));
        report.put("firstResponse", duration(agg, "response"));
        report.put("aiFirstCount", toLong(agg.get("ai_first")));
        report.put("humanFirstCount", toLong(agg.get("human_first")));
        report.put("firstResolution", duration(agg, "first"));
        report.put("finalResolution", duration(agg, "final"));
        report.put("frt", frt);
        report.put("ttr", ttr);
        report.put("resolutionBreakdown", resolutionBreakdown);
        report.put("reopen", reopen);
        report.put("csat", csat);
        if (detail != null) {
            String condition = switch (detail) {
                case "created" -> "created";
                case "backlog" -> "created AND NOT done";
                case "completed" -> "created AND done";
                case "pending" -> "created AND wait_sec IS NOT NULL";
                case "firstResponse" -> "created AND response_sec IS NOT NULL";
                case "firstResolution" -> "created AND first_sec IS NOT NULL";
                case "finalResolution" -> "created AND final_sec IS NOT NULL";
                case "frtPending" -> "created AND NOT done AND frt_ok IS NULL AND first_response_due_at > as_of";
                case "ttrPending" -> "created AND NOT done AND ttr_ok IS NULL AND resolve_due_at > as_of";
                case "frt" -> "created AND frt_ok IS NOT NULL";
                case "ttr" -> "created AND ttr_ok IS NOT NULL";
                case "csat" -> "created AND csat_score IS NOT NULL";
                case "resolved" -> "solved IS NOT NULL";
                case "reopened" -> "reopened IS NOT NULL";
                default -> throw new BusinessException(ErrorCode.BAD_REQUEST, "未知报表明细类型");
            };
            String order = "pending".equals(detail) ? "waiting_since ASC, id ASC" : "created_at DESC, id DESC";
            int size = 20;
            params.add(size);
            params.add((page - 1L) * size);
            var items = jdbcTemplate.queryForList(rows + """
                    SELECT id, ticket_no AS "ticketNo", title, status, created_at AS "createdAt",
                           response_at AS "firstResponseAt", responder AS "firstResponder",
                           first_solve AS "firstResolvedAt", final_solve AS "finalResolvedAt",
                           waiting_since AS "waitingSince", FLOOR(wait_sec) AS "waitSeconds",
                           response_sec AS "responseSeconds", first_sec AS "firstResolutionSeconds",
                           final_sec AS "finalResolutionSeconds", first_response_due_at AS "firstResponseDueAt",
                           resolve_due_at AS "resolveDueAt", solved AS "resolvedAt", reopened AS "reopenedAt", frt_ok AS "frtMet",
                           ttr_ok AS "ttrMet", resolution_kind AS category, csat_score AS "csatScore"
                    FROM facts WHERE
                    """ + condition + " ORDER BY " + order + " LIMIT ? OFFSET ?", params.toArray());
            report.put("details", Map.of("items", items, "page", page, "size", size, "metric", detail));
        }
        return report;
    }

    private static String reportRows(String scope) {
        return """
                WITH bounds AS (
                    SELECT COALESCE(?::timestamptz, '-infinity') AS start_at,
                           LEAST(?::timestamptz, now()) AS stop_at, now() AS as_of
                ), scoped AS (
                    SELECT t.*, b.stop_at, b.as_of, t.created_at >= b.start_at AS created,
                           t.status IN ('RESOLVED','CLOSED') AS done,
                           r.first_solve, r.human_action, r.ai_solve,
                           CASE WHEN t.status IN ('RESOLVED','CLOSED')
                                THEN COALESCE(r.last_solve, CASE WHEN t.resolved_at BETWEEN t.created_at AND b.as_of
                                     THEN t.resolved_at END) END AS final_solve,
                           CASE WHEN r.event_count > 0 THEN r.first_in_window
                                WHEN t.resolved_at >= GREATEST(b.start_at, t.created_at) AND t.resolved_at < b.stop_at
                                THEN t.resolved_at END AS solved
                    FROM tkt_ticket t CROSS JOIN bounds b
                    CROSS JOIN LATERAL (
                        SELECT COUNT(*) FILTER (WHERE event_type='TICKET_RESOLVED') AS event_count,
                               MIN(e.created_at) FILTER (WHERE event_type='TICKET_RESOLVED') AS first_solve,
                               MAX(e.created_at) FILTER (WHERE event_type='TICKET_RESOLVED') AS last_solve,
                               BOOL_OR(event_type='TICKET_RESOLVED' AND actor_type='AI') AS ai_solve,
                               BOOL_OR(actor_type IN ('AGENT','SUPERVISOR','ADMIN')) AS human_action,
                               MIN(e.created_at) FILTER (WHERE event_type='TICKET_RESOLVED' AND e.created_at >= b.start_at
                                   AND e.created_at < b.stop_at) AS first_in_window
                        FROM tkt_event_log e
                        WHERE e.tenant_id = t.tenant_id AND e.ticket_id = t.id
                          AND e.event_type IN ('TICKET_RESOLVED','HUMAN_TAKEOVER','TICKET_CLAIMED','TICKET_TRANSFERRED',
                                               'APPROVAL_APPROVED','APPROVAL_REJECTED')
                          AND e.created_at BETWEEN t.created_at AND b.as_of
                    ) r
                """ + scope + """
                ), activity AS (
                    SELECT s.*, m.*,
                           COALESCE(m.first_public, CASE WHEN s.first_responded_at BETWEEN s.created_at AND s.as_of
                                    THEN s.first_responded_at END) AS response_at,
                           CASE WHEN NOT done THEN m.pending_since END AS waiting_since
                    FROM scoped s
                    LEFT JOIN LATERAL (
                        SELECT MIN(created_at) FILTER (WHERE msg_seq=first_answer) AS first_public,
                               MAX(sender_type) FILTER (WHERE msg_seq=first_answer) AS responder,
                               BOOL_OR(sender_type='AI') AS ai_reply, BOOL_OR(sender_type='AGENT') AS agent_reply,
                               MIN(created_at) FILTER (WHERE sender_type='CUSTOMER' AND msg_seq > last_answer) AS pending_since
                        FROM (
                            SELECT sender_type, created_at, msg_seq,
                                   MIN(msg_seq) FILTER (WHERE sender_type IN ('AI','AGENT')) OVER () AS first_answer,
                                   COALESCE(MAX(msg_seq) FILTER (WHERE sender_type IN ('AI','AGENT')) OVER (), 0) AS last_answer
                            FROM tkt_message WHERE s.created AND tenant_id=s.tenant_id AND ticket_id=s.id
                              AND visibility='PUBLIC' AND sender_type IN ('CUSTOMER','AGENT','AI')
                              AND created_at BETWEEN s.created_at AND s.as_of
                        ) messages
                    ) m ON s.created
                    WHERE created OR solved IS NOT NULL
                ), facts AS (
                    SELECT s.*,
                        (SELECT MIN(e.created_at) FROM tkt_event_log e
                         WHERE e.tenant_id = s.tenant_id AND e.ticket_id = s.id
                           AND e.event_type = 'TICKET_REOPENED'
                           AND e.created_at > solved AND e.created_at < stop_at) AS reopened,
                        CASE WHEN response_at BETWEEN created_at AND as_of
                             THEN EXTRACT(EPOCH FROM response_at-created_at) END AS response_sec,
                        EXTRACT(EPOCH FROM first_solve-created_at) AS first_sec,
                        CASE WHEN final_solve BETWEEN created_at AND as_of
                             THEN EXTRACT(EPOCH FROM final_solve-created_at) END AS final_sec,
                        EXTRACT(EPOCH FROM as_of-waiting_since) AS wait_sec,
                        CASE WHEN first_response_due_at IS NOT NULL
                             AND (response_at IS NOT NULL OR first_response_due_at <= as_of OR frt_breached)
                             THEN COALESCE(response_at <= first_response_due_at, FALSE)
                                  AND NOT COALESCE(frt_breached, FALSE) END AS frt_ok,
                        CASE WHEN resolve_due_at IS NOT NULL AND (final_solve IS NOT NULL OR resolve_due_at <= as_of OR ttr_breached)
                             THEN COALESCE(final_solve <= resolve_due_at, FALSE)
                                  AND NOT COALESCE(ttr_breached, FALSE) END AS ttr_ok,
                        CASE WHEN created AND done THEN
                            CASE WHEN ai_reply AND (agent_reply OR human_action) THEN '辅助'
                                 WHEN ai_reply AND ai_solve THEN '纯 AI'
                                 WHEN agent_reply THEN '人工' ELSE '未知' END
                        END AS resolution_kind
                    FROM activity s
                )
                """;
    }

    Map<String, Object> dashboardTotals(Long tenantId) {
        return jdbcTemplate.queryForMap(reportRows(" WHERE t.tenant_id = ? AND t.created_at < b.stop_at") + """
                SELECT COUNT(*) AS total_tickets, COUNT(*) FILTER (WHERE NOT done) AS open_tickets,
                       COUNT(*) FILTER (WHERE status='CLOSED') AS closed_tickets,
                       COUNT(*) FILTER (WHERE resolution_kind='纯 AI') AS ai_auto_resolved_count,
                       COUNT(*) FILTER (WHERE done) AS completed_tickets,
                       COUNT(frt_ok) + COUNT(ttr_ok) AS sla_eligible_count,
                       COUNT(*) FILTER (WHERE frt_ok) + COUNT(*) FILTER (WHERE ttr_ok) AS sla_compliant_count,
                       ROUND(AVG(csat_score), 2) AS avg_csat
                FROM facts
                """, null, null, tenantId);
    }

    private record DurationSummary(long sampleCount, BigDecimal averageSeconds) {}

    private DurationSummary duration(Map<String, Object> agg, String key) {
        return new DurationSummary(toLong(agg.get(key + "_samples")), (BigDecimal) agg.get(key + "_avg"));
    }

    private long toLong(Object value) {
        return value instanceof Number n ? n.longValue() : 0L;
    }

    private Double computePercentOrNull(long numerator, long denominator) {
        if (denominator <= 0) {
            return null;
        }
        return BigDecimal.valueOf((numerator * 100.0) / denominator)
                .setScale(2, RoundingMode.HALF_UP)
                .doubleValue();
    }
}
