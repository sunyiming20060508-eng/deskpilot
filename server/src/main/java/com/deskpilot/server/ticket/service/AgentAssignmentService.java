package com.deskpilot.server.ticket.service;

import com.deskpilot.server.realtime.TicketRealtimePublisher;
import com.deskpilot.server.ticket.domain.Ticket;
import com.deskpilot.server.ticket.mapper.TicketMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 统一的坐席并发容量分配服务：
 * 在事务内对候选坐席加行锁（sys_user FOR UPDATE）并重新统计有效在办负载，
 * 确保建单、AI 转人工、超时降级、重开、转派及名额释放补派严格不超 max_concurrent_tickets。
 */
@Service
public class AgentAssignmentService {

    private static final Set<String> ASSIGNABLE_ROLES = Set.of("AGENT", "SUPERVISOR", "ADMIN");

    private final TicketMapper ticketMapper;
    private final JdbcTemplate jdbcTemplate;
    private final TicketRealtimePublisher realtimePublisher;

    public AgentAssignmentService(
            TicketMapper ticketMapper,
            JdbcTemplate jdbcTemplate,
            TicketRealtimePublisher realtimePublisher
    ) {
        this.ticketMapper = ticketMapper;
        this.jdbcTemplate = jdbcTemplate;
        this.realtimePublisher = realtimePublisher;
    }

    /**
     * 按技能组选择负载最低、权重最高、ID 最小的在线且有余量坐席。
     * 必须在数据库事务内调用，行锁持续到工单写入提交。
     */
    public Long acquireAgentForSkillGroup(Long tenantId, Long skillGroupId) {
        if (tenantId == null || skillGroupId == null) {
            return null;
        }
        List<Long> candidates = ticketMapper.findCandidateOnlineAgentIds(tenantId, skillGroupId);
        for (Long candidateId : candidates) {
            if (tryAcquireSpecificAgent(tenantId, candidateId)) {
                return candidateId;
            }
        }
        return null;
    }

    /**
     * 锁定指定坐席并复核其是否仍激活、在线且未达最大并发容量（用于自动派单与上线/释放补派）。
     */
    public boolean tryAcquireSpecificAgent(Long tenantId, Long agentId) {
        return tryAcquireSpecificAgentInternal(tenantId, agentId, true);
    }

    /**
     * 锁定指定坐席并复核其是否激活且未达最大并发容量（用于主管/坐席指定转派与班次交接）。
     */
    public boolean tryAcquireSpecificAgentForTransfer(Long tenantId, Long agentId) {
        return tryAcquireSpecificAgentInternal(tenantId, agentId, false);
    }

    private boolean tryAcquireSpecificAgentInternal(Long tenantId, Long agentId, boolean requireOnline) {
        if (tenantId == null || agentId == null) {
            return false;
        }
        TicketMapper.AgentCapacityRow agent = ticketMapper.lockAgentForAssignment(tenantId, agentId);
        if (agent == null || !Boolean.TRUE.equals(agent.active())) {
            return false;
        }
        if ((requireOnline && !"ONLINE".equals(agent.agentStatus())) || !ASSIGNABLE_ROLES.contains(agent.role())) {
            return false;
        }
        int maxConcurrent = agent.maxConcurrentTickets() == null ? 0 : agent.maxConcurrentTickets();
        if (maxConcurrent <= 0) {
            return false;
        }
        int activeWorkload = ticketMapper.countActiveWorkloadForAgent(tenantId, agentId);
        return activeWorkload < maxConcurrent;
    }

    /**
     * D04/R04: 坐席上线或释放名额后，按优先级与等待时间自动补派其所属技能组内 QUEUED 工单，严格遵守个人跨组总容量上限。
     */
    @Transactional
    public int dispatchQueuedTicketsForAgent(Long tenantId, Long agentId) {
        if (tenantId == null || agentId == null) {
            return 0;
        }
        List<Map<String, Object>> candidates = jdbcTemplate.queryForList("""
                SELECT t.id, t.version
                FROM tkt_ticket t
                JOIN sys_group_member gm
                  ON gm.tenant_id = t.tenant_id
                 AND gm.skill_group_id = t.skill_group_id
                 AND gm.user_id = ?
                WHERE t.tenant_id = ?
                  AND t.status = 'QUEUED'
                  AND t.assignee_id IS NULL
                ORDER BY CASE t.priority
                           WHEN 'P0' THEN 0
                           WHEN 'P1' THEN 1
                           WHEN 'P2' THEN 2
                           ELSE 3
                         END ASC,
                         t.created_at ASC,
                         t.id ASC
                LIMIT 50
                """, agentId, tenantId);

        int dispatched = 0;
        for (Map<String, Object> row : candidates) {
            if (!tryAcquireSpecificAgent(tenantId, agentId)) {
                break;
            }
            Long ticketId = ((Number) row.get("id")).longValue();
            Long version = ((Number) row.get("version")).longValue();
            int updated = jdbcTemplate.update("""
                    UPDATE tkt_ticket
                    SET assignee_id = ?,
                        status = 'IN_PROGRESS',
                        owner_mode = 'HUMAN',
                        assignment_epoch = assignment_epoch + 1,
                        version = version + 1,
                        updated_at = NOW()
                    WHERE tenant_id = ?
                      AND id = ?
                      AND status = 'QUEUED'
                      AND assignee_id IS NULL
                      AND version = ?
                    """, agentId, tenantId, ticketId, version);
            if (updated == 1) {
                dispatched++;
                Ticket refreshed = ticketMapper.findByTenantAndId(tenantId, ticketId);
                if (refreshed != null) {
                    realtimePublisher.publishTicketUpdated(refreshed, "AUTO_DISPATCHED_ON_CAPACITY");
                }
            }
        }
        return dispatched;
    }

    /**
     * 查询坐席当前是否已达或超出容量（用于人工主动抢单/接管/指定转派的审计标注）。
     */
    public boolean isAgentAtOrOverCapacity(Long tenantId, Long agentId) {
        if (tenantId == null || agentId == null) {
            return false;
        }
        TicketMapper.AgentCapacityRow agent = ticketMapper.findAgentCapacity(tenantId, agentId);
        if (agent == null) {
            return false;
        }
        int maxConcurrent = agent.maxConcurrentTickets() == null ? 0 : agent.maxConcurrentTickets();
        int activeWorkload = ticketMapper.countActiveWorkloadForAgent(tenantId, agentId);
        return activeWorkload >= maxConcurrent;
    }
}
