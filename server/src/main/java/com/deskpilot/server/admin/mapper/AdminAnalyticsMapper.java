package com.deskpilot.server.admin.mapper;

import com.deskpilot.server.admin.domain.EvalRunRecord;
import com.deskpilot.server.admin.domain.QaAuditRecord;
import com.deskpilot.server.tenant.domain.RoutingRule;
import com.deskpilot.server.tenant.domain.SlaPolicy;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

@Mapper
public interface AdminAnalyticsMapper {

    @Select("""
            <script>
            SELECT q.id, q.tenant_id, q.ticket_id,
                   t.ticket_no, t.title AS ticket_title, t.category AS ticket_category,
                   a.display_name AS assignee_name,
                   t.csat_score, t.sla_breached,
                   q.accuracy_score, q.politeness_score, q.compliance_score, q.resolution_score,
                   q.overall_score, q.red_flag, q.red_flag_reason,
                   q.summary, q.suggestions_json::text AS suggestions_json, q.created_at
            FROM ai_qa_audit q
            JOIN tkt_ticket t ON t.id = q.ticket_id
            LEFT JOIN sys_user a ON a.id = t.assignee_id
            WHERE q.tenant_id = #{tenantId}
              <if test="redFlagOnly">
                AND q.red_flag = TRUE
              </if>
            ORDER BY q.created_at DESC, q.id DESC
            LIMIT #{limit} OFFSET #{offset}
            </script>
            """)
    List<QaAuditRecord> findQaAudits(
            @Param("tenantId") Long tenantId,
            @Param("redFlagOnly") boolean redFlagOnly,
            @Param("limit") int limit,
            @Param("offset") int offset
    );

    @Select("""
            <script>
            SELECT COUNT(*)
            FROM ai_qa_audit
            WHERE tenant_id = #{tenantId}
              <if test="redFlagOnly">
                AND red_flag = TRUE
              </if>
            </script>
            """)
    long countQaAudits(@Param("tenantId") Long tenantId, @Param("redFlagOnly") boolean redFlagOnly);

    @Select("""
            SELECT COUNT(*) AS total_audited,
                   COALESCE(ROUND(AVG(overall_score)::numeric, 2), 0) AS avg_score,
                   COUNT(*) FILTER (WHERE red_flag = TRUE) AS red_flag_count,
                   COALESCE(ROUND(AVG(accuracy_score)::numeric, 2), 0) AS avg_accuracy,
                   COALESCE(ROUND(AVG(politeness_score)::numeric, 2), 0) AS avg_politeness,
                   COALESCE(ROUND(AVG(compliance_score)::numeric, 2), 0) AS avg_compliance,
                   COALESCE(ROUND(AVG(resolution_score)::numeric, 2), 0) AS avg_resolution
            FROM ai_qa_audit
            WHERE tenant_id = #{tenantId}
            """)
    Map<String, Object> summarizeQaAudits(@Param("tenantId") Long tenantId);

    @Select("SELECT COUNT(*) FROM kb_faq_draft WHERE tenant_id = #{tenantId} AND status = 'PENDING_REVIEW'")
    long countPendingFaqDrafts(@Param("tenantId") Long tenantId);

    @Select("SELECT COUNT(*) FROM tool_approval_request WHERE tenant_id = #{tenantId} AND status = 'PENDING'")
    long countPendingApprovals(@Param("tenantId") Long tenantId);

    @Select("SELECT COUNT(*) FROM kb_document WHERE tenant_id = #{tenantId} AND source_type = 'FAQ_MINED' AND status = 'PUBLISHED'")
    long countMinedKbDocs(@Param("tenantId") Long tenantId);

    @Select("""
            SELECT category, COUNT(*) AS cnt
            FROM tkt_ticket
            WHERE tenant_id = #{tenantId}
            GROUP BY category
            ORDER BY cnt DESC, category ASC
            """)
    List<Map<String, Object>> countTicketsByCategory(@Param("tenantId") Long tenantId);

    @Select("""
            SELECT status, COUNT(*) AS cnt
            FROM tkt_ticket
            WHERE tenant_id = #{tenantId}
            GROUP BY status
            ORDER BY cnt DESC, status ASC
            """)
    List<Map<String, Object>> countTicketsByStatus(@Param("tenantId") Long tenantId);

    @Select("""
            SELECT priority, COUNT(*) AS cnt
            FROM tkt_ticket
            WHERE tenant_id = #{tenantId}
            GROUP BY priority
            ORDER BY priority ASC
            """)
    List<Map<String, Object>> countTicketsByPriority(@Param("tenantId") Long tenantId);

