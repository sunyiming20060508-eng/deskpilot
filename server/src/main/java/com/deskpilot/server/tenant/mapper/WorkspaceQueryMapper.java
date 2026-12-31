package com.deskpilot.server.tenant.mapper;

import com.deskpilot.server.tenant.domain.RoutingRule;
import com.deskpilot.server.tenant.domain.SkillGroup;
import com.deskpilot.server.tenant.domain.SlaPolicy;
import com.deskpilot.server.tenant.domain.TicketPreview;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Map;

@Mapper
public interface WorkspaceQueryMapper {

    record TransferMember(Long id, String displayName, String role, String agentStatus,
                          int maxConcurrentTickets, int activeCount, Long skillGroupId) {}

    // Count before joining memberships so a multi-group agent has one shared workload.
    @Select("""
            SELECT u.id, u.display_name, u.role, effective_agent_status(u.agent_status, u.agent_seen_at) AS agent_status, u.max_concurrent_tickets,
                   COALESCE(w.active_count, 0) AS active_count, gm.skill_group_id
            FROM sys_user u
            LEFT JOIN sys_group_member gm ON gm.tenant_id = u.tenant_id AND gm.user_id = u.id
                AND EXISTS (SELECT 1 FROM sys_skill_group g WHERE g.id = gm.skill_group_id AND g.replacement_group_id IS NULL)
            LEFT JOIN (
                SELECT assignee_id, COUNT(*)::int AS active_count
                FROM tkt_ticket
                WHERE tenant_id = #{tenantId} AND assignee_id IS NOT NULL
                  AND status IN ('IN_PROGRESS', 'WAITING_CUSTOMER', 'WAITING_APPROVAL')
                GROUP BY assignee_id
            ) w ON w.assignee_id = u.id
            WHERE u.tenant_id = #{tenantId} AND u.active AND u.role IN ('AGENT', 'SUPERVISOR', 'ADMIN')
            ORDER BY u.id, gm.skill_group_id
            """)
    List<TransferMember> findTransferMembers(@Param("tenantId") Long tenantId);

    @Select("""
            SELECT id, tenant_id, group_code, name, description, tier, escalation_group_id
            FROM sys_skill_group
            WHERE tenant_id = #{tenantId} AND replacement_group_id IS NULL
            ORDER BY tier ASC, id ASC
            """)
    List<SkillGroup> findSkillGroupsByTenant(@Param("tenantId") Long tenantId);

    @Select("""
            SELECT sg.id, sg.tenant_id, sg.group_code, sg.name, sg.description, sg.tier, sg.escalation_group_id
            FROM sys_skill_group sg
            JOIN sys_group_member gm ON gm.skill_group_id = sg.id
            WHERE sg.tenant_id = #{tenantId} AND sg.replacement_group_id IS NULL AND gm.user_id = #{userId}
            ORDER BY sg.tier ASC, sg.id ASC
            """)
    List<SkillGroup> findSkillGroupsByMember(@Param("tenantId") Long tenantId, @Param("userId") Long userId);

    @Select("""
            SELECT id, tenant_id, priority, name, first_response_minutes, resolve_minutes,
                   warn_ratio, escalation_group_id, active
            FROM sla_policy
            WHERE tenant_id = #{tenantId}
            ORDER BY priority ASC
            """)
    List<SlaPolicy> findSlaPoliciesByTenant(@Param("tenantId") Long tenantId);

    @Select("""
            SELECT r.id, r.tenant_id, r.name, r.category, r.keywords_json::text AS keywords_json,
                   r.target_skill_group_id, sg.name AS target_skill_group_name,
                   r.default_priority, r.auto_ai_enabled, r.rule_order, r.active
            FROM routing_rule r
            JOIN sys_skill_group sg ON sg.id = r.target_skill_group_id
            WHERE r.tenant_id = #{tenantId}
            ORDER BY r.rule_order ASC, r.id ASC
            """)
    List<RoutingRule> findRoutingRulesByTenant(@Param("tenantId") Long tenantId);

    @Select("""
            SELECT t.id, t.ticket_no, t.title, t.category, t.status, t.priority,
                   t.owner_mode, t.assignment_epoch,
                   c.display_name AS customer_name,
                   a.display_name AS assignee_name,
                   sg.name AS skill_group_name,
                   t.last_message_at
            FROM tkt_ticket t
            JOIN sys_user c ON c.id = t.customer_id
            LEFT JOIN sys_user a ON a.id = t.assignee_id
            LEFT JOIN sys_skill_group sg ON sg.id = t.skill_group_id
            WHERE t.tenant_id = #{tenantId}
            ORDER BY t.last_message_at DESC, t.id DESC
            LIMIT #{limit}
            """)
    List<TicketPreview> findRecentTicketsByTenant(@Param("tenantId") Long tenantId, @Param("limit") int limit);

    @Select("SELECT COUNT(*) FROM sys_user WHERE tenant_id = #{tenantId} AND active = TRUE")
    long countUsersByTenant(@Param("tenantId") Long tenantId);

    @Select("SELECT COUNT(*) FROM sys_skill_group WHERE tenant_id = #{tenantId} AND replacement_group_id IS NULL")
    long countSkillGroupsByTenant(@Param("tenantId") Long tenantId);

    @Select("SELECT COUNT(*) FROM sla_policy WHERE tenant_id = #{tenantId} AND active = TRUE")
    long countSlaPoliciesByTenant(@Param("tenantId") Long tenantId);

    @Select("SELECT COUNT(*) FROM kb_document WHERE tenant_id = #{tenantId} AND status = 'PUBLISHED'")
    long countPublishedKbDocsByTenant(@Param("tenantId") Long tenantId);

    @Select("SELECT COUNT(*) FROM tkt_ticket WHERE tenant_id = #{tenantId}")
    long countTicketsByTenant(@Param("tenantId") Long tenantId);

    @Select("""
            SELECT category, COUNT(*) AS doc_count
            FROM kb_document
            WHERE tenant_id = #{tenantId} AND status = 'PUBLISHED'
            GROUP BY category
            ORDER BY doc_count DESC, category ASC
            """)
    List<Map<String, Object>> countKbDocsByCategory(@Param("tenantId") Long tenantId);

    @Select("""
            SELECT status, COUNT(*) AS status_count
            FROM tkt_ticket
            WHERE tenant_id = #{tenantId}
            GROUP BY status
            ORDER BY status ASC
            """)
    List<Map<String, Object>> countTicketsByStatus(@Param("tenantId") Long tenantId);

    @Select("""
            SELECT COUNT(*)
            FROM tkt_ticket
            WHERE tenant_id = #{tenantId}
              AND sla_warned = TRUE
              AND sla_breached = FALSE
              AND status NOT IN ('RESOLVED', 'CLOSED')
            """)
    long countSlaWarnedActiveTickets(@Param("tenantId") Long tenantId);

    @Select("""
            SELECT COUNT(*)
            FROM tkt_ticket
            WHERE tenant_id = #{tenantId}
              AND sla_breached = TRUE
              AND status NOT IN ('RESOLVED', 'CLOSED')
            """)
    long countSlaBreachedActiveTickets(@Param("tenantId") Long tenantId);
}
