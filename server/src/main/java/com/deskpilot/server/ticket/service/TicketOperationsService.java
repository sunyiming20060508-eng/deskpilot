package com.deskpilot.server.ticket.service;

import com.deskpilot.server.common.exception.BusinessException;
import com.deskpilot.server.common.exception.ErrorCode;
import com.deskpilot.server.realtime.TicketRealtimePublisher;
import com.deskpilot.server.security.TenantContext;
import com.deskpilot.server.security.TenantPrincipal;
import com.deskpilot.server.ticket.domain.Ticket;
import com.deskpilot.server.ticket.mapper.TicketMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * D04/D05: 坐席上线自动补派、主管批量交接、工单未读消息游标统计。
 */
@Service
public class TicketOperationsService {

    private static final Set<String> BATCH_TRANSFER_ROLES = Set.of("SUPERVISOR", "ADMIN");

    private final JdbcTemplate jdbcTemplate;
    private final TicketMapper ticketMapper;
    private final AgentAssignmentService agentAssignmentService;
    private final TicketService ticketService;
    private final TicketMessageService messageService;
    private final TicketRealtimePublisher realtimePublisher;

    public TicketOperationsService(
            JdbcTemplate jdbcTemplate,
            TicketMapper ticketMapper,
            AgentAssignmentService agentAssignmentService,
            TicketService ticketService,
            TicketMessageService messageService,
            TicketRealtimePublisher realtimePublisher
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.ticketMapper = ticketMapper;
        this.agentAssignmentService = agentAssignmentService;
        this.ticketService = ticketService;
        this.messageService = messageService;
        this.realtimePublisher = realtimePublisher;
    }

    /**
     * D04: 坐席切换为 ONLINE 时，按优先级与等待时间自动补派其所属技能组内 QUEUED 工单，严格遵守并发容量上限。
     */
    @Transactional
    public int dispatchQueuedTicketsForAgent(Long tenantId, Long agentId) {
        return agentAssignmentService.dispatchQueuedTicketsForAgent(tenantId, agentId);
    }