    @Select("""
            SELECT source_type, COUNT(*) AS cnt
            FROM kb_document
            WHERE tenant_id = #{tenantId} AND status = 'PUBLISHED'
            GROUP BY source_type
            ORDER BY cnt DESC, source_type ASC
            """)
    List<Map<String, Object>> countKbBySourceType(@Param("tenantId") Long tenantId);

    @Select("""
            SELECT u.id AS user_id,
                   u.display_name,
                   u.role,
                   COUNT(t.id) AS handled_count,
                   COUNT(t.id) FILTER (WHERE t.status IN ('RESOLVED', 'CLOSED')) AS resolved_count,
                   COALESCE(ROUND(AVG(t.csat_score)::numeric, 2), 0) AS avg_csat,
                   COALESCE(ROUND(AVG(q.overall_score)::numeric, 2), 0) AS avg_qa_score
            FROM sys_user u
            LEFT JOIN tkt_ticket t ON t.assignee_id = u.id AND t.tenant_id = u.tenant_id
            LEFT JOIN ai_qa_audit q ON q.ticket_id = t.id AND q.tenant_id = u.tenant_id
            WHERE u.tenant_id = #{tenantId}
              AND u.role IN ('AGENT', 'SUPERVISOR', 'ADMIN')
              AND u.active = TRUE
            GROUP BY u.id, u.display_name, u.role
            ORDER BY resolved_count DESC, handled_count DESC, u.id ASC
            """)
    List<Map<String, Object>> findAgentLeaderboard(@Param("tenantId") Long tenantId);

    @Select("""
            SELECT id, tenant_id, priority, name, first_response_minutes, resolve_minutes,
                   warn_ratio, escalation_group_id, active
            FROM sla_policy
            WHERE tenant_id = #{tenantId} AND id = #{policyId}
            """)
    SlaPolicy findSlaPolicyByTenantAndId(@Param("tenantId") Long tenantId, @Param("policyId") Long policyId);

    @Update("""
            UPDATE sla_policy
            SET first_response_minutes = #{firstResponseMinutes},
                resolve_minutes = #{resolveMinutes},
                warn_ratio = #{warnRatio},
                active = #{active},
                updated_at = NOW()
            WHERE tenant_id = #{tenantId} AND id = #{policyId}
            """)
    int updateSlaPolicy(
            @Param("tenantId") Long tenantId,
            @Param("policyId") Long policyId,
            @Param("firstResponseMinutes") Integer firstResponseMinutes,
            @Param("resolveMinutes") Integer resolveMinutes,
            @Param("warnRatio") BigDecimal warnRatio,
            @Param("active") Boolean active
    );

    @Select("""
            SELECT r.id, r.tenant_id, r.name, r.category, r.keywords_json::text AS keywords_json,
                   r.target_skill_group_id, sg.name AS target_skill_group_name,
                   r.default_priority, r.auto_ai_enabled, r.rule_order, r.active
            FROM routing_rule r
            JOIN sys_skill_group sg ON sg.id = r.target_skill_group_id
            WHERE r.tenant_id = #{tenantId} AND r.id = #{ruleId}
            """)
    RoutingRule findRoutingRuleByTenantAndId(@Param("tenantId") Long tenantId, @Param("ruleId") Long ruleId);

    @Update("""
            UPDATE routing_rule
            SET default_priority = #{defaultPriority},
                auto_ai_enabled = #{autoAiEnabled},
                active = #{active},
                updated_at = NOW()
            WHERE tenant_id = #{tenantId} AND id = #{ruleId}
            """)
    int updateRoutingRule(
            @Param("tenantId") Long tenantId,
            @Param("ruleId") Long ruleId,
            @Param("defaultPriority") String defaultPriority,
            @Param("autoAiEnabled") Boolean autoAiEnabled,
            @Param("active") Boolean active
    );

    @Select("""
            SELECT id, tenant_id,
                   CASE WHEN tenant_id IS NULL THEN 'GLOBAL' ELSE 'TENANT' END AS scope,
                   run_name, mode, total_cases, passed_cases,
                   metrics_json::text AS metrics_json, created_at
            FROM ai_eval_runs
            WHERE tenant_id IS NULL OR tenant_id = #{tenantId}
            ORDER BY created_at DESC, id DESC
            LIMIT #{limit}
            """)
    List<EvalRunRecord> findRecentEvalRuns(@Param("tenantId") Long tenantId, @Param("limit") int limit);
}
