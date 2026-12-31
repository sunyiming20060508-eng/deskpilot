package com.deskpilot.server.ticket.mapper;

import com.deskpilot.server.tenant.domain.SlaPolicy;
import com.deskpilot.server.ticket.domain.Ticket;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.OffsetDateTime;
import java.util.List;

@Mapper
public interface TicketMapper {

    String BASE_SELECT = """
            SELECT t.id, t.tenant_id, t.ticket_no, t.title, t.description, t.category,
                   t.status, t.priority, t.owner_mode, t.assignment_epoch, t.version,
                   t.customer_id, c.display_name AS customer_name, c.email AS customer_email,
                   t.assignee_id, a.display_name AS assignee_name,
                   t.skill_group_id, sg.name AS skill_group_name,
                   t.tags_json::text AS tags_json,
                   t.handoff_brief_json::text AS handoff_brief_json,
                   t.csat_score, t.csat_comment,
                   t.first_response_due_at, t.first_responded_at,
                   t.resolve_due_at, t.resolved_at, t.closed_at,
                   t.sla_warned, t.sla_breached, t.sla_escalated,
                   t.frt_warned, t.frt_breached, t.ttr_warned, t.ttr_breached,
                   t.pending_customer_msg_seq, t.ai_turn_started_at,
                   t.last_message_at, t.created_at, t.updated_at
            FROM tkt_ticket t
            JOIN sys_user c ON c.id = t.customer_id
            LEFT JOIN sys_user a ON a.id = t.assignee_id
            LEFT JOIN sys_skill_group sg ON sg.id = t.skill_group_id
            """;