    /**
     * D04: 主管/管理员批量交接工单。逐单校验并执行，单单失败不影响其余工单；可选写入内部交接备注（客户不可见）。
     */
    public Map<String, Object> batchTransferTickets(
            List<Long> ticketIds,
            Long targetSkillGroupId,
            Long targetAssigneeId,
            String reason,
            String handoverNote,
            Long expectedAssigneeId
    ) {
        TenantPrincipal principal = TenantContext.require();
        if (principal.role() == null || !BATCH_TRANSFER_ROLES.contains(principal.role().name())) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "仅主管或管理员可执行批量交接");
        }
        if (ticketIds == null || ticketIds.isEmpty()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "ticketIds 不能为空");
        }
        if (ticketIds.size() > 100) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "单次批量交接最多支持 100 条工单");
        }

        Long tenantId = principal.tenantId();
        List<Map<String, Object>> results = new ArrayList<>();
        int succeeded = 0;
        int failed = 0;

        for (Long ticketId : ticketIds) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("ticketId", ticketId);
            try {
                Ticket existing = ticketMapper.findByTenantAndId(tenantId, ticketId);
                if (existing == null) {
                    throw new BusinessException(ErrorCode.NOT_FOUND, "工单不存在或不属于当前租户");
                }
                if ("RESOLVED".equals(existing.getStatus()) || "CLOSED".equals(existing.getStatus())) {
                    throw new BusinessException(ErrorCode.CONFLICT,
                            "工单已处于终态(" + existing.getStatus() + ")，跳过交接");
                }
                Long effectiveGroupId = targetSkillGroupId != null ? targetSkillGroupId : existing.getSkillGroupId();
                if (effectiveGroupId == null) {
                    throw new BusinessException(ErrorCode.BAD_REQUEST, "缺少目标技能组");
                }
                Ticket transferred = ticketService.transferTicket(ticketId, effectiveGroupId, targetAssigneeId, reason, expectedAssigneeId);
                if (handoverNote != null && !handoverNote.isBlank()) {
                    messageService.sendAgentMessage(ticketId, "INTERNAL_NOTE", handoverNote.trim(), false, null);
                }
                item.put("success", true);
                item.put("status", transferred.getStatus());
                item.put("assigneeId", transferred.getAssigneeId());
                item.put("skillGroupId", transferred.getSkillGroupId());
                succeeded++;
            } catch (Exception ex) {
                item.put("success", false);
                item.put("error", ex.getMessage());
                failed++;
            }
            results.add(item);
        }

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("total", ticketIds.size());
        response.put("succeededCount", succeeded);
        response.put("failedCount", failed);
        response.put("results", results);
        return response;
    }

    /**
     * D05: 记录当前用户在指定工单上的已读消息游标。
     */
    @Transactional
    public Map<String, Object> markTicketRead(Long ticketId, Long lastReadMessageSeq, boolean customerView) {
        TenantPrincipal principal = TenantContext.require();
        Long tenantId = principal.tenantId();
        Ticket ticket = ticketMapper.findByTenantAndId(tenantId, ticketId);
        if (ticket == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "工单不存在或不属于当前租户");
        }
        if (customerView && !principal.userId().equals(ticket.getCustomerId())) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "无权访问其他客户的工单");
        }

        long upperBound = lastReadMessageSeq == null ? Long.MAX_VALUE : Math.max(0L, lastReadMessageSeq);
        String visibility = customerView ? " AND visibility = 'PUBLIC'" : "";
        Long targetSeq = jdbcTemplate.queryForObject("""
                SELECT COALESCE(MAX(msg_seq), 0) FROM tkt_message
                WHERE tenant_id = ? AND ticket_id = ? AND msg_seq <= ?
                """ + visibility, Long.class, tenantId, ticketId, upperBound);

        Long storedSeq = jdbcTemplate.queryForObject("""
                INSERT INTO tkt_user_read_state (tenant_id, user_id, ticket_id, last_read_msg_seq, updated_at)
                VALUES (?, ?, ?, ?, NOW())
                ON CONFLICT (tenant_id, user_id, ticket_id)
                DO UPDATE SET
                    last_read_msg_seq = GREATEST(tkt_user_read_state.last_read_msg_seq, EXCLUDED.last_read_msg_seq),
                    updated_at = NOW()
                RETURNING last_read_msg_seq
                """, Long.class, tenantId, principal.userId(), ticketId, targetSeq);

        return Map.of("ticketId", ticketId, "lastReadMessageSeq", storedSeq);
    }

    /**
     * D05: 批量查询当前用户在指定工单列表中的未读消息数（客户视图自动排除 INTERNAL_NOTE，不计入自己发送的消息）。
     */
    public Map<Long, Integer> countUnreadByTicketIds(List<Long> ticketIds, boolean customerView) {
        TenantPrincipal principal = TenantContext.require();
        Long tenantId = principal.tenantId();
        Map<Long, Integer> counts = new LinkedHashMap<>();
        if (ticketIds == null || ticketIds.isEmpty()) {
            return counts;
        }
        for (Long id : ticketIds) {
            if (id != null) counts.put(id, 0);
        }
        if (counts.isEmpty()) return counts;
        String placeholders = String.join(",", java.util.Collections.nCopies(counts.size(), "?"));
        List<Object> args = new ArrayList<>(List.of(principal.userId(), tenantId, principal.userId()));
        args.addAll(counts.keySet());
        String scope = customerView ? " AND m.visibility = 'PUBLIC' AND t.customer_id = ?" : "";
        if (customerView) args.add(principal.userId());
        jdbcTemplate.query("""
                SELECT m.ticket_id, COUNT(*) AS unread
                FROM tkt_message m
                JOIN tkt_ticket t ON t.tenant_id = m.tenant_id AND t.id = m.ticket_id
                LEFT JOIN tkt_user_read_state rs ON rs.tenant_id = m.tenant_id
                    AND rs.ticket_id = m.ticket_id AND rs.user_id = ?
                WHERE m.tenant_id = ? AND m.msg_seq > COALESCE(rs.last_read_msg_seq, 0)
                    AND m.sender_id IS DISTINCT FROM ?
                    AND m.ticket_id IN (%s)
                """.formatted(placeholders) + scope + " GROUP BY m.ticket_id",
                rs -> { counts.put(rs.getLong("ticket_id"), rs.getInt("unread")); }, args.toArray());
        return counts;
    }
}