    @Insert("""
            INSERT INTO tkt_ticket (
                tenant_id, ticket_no, title, description, category, status, priority,
                owner_mode, assignment_epoch, version, customer_id, assignee_id, skill_group_id,
                tags_json, first_response_due_at, resolve_due_at,
                sla_warned, sla_breached, sla_escalated,
                frt_warned, frt_breached, ttr_warned, ttr_breached,
                pending_customer_msg_seq, ai_turn_started_at,
                last_message_at, created_at, updated_at
            ) VALUES (
                #{tenantId}, #{ticketNo}, #{title}, #{description}, #{category}, #{status}, #{priority},
                #{ownerMode}, #{assignmentEpoch}, #{version}, #{customerId}, #{assigneeId}, #{skillGroupId},
                CAST(#{tagsJson} AS jsonb), #{firstResponseDueAt}, #{resolveDueAt},
                FALSE, FALSE, FALSE,
                FALSE, FALSE, FALSE, FALSE,
                #{pendingCustomerMsgSeq}, #{aiTurnStartedAt},
                NOW(), NOW(), NOW()
            )
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(Ticket ticket);

    @Select("SELECT nextval('tkt_ticket_no_seq')")
    long nextTicketSeq();

    @Select(BASE_SELECT + " WHERE t.tenant_id = #{tenantId} AND t.id = #{ticketId}")
    Ticket findByTenantAndId(@Param("tenantId") Long tenantId, @Param("ticketId") Long ticketId);

    @Select(BASE_SELECT + " WHERE t.tenant_id = #{tenantId} AND t.id = #{ticketId} AND t.customer_id = #{customerId}")
    Ticket findByTenantCustomerAndId(
            @Param("tenantId") Long tenantId,
            @Param("customerId") Long customerId,
            @Param("ticketId") Long ticketId
    );

    @Select("SELECT id FROM tkt_ticket WHERE id = #{ticketId} AND tenant_id = #{tenantId} FOR UPDATE")
    Long lockByTenantAndId(@Param("tenantId") Long tenantId, @Param("ticketId") Long ticketId);

    @Select("""
            <script>
            SELECT t.id, t.tenant_id, t.ticket_no, t.title, t.description, t.category,
                   t.status, t.priority, t.owner_mode, t.assignment_epoch, t.version,
                   t.customer_id, c.display_name AS customer_name, c.email AS customer_email,
                   t.assignee_id, a.display_name AS assignee_name,
                   t.skill_group_id, sg.name AS skill_group_name,
                   t.tags_json::text AS tags_json,
                   t.handoff_brief_json::text AS handoff_brief_json,
                   t.csat_score, t.csat_comment,
                   t.first_response_due_at, t.first_responded_at,
                   t.resolve_due_at, t.resolved_at, t.closed_at,
                   t.sla_warned, t.sla_breached, t.sla_escalated,
                   t.frt_warned, t.frt_breached, t.ttr_warned, t.ttr_breached,
                   t.pending_customer_msg_seq, t.ai_turn_started_at,
                   t.last_message_at, t.created_at, t.updated_at
            FROM tkt_ticket t
            JOIN sys_user c ON c.id = t.customer_id
            LEFT JOIN sys_user a ON a.id = t.assignee_id
            LEFT JOIN sys_skill_group sg ON sg.id = t.skill_group_id
            WHERE t.tenant_id = #{tenantId} AND t.customer_id = #{customerId}
            <if test="status != null and status != ''">
                AND t.status = #{status}
            </if>
            ORDER BY t.last_message_at DESC, t.id DESC
            LIMIT #{limit} OFFSET #{offset}
            </script>
            """)
    List<Ticket> findByCustomer(
            @Param("tenantId") Long tenantId,
            @Param("customerId") Long customerId,
            @Param("status") String status,
            @Param("limit") int limit,
            @Param("offset") int offset
    );

    @Select("""
            <script>
            SELECT COUNT(*)
            FROM tkt_ticket
            WHERE tenant_id = #{tenantId} AND customer_id = #{customerId}
            <if test="status != null and status != ''">
                AND status = #{status}
            </if>
            </script>
            """)
    long countByCustomer(
            @Param("tenantId") Long tenantId,
            @Param("customerId") Long customerId,
            @Param("status") String status
    );

    @Select("""
            <script>
            SELECT t.id, t.tenant_id, t.ticket_no, t.title, t.description, t.category,
                   t.status, t.priority, t.owner_mode, t.assignment_epoch, t.version,
                   t.customer_id, c.display_name AS customer_name, c.email AS customer_email,
                   t.assignee_id, a.display_name AS assignee_name,
                   t.skill_group_id, sg.name AS skill_group_name,
                   t.tags_json::text AS tags_json,
                   t.handoff_brief_json::text AS handoff_brief_json,
                   t.csat_score, t.csat_comment,
                   t.first_response_due_at, t.first_responded_at,
                   t.resolve_due_at, t.resolved_at, t.closed_at,
                   t.sla_warned, t.sla_breached, t.sla_escalated,
                   t.frt_warned, t.frt_breached, t.ttr_warned, t.ttr_breached,
                   t.pending_customer_msg_seq, t.ai_turn_started_at,
                   t.last_message_at, t.created_at, t.updated_at
            FROM tkt_ticket t
            JOIN sys_user c ON c.id = t.customer_id
            LEFT JOIN sys_user a ON a.id = t.assignee_id
            LEFT JOIN sys_skill_group sg ON sg.id = t.skill_group_id
            WHERE t.tenant_id = #{tenantId}
            <if test="tab == 'UNASSIGNED'">
                AND t.assignee_id IS NULL AND t.status NOT IN ('RESOLVED', 'CLOSED')
            </if>
            <if test="tab == 'HANDOVER'">
                AND t.assignee_id = #{agentId}
                AND t.status IN ('IN_PROGRESS', 'WAITING_CUSTOMER', 'WAITING_APPROVAL')
            </if>
            <if test="tab == 'MINE'">
                AND t.assignee_id = #{agentId} AND t.status != 'CLOSED'
            </if>
            <if test="tab == 'AI_AUTO'">
                AND t.owner_mode = 'AI_AUTO' AND t.status NOT IN ('RESOLVED', 'CLOSED')
            </if>
            <if test="tab == 'SLA_RISK'">
                AND (t.sla_warned = TRUE OR t.sla_breached = TRUE) AND t.status NOT IN ('RESOLVED', 'CLOSED')
            </if>
            <if test="tab == 'DUE_SOON'">
                AND t.status NOT IN ('RESOLVED', 'CLOSED')
                AND ((t.frt_warned AND NOT t.frt_breached AND t.first_responded_at IS NULL
                      AND t.first_response_due_at > NOW())
                  OR (t.ttr_warned AND NOT t.ttr_breached AND t.resolve_due_at > NOW()))
            </if>
            <if test="tab == 'PENDING_REPLY'">
                AND t.assignee_id = #{agentId}
                AND t.status NOT IN ('RESOLVED', 'CLOSED')
                AND (
                    SELECT m.sender_type FROM tkt_message m
                    WHERE m.tenant_id = t.tenant_id AND m.ticket_id = t.id AND m.visibility = 'PUBLIC'
                      AND m.sender_type IN ('CUSTOMER', 'AGENT', 'AI')
                    ORDER BY m.msg_seq DESC LIMIT 1
                ) = 'CUSTOMER'
            </if>
            <if test="tab == 'GROUP_UNASSIGNED'">
                AND t.assignee_id IS NULL AND t.status = 'QUEUED'
                AND EXISTS (
                    SELECT 1 FROM sys_group_member gm
                    WHERE gm.tenant_id = t.tenant_id AND gm.skill_group_id = t.skill_group_id AND gm.user_id = #{agentId}
                )
            </if>
            <if test="status != null and status != ''">
                AND t.status = #{status}
            </if>
            <if test="priority != null and priority != ''">
                AND t.priority = #{priority}
            </if>
            <if test="keyword != null and keyword != ''">
                AND (t.ticket_no ILIKE '%' || #{keyword} || '%' ESCAPE '!'
                     OR t.title ILIKE '%' || #{keyword} || '%' ESCAPE '!'
                     OR c.display_name ILIKE '%' || #{keyword} || '%' ESCAPE '!')
            </if>
            ORDER BY
                CASE WHEN t.sla_breached THEN 0 WHEN t.sla_warned THEN 1 ELSE 2 END ASC,
                t.priority ASC,
                t.last_message_at DESC,
                t.id DESC
            LIMIT #{limit} OFFSET #{offset}
            </script>
            """)
    List<Ticket> searchAgentQueue(
            @Param("tenantId") Long tenantId,
            @Param("agentId") Long agentId,
            @Param("tab") String tab,
            @Param("status") String status,
            @Param("priority") String priority,
            @Param("keyword") String keyword,
            @Param("limit") int limit,
            @Param("offset") int offset
    );

    @Select("""
            <script>
            SELECT COUNT(*)
            FROM tkt_ticket t
            JOIN sys_user c ON c.id = t.customer_id
            WHERE t.tenant_id = #{tenantId}
            <if test="tab == 'UNASSIGNED'">
                AND t.assignee_id IS NULL AND t.status NOT IN ('RESOLVED', 'CLOSED')
            </if>
            <if test="tab == 'HANDOVER'">
                AND t.assignee_id = #{agentId}
                AND t.status IN ('IN_PROGRESS', 'WAITING_CUSTOMER', 'WAITING_APPROVAL')
            </if>
            <if test="tab == 'MINE'">
                AND t.assignee_id = #{agentId} AND t.status != 'CLOSED'
            </if>
            <if test="tab == 'AI_AUTO'">
                AND t.owner_mode = 'AI_AUTO' AND t.status NOT IN ('RESOLVED', 'CLOSED')
            </if>
            <if test="tab == 'SLA_RISK'">
                AND (t.sla_warned = TRUE OR t.sla_breached = TRUE) AND t.status NOT IN ('RESOLVED', 'CLOSED')
            </if>
            <if test="tab == 'DUE_SOON'">
                AND t.status NOT IN ('RESOLVED', 'CLOSED')
                AND ((t.frt_warned AND NOT t.frt_breached AND t.first_responded_at IS NULL
                      AND t.first_response_due_at > NOW())
                  OR (t.ttr_warned AND NOT t.ttr_breached AND t.resolve_due_at > NOW()))
            </if>
            <if test="tab == 'PENDING_REPLY'">
                AND t.assignee_id = #{agentId}
                AND t.status NOT IN ('RESOLVED', 'CLOSED')
                AND (
                    SELECT m.sender_type FROM tkt_message m
                    WHERE m.tenant_id = t.tenant_id AND m.ticket_id = t.id AND m.visibility = 'PUBLIC'
                      AND m.sender_type IN ('CUSTOMER', 'AGENT', 'AI')
                    ORDER BY m.msg_seq DESC LIMIT 1
                ) = 'CUSTOMER'
            </if>
            <if test="tab == 'GROUP_UNASSIGNED'">
                AND t.assignee_id IS NULL AND t.status = 'QUEUED'
                AND EXISTS (
                    SELECT 1 FROM sys_group_member gm
                    WHERE gm.tenant_id = t.tenant_id AND gm.skill_group_id = t.skill_group_id AND gm.user_id = #{agentId}
                )
            </if>
            <if test="status != null and status != ''">
                AND t.status = #{status}
            </if>
            <if test="priority != null and priority != ''">
                AND t.priority = #{priority}
            </if>
            <if test="keyword != null and keyword != ''">
                AND (t.ticket_no ILIKE '%' || #{keyword} || '%' ESCAPE '!'
                     OR t.title ILIKE '%' || #{keyword} || '%' ESCAPE '!'
                     OR c.display_name ILIKE '%' || #{keyword} || '%' ESCAPE '!')
            </if>
            </script>
            """)
    long countAgentQueue(
            @Param("tenantId") Long tenantId,
            @Param("agentId") Long agentId,
            @Param("tab") String tab,
            @Param("status") String status,
            @Param("priority") String priority,
            @Param("keyword") String keyword
    );

    @Select("""
            SELECT u.id
            FROM sys_group_member gm
            JOIN sys_skill_group sg ON sg.id = gm.skill_group_id AND sg.replacement_group_id IS NULL
            JOIN sys_user u ON u.id = gm.user_id AND u.tenant_id = gm.tenant_id
            LEFT JOIN (
                SELECT assignee_id, COUNT(*) AS active_cnt
                FROM tkt_ticket
                WHERE tenant_id = #{tenantId}
                  AND assignee_id IS NOT NULL
                  AND status IN ('IN_PROGRESS', 'WAITING_CUSTOMER', 'WAITING_APPROVAL')
                GROUP BY assignee_id
            ) w ON w.assignee_id = u.id
            WHERE gm.tenant_id = #{tenantId}
              AND gm.skill_group_id = #{skillGroupId}
              AND u.active = TRUE
              AND effective_agent_status(u.agent_status, u.agent_seen_at) = 'ONLINE'
              AND u.role IN ('AGENT', 'SUPERVISOR', 'ADMIN')
              AND COALESCE(w.active_cnt, 0) < u.max_concurrent_tickets
            ORDER BY COALESCE(w.active_cnt, 0) ASC, gm.priority_weight DESC, u.id ASC
            """)
    List<Long> findCandidateOnlineAgentIds(@Param("tenantId") Long tenantId, @Param("skillGroupId") Long skillGroupId);

    @Select("""
            SELECT id, active, effective_agent_status(agent_status, agent_seen_at) AS agent_status,
                   role, max_concurrent_tickets
            FROM sys_user
            WHERE tenant_id = #{tenantId} AND id = #{agentId}
            FOR UPDATE
            """)
    @org.apache.ibatis.annotations.Options(flushCache = org.apache.ibatis.annotations.Options.FlushCachePolicy.TRUE)
    AgentCapacityRow lockAgentForAssignment(@Param("tenantId") Long tenantId, @Param("agentId") Long agentId);

    @Select("""
            SELECT id, active, effective_agent_status(agent_status, agent_seen_at) AS agent_status,
                   role, max_concurrent_tickets
            FROM sys_user
            WHERE tenant_id = #{tenantId} AND id = #{agentId}
            """)
    AgentCapacityRow findAgentCapacity(@Param("tenantId") Long tenantId, @Param("agentId") Long agentId);

    @Select("""
            SELECT COUNT(*)
            FROM tkt_ticket
            WHERE tenant_id = #{tenantId}
              AND assignee_id = #{agentId}
              AND status IN ('IN_PROGRESS', 'WAITING_CUSTOMER', 'WAITING_APPROVAL')
            """)
    @org.apache.ibatis.annotations.Options(flushCache = org.apache.ibatis.annotations.Options.FlushCachePolicy.TRUE)
    int countActiveWorkloadForAgent(@Param("tenantId") Long tenantId, @Param("agentId") Long agentId);

    record AgentCapacityRow(
            Long id,
            Boolean active,
            String agentStatus,
            String role,
            Integer maxConcurrentTickets
    ) {
    }

    @Select("""
            SELECT u.id
            FROM sys_group_member gm
            JOIN sys_skill_group sg ON sg.id = gm.skill_group_id AND sg.replacement_group_id IS NULL
            JOIN sys_user u ON u.id = gm.user_id AND u.tenant_id = gm.tenant_id
            LEFT JOIN (
                SELECT assignee_id, COUNT(*) AS active_cnt
                FROM tkt_ticket
                WHERE tenant_id = #{tenantId}
                  AND assignee_id IS NOT NULL
                  AND status IN ('IN_PROGRESS', 'WAITING_CUSTOMER', 'WAITING_APPROVAL')
                GROUP BY assignee_id
            ) w ON w.assignee_id = u.id
            WHERE gm.tenant_id = #{tenantId}
              AND gm.skill_group_id = #{skillGroupId}
              AND u.active = TRUE
              AND effective_agent_status(u.agent_status, u.agent_seen_at) = 'ONLINE'
              AND u.role IN ('AGENT', 'SUPERVISOR', 'ADMIN')
              AND COALESCE(w.active_cnt, 0) < u.max_concurrent_tickets
            ORDER BY COALESCE(w.active_cnt, 0) ASC, gm.priority_weight DESC, u.id ASC
            LIMIT 1
            """)
    Long findLeastLoadedOnlineAgent(@Param("tenantId") Long tenantId, @Param("skillGroupId") Long skillGroupId);

    @Select("""
            SELECT EXISTS(
                SELECT 1
                FROM sys_group_member
                WHERE tenant_id = #{tenantId}
                  AND skill_group_id = #{skillGroupId}
                  AND user_id = #{agentId}
            )
            """)
    boolean isAgentMemberOfSkillGroup(
            @Param("tenantId") Long tenantId,
            @Param("skillGroupId") Long skillGroupId,
            @Param("agentId") Long agentId
    );

    @Select("""
            SELECT COUNT(*)
            FROM tkt_service_category
            WHERE tenant_id = #{tenantId} AND active = TRUE
            """)
    long countActiveServiceCategories(@Param("tenantId") Long tenantId);

    @Select("""
            SELECT EXISTS(
                SELECT 1
                FROM tkt_service_category
                WHERE tenant_id = #{tenantId}
                  AND category_code = #{categoryCode}
                  AND active = TRUE
            )
            """)
    boolean existsActiveServiceCategory(@Param("tenantId") Long tenantId, @Param("categoryCode") String categoryCode);

    @Select("""
            SELECT id, tenant_id, priority, name, first_response_minutes, resolve_minutes,
                   warn_ratio, escalation_group_id, active
            FROM sla_policy
            WHERE tenant_id = #{tenantId} AND priority = #{priority} AND active = TRUE
            LIMIT 1
            """)
    SlaPolicy findActiveSlaPolicy(@Param("tenantId") Long tenantId, @Param("priority") String priority);

    @Select("""
            SELECT id, tenant_id, priority, name, first_response_minutes, resolve_minutes,
                   warn_ratio, escalation_group_id, active
            FROM sla_policy
            WHERE active = TRUE
            """)
    List<SlaPolicy> findAllActiveSlaPolicies();

    @Update("""
            UPDATE tkt_ticket
            SET assignee_id = #{agentId},
                owner_mode = 'HUMAN',
                status = 'IN_PROGRESS',
                assignment_epoch = assignment_epoch + 1,
                version = version + 1,
                updated_at = NOW()
            WHERE id = #{ticketId}
              AND tenant_id = #{tenantId}
              AND assignee_id IS NULL
              AND version = #{expectedVersion}
              AND status IN ('NEW', 'AI_HANDLING', 'QUEUED', 'IN_PROGRESS')
            """)
    int claimTicketOptimistic(
            @Param("tenantId") Long tenantId,
            @Param("ticketId") Long ticketId,
            @Param("agentId") Long agentId,
            @Param("expectedVersion") Long expectedVersion
    );

    @Update("""
            UPDATE tkt_ticket
            SET owner_mode = 'HUMAN',
                assignee_id = #{assigneeId},
                status = #{nextStatus},
                assignment_epoch = assignment_epoch + 1,
                version = version + 1,
                updated_at = NOW()
            WHERE id = #{ticketId}
              AND tenant_id = #{tenantId}
              AND status != 'CLOSED'
            """)
    int reopenOrAssignToHuman(
            @Param("tenantId") Long tenantId,
            @Param("ticketId") Long ticketId,
            @Param("assigneeId") Long assigneeId,
            @Param("nextStatus") String nextStatus
    );

    @Update("""
            UPDATE tkt_ticket
            SET assignee_id = #{agentId},
                owner_mode = 'HUMAN',
                status = 'IN_PROGRESS',
                assignment_epoch = assignment_epoch + 1,
                version = version + 1,
                updated_at = NOW()
            WHERE id = #{ticketId}
              AND tenant_id = #{tenantId}
              AND owner_mode = 'AI_AUTO'
              AND status NOT IN ('RESOLVED', 'CLOSED')
            """)
    int takeoverFromAi(
            @Param("tenantId") Long tenantId,
            @Param("ticketId") Long ticketId,
            @Param("agentId") Long agentId
    );

    @Update("""
            UPDATE tkt_ticket
            SET skill_group_id = #{targetSkillGroupId},
                assignee_id = #{targetAssigneeId},
                owner_mode = 'HUMAN',
                status = #{nextStatus},
                assignment_epoch = assignment_epoch + 1,
                version = version + 1,
                updated_at = NOW()
            WHERE id = #{ticketId}
              AND tenant_id = #{tenantId}
              AND status != 'CLOSED'
            """)
    int transferTicket(
            @Param("tenantId") Long tenantId,
            @Param("ticketId") Long ticketId,
            @Param("targetSkillGroupId") Long targetSkillGroupId,
            @Param("targetAssigneeId") Long targetAssigneeId,
            @Param("nextStatus") String nextStatus
    );

    @Update("""
            <script>
            UPDATE tkt_ticket
            SET version = version + 1,
                <if test="priority != null and priority != ''">
                priority = #{priority},
                </if>
                <if test="firstResponseDueAt != null">
                first_response_due_at = #{firstResponseDueAt},
                </if>
                <if test="resolveDueAt != null">
                resolve_due_at = #{resolveDueAt},
                </if>
                <if test="tagsJson != null">
                tags_json = CAST(#{tagsJson} AS jsonb),
                </if>
                updated_at = NOW()
            WHERE id = #{ticketId}
              AND tenant_id = #{tenantId}
              AND status != 'CLOSED'
            </script>
            """)
    int updateMetaAndSla(
            @Param("tenantId") Long tenantId,
            @Param("ticketId") Long ticketId,
            @Param("priority") String priority,
            @Param("firstResponseDueAt") OffsetDateTime firstResponseDueAt,
            @Param("resolveDueAt") OffsetDateTime resolveDueAt,
            @Param("tagsJson") String tagsJson
    );

    @Update("""
            <script>
            UPDATE tkt_ticket
            SET version = version + 1,
                <if test="priority != null and priority != ''">
                priority = #{priority},
                </if>
                <if test="tagsJson != null">
                tags_json = CAST(#{tagsJson} AS jsonb),
                </if>
                updated_at = NOW()
            WHERE id = #{ticketId}
              AND tenant_id = #{tenantId}
              AND status != 'CLOSED'
            </script>
            """)
    int updateMeta(
            @Param("tenantId") Long tenantId,
            @Param("ticketId") Long ticketId,
            @Param("priority") String priority,
            @Param("tagsJson") String tagsJson
    );

    @Update("""
            UPDATE tkt_ticket
            SET status = #{nextStatus},
                version = version + 1,
                resolved_at = CASE WHEN #{nextStatus} = 'RESOLVED' THEN NOW() ELSE resolved_at END,
                closed_at = CASE WHEN #{nextStatus} = 'CLOSED' THEN NOW() ELSE closed_at END,
                updated_at = NOW()
            WHERE id = #{ticketId}
              AND tenant_id = #{tenantId}
              AND status != 'CLOSED'
            """)
    int updateStatus(
            @Param("tenantId") Long tenantId,
            @Param("ticketId") Long ticketId,
            @Param("nextStatus") String nextStatus
    );

    @Update("""
            <script>
            UPDATE tkt_ticket
            SET last_message_at = NOW(),
                <if test="markFirstResponse">
                first_responded_at = COALESCE(first_responded_at, NOW()),
                </if>
                <if test="nextStatus != null and nextStatus != ''">
                status = #{nextStatus},
                </if>
                updated_at = NOW()
            WHERE id = #{ticketId}
              AND tenant_id = #{tenantId}
            </script>
            """)
    int touchOnMessage(
            @Param("tenantId") Long tenantId,
            @Param("ticketId") Long ticketId,
            @Param("markFirstResponse") boolean markFirstResponse,
            @Param("nextStatus") String nextStatus
    );

    @Update("""
            UPDATE tkt_ticket
            SET pending_customer_msg_seq = #{pendingMsgSeq},
                ai_turn_started_at = NOW(),
                updated_at = NOW()
            WHERE id = #{ticketId}
              AND tenant_id = #{tenantId}
              AND status != 'CLOSED'
            """)
    int markPendingAiTurn(
            @Param("tenantId") Long tenantId,
            @Param("ticketId") Long ticketId,
            @Param("pendingMsgSeq") Long pendingMsgSeq
    );

    @Update("""
            UPDATE tkt_ticket
            SET last_message_at = NOW(),
                first_responded_at = COALESCE(first_responded_at, NOW()),
                pending_customer_msg_seq = NULL,
                ai_turn_started_at = NULL,
                status = CASE WHEN status = 'AI_HANDLING' THEN 'WAITING_CUSTOMER' ELSE status END,
                updated_at = NOW()
            WHERE id = #{ticketId}
              AND tenant_id = #{tenantId}
              AND owner_mode = 'AI_AUTO'
              AND assignment_epoch = #{expectedEpoch}
              AND status NOT IN ('RESOLVED', 'CLOSED')
                AND pending_customer_msg_seq = #{expectedMsgSeq}
            """)
    int guardAiReplyByEpochAndTurn(
            @Param("tenantId") Long tenantId,
            @Param("ticketId") Long ticketId,
            @Param("expectedEpoch") Long expectedEpoch,
            @Param("expectedMsgSeq") Long expectedMsgSeq
    );

    @Update("""
            UPDATE tkt_ticket
            SET last_message_at = NOW(),
                first_responded_at = COALESCE(first_responded_at, NOW()),
                updated_at = NOW()
            WHERE id = #{ticketId}
              AND tenant_id = #{tenantId}
              AND owner_mode = 'AI_AUTO'
              AND assignment_epoch = #{expectedEpoch}
              AND status NOT IN ('RESOLVED', 'CLOSED')
            """)
    int guardAiReplyByEpoch(
            @Param("tenantId") Long tenantId,
            @Param("ticketId") Long ticketId,
            @Param("expectedEpoch") Long expectedEpoch
    );

    @Update("""
            UPDATE tkt_ticket
            SET csat_score = #{score},
                csat_comment = #{comment},
                updated_at = NOW()
            WHERE id = #{ticketId}
              AND tenant_id = #{tenantId}
              AND customer_id = #{customerId}
            """)
    int updateCsat(
            @Param("tenantId") Long tenantId,
            @Param("ticketId") Long ticketId,
            @Param("customerId") Long customerId,
            @Param("score") Integer score,
            @Param("comment") String comment
    );

    @Update("""
            UPDATE tkt_ticket
            SET sla_warned = TRUE,
                frt_warned = CASE WHEN #{kind} = 'FRT' THEN TRUE ELSE frt_warned END,
                ttr_warned = CASE WHEN #{kind} = 'TTR' THEN TRUE ELSE ttr_warned END,
                updated_at = NOW()
            WHERE id = #{ticketId}
              AND tenant_id = #{tenantId}
              AND status NOT IN ('RESOLVED', 'CLOSED')
              AND (
                    (#{kind} = 'FRT' AND COALESCE(frt_warned, FALSE) = FALSE)
                 OR (#{kind} = 'TTR' AND COALESCE(ttr_warned, FALSE) = FALSE)
              )
            """)
    int markSlaWarnedByKind(
            @Param("tenantId") Long tenantId,
            @Param("ticketId") Long ticketId,
            @Param("kind") String kind
    );

    @Update("""
            UPDATE tkt_ticket
            SET sla_breached = TRUE,
                frt_breached = CASE WHEN #{kind} = 'FRT' THEN TRUE ELSE frt_breached END,
                ttr_breached = CASE WHEN #{kind} = 'TTR' THEN TRUE ELSE ttr_breached END,
                updated_at = NOW()
            WHERE id = #{ticketId}
              AND tenant_id = #{tenantId}
              AND status NOT IN ('RESOLVED', 'CLOSED')
              AND (
                    (#{kind} = 'FRT' AND COALESCE(frt_breached, FALSE) = FALSE)
                 OR (#{kind} = 'TTR' AND COALESCE(ttr_breached, FALSE) = FALSE)
              )
            """)
    int markSlaBreachedOnlyByKind(
            @Param("tenantId") Long tenantId,
            @Param("ticketId") Long ticketId,
            @Param("kind") String kind
    );

    @Update("""
            UPDATE tkt_ticket
            SET sla_breached = TRUE,
                frt_breached = CASE WHEN #{kind} = 'FRT' THEN TRUE ELSE frt_breached END,
                ttr_breached = CASE WHEN #{kind} = 'TTR' THEN TRUE ELSE ttr_breached END,
                sla_escalated = TRUE,
                skill_group_id = #{escalationGroupId},
                assignee_id = NULL,
                status = 'QUEUED',
                owner_mode = 'HUMAN',
                assignment_epoch = assignment_epoch + 1,
                version = version + 1,
                updated_at = NOW()
            WHERE id = #{ticketId}
              AND tenant_id = #{tenantId}
              AND sla_escalated = FALSE
              AND status NOT IN ('RESOLVED', 'CLOSED')
            """)
    int markSlaBreachedAndEscalateByKind(
            @Param("tenantId") Long tenantId,
            @Param("ticketId") Long ticketId,
            @Param("kind") String kind,
            @Param("escalationGroupId") Long escalationGroupId
    );

    @Select(BASE_SELECT + """
            WHERE t.id > #{afterId}
              AND t.status NOT IN ('RESOLVED', 'CLOSED')
              AND (
                    (COALESCE(t.frt_breached, FALSE) = FALSE AND t.first_responded_at IS NULL AND t.first_response_due_at IS NOT NULL AND t.first_response_due_at <= #{now})
                 OR (COALESCE(t.ttr_breached, FALSE) = FALSE AND t.resolve_due_at IS NOT NULL AND t.resolve_due_at <= #{now})
              )
            ORDER BY t.id ASC
            LIMIT #{limit}
            """)
    List<Ticket> findUnmarkedBreachedTicketsAfterId(
            @Param("now") OffsetDateTime now,
            @Param("afterId") long afterId,
            @Param("limit") int limit
    );

    @Select(BASE_SELECT + """
            WHERE t.id > #{afterId}
              AND t.status NOT IN ('RESOLVED', 'CLOSED')
              AND (
                    (COALESCE(t.frt_warned, FALSE) = FALSE AND COALESCE(t.frt_breached, FALSE) = FALSE AND t.first_responded_at IS NULL AND t.first_response_due_at IS NOT NULL)
                 OR (COALESCE(t.ttr_warned, FALSE) = FALSE AND COALESCE(t.ttr_breached, FALSE) = FALSE AND t.resolve_due_at IS NOT NULL)
              )
            ORDER BY t.id ASC
            LIMIT #{limit}
            """)
    List<Ticket> findUnmarkedWarnCandidatesAfterId(
            @Param("afterId") long afterId,
            @Param("limit") int limit
    );

    @Update("""
            UPDATE tkt_ticket
            SET sla_warned = TRUE,
                updated_at = NOW()
            WHERE id = #{ticketId}
              AND tenant_id = #{tenantId}
              AND sla_warned = FALSE
              AND status NOT IN ('RESOLVED', 'CLOSED')
            """)
    int markSlaWarned(@Param("tenantId") Long tenantId, @Param("ticketId") Long ticketId);

    @Update("""
            UPDATE tkt_ticket
            SET sla_breached = TRUE,
                updated_at = NOW()
            WHERE id = #{ticketId}
              AND tenant_id = #{tenantId}
              AND sla_breached = FALSE
              AND status NOT IN ('RESOLVED', 'CLOSED')
            """)
    int markSlaBreachedOnly(@Param("tenantId") Long tenantId, @Param("ticketId") Long ticketId);

    @Update("""
            UPDATE tkt_ticket
            SET sla_breached = TRUE,
                sla_escalated = TRUE,
                skill_group_id = #{escalationGroupId},
                assignee_id = NULL,
                status = 'QUEUED',
                owner_mode = 'HUMAN',
                assignment_epoch = assignment_epoch + 1,
                version = version + 1,
                updated_at = NOW()
            WHERE id = #{ticketId}
              AND tenant_id = #{tenantId}
              AND sla_escalated = FALSE
              AND status NOT IN ('RESOLVED', 'CLOSED')
            """)
    int markSlaBreachedAndEscalate(
            @Param("tenantId") Long tenantId,
            @Param("ticketId") Long ticketId,
            @Param("escalationGroupId") Long escalationGroupId
    );

    @Select(BASE_SELECT + """
            WHERE t.status NOT IN ('RESOLVED', 'CLOSED')
              AND t.sla_breached = FALSE
              AND (
                    (t.first_responded_at IS NULL AND t.first_response_due_at IS NOT NULL AND t.first_response_due_at <= #{now})
                 OR (t.resolve_due_at IS NOT NULL AND t.resolve_due_at <= #{now})
              )
            ORDER BY t.id ASC
            LIMIT 200
            """)
    List<Ticket> findUnmarkedBreachedTickets(@Param("now") OffsetDateTime now);

    @Select(BASE_SELECT + """
            WHERE t.status NOT IN ('RESOLVED', 'CLOSED')
              AND t.sla_warned = FALSE
              AND t.sla_breached = FALSE
              AND (
                    (t.first_responded_at IS NULL AND t.first_response_due_at IS NOT NULL)
                 OR t.resolve_due_at IS NOT NULL
              )
            ORDER BY t.id ASC
            LIMIT 200
            """)
    List<Ticket> findUnmarkedWarnCandidates();

    @Select("SELECT COUNT(*) FROM sys_skill_group WHERE tenant_id = #{tenantId} AND id = #{skillGroupId} AND replacement_group_id IS NULL")
    int countSkillGroupInTenant(@Param("tenantId") Long tenantId, @Param("skillGroupId") Long skillGroupId);

    @Select("SELECT COUNT(*) FROM sys_user WHERE tenant_id = #{tenantId} AND id = #{userId} AND active = TRUE AND role IN ('AGENT', 'SUPERVISOR', 'ADMIN')")
    int countStaffInTenant(@Param("tenantId") Long tenantId, @Param("userId") Long userId);

    @Select("SELECT settings_json::text FROM sys_tenant WHERE id = #{tenantId}")
    String findTenantSettingsJson(@Param("tenantId") Long tenantId);

    @Select("SELECT id FROM sys_skill_group WHERE tenant_id = #{tenantId} AND group_code = #{groupCode} AND replacement_group_id IS NULL LIMIT 1")
    Long findSkillGroupIdByCode(@Param("tenantId") Long tenantId, @Param("groupCode") String groupCode);

    @Update("""
            UPDATE tkt_ticket
            SET handoff_brief_json = CAST(#{handoffBriefJson} AS jsonb),
                skill_group_id = COALESCE(#{skillGroupId}, skill_group_id),
                assignee_id = #{assigneeId},
                owner_mode = 'HUMAN',
                status = #{nextStatus},
                assignment_epoch = assignment_epoch + 1,
                version = version + 1,
                updated_at = NOW()
            WHERE id = #{ticketId}
              AND tenant_id = #{tenantId}
              AND owner_mode = 'AI_AUTO'
              AND assignment_epoch = #{expectedEpoch}
              AND status NOT IN ('RESOLVED', 'CLOSED')
            """)
    int handoffAiToHuman(
            @Param("tenantId") Long tenantId,
            @Param("ticketId") Long ticketId,
            @Param("expectedEpoch") Long expectedEpoch,
            @Param("handoffBriefJson") String handoffBriefJson,
            @Param("skillGroupId") Long skillGroupId,
            @Param("assigneeId") Long assigneeId,
            @Param("nextStatus") String nextStatus
    );

    @Select(BASE_SELECT + """
            WHERE t.owner_mode = 'AI_AUTO'
              AND t.status = 'AI_HANDLING'
              AND t.pending_customer_msg_seq IS NOT NULL
              AND COALESCE(t.ai_turn_started_at, t.updated_at) <= #{cutoff}
            ORDER BY t.id ASC
            LIMIT 100
            """)
    List<Ticket> findTimedOutAiTickets(@Param("cutoff") OffsetDateTime cutoff);
}
