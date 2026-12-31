package com.deskpilot.server.ticket.service;

import com.deskpilot.server.common.exception.BusinessException;
import com.deskpilot.server.common.exception.ErrorCode;
import com.deskpilot.server.sla.SlaEngineService;
import com.deskpilot.server.tenant.domain.SlaPolicy;
import com.deskpilot.server.ticket.domain.Ticket;
import com.deskpilot.server.ticket.mapper.TicketMapper;
import org.springframework.stereotype.Service;

import java.time.OffsetDateTime;

/**
 * 工单状态恢复与无负责人孤儿态防死锁辅助服务。
 */
@Service
public class TicketRecoveryService {

    private final TicketMapper ticketMapper;
    private final SlaEngineService slaEngineService;
    private final TicketStateMachine stateMachine;
    private final AgentAssignmentService agentAssignmentService;

    public TicketRecoveryService(
            TicketMapper ticketMapper,
            SlaEngineService slaEngineService,
            TicketStateMachine stateMachine,
            AgentAssignmentService agentAssignmentService
    ) {
        this.ticketMapper = ticketMapper;
        this.slaEngineService = slaEngineService;
        this.stateMachine = stateMachine;
        this.agentAssignmentService = agentAssignmentService;
    }

    /**
     * 审批通过执行完成或驳回后恢复工单状态：
     * - 已有人工负责人 -> IN_PROGRESS
     * - 无人工负责人且 AI_AUTO 且已执行成功 -> AI_HANDLING
     * - 其他无负责人情况（含 AI_AUTO 审批被驳回）-> 尝试分配在线坐席并切 HUMAN+IN_PROGRESS，否则 HUMAN+QUEUED
     */
    public String recoverAfterApproval(Ticket ticket, boolean executed) {
        Long tenantId = ticket.getTenantId();
        Long ticketId = ticket.getId();
        if (ticket.getAssigneeId() != null) {
            ticketMapper.updateStatus(tenantId, ticketId, TicketStateMachine.IN_PROGRESS);
            return TicketStateMachine.IN_PROGRESS;
        }
        if (executed && "AI_AUTO".equals(ticket.getOwnerMode())) {
            ticketMapper.updateStatus(tenantId, ticketId, TicketStateMachine.AI_HANDLING);
            return TicketStateMachine.AI_HANDLING;
        }
        return assignToHumanOrQueue(ticket);
    }

    /**
     * 重开已解决工单（点重开按钮或客户在 RESOLVED 下追问）：
     * - 已有人工负责人 -> IN_PROGRESS
     * - 无人工负责人（如原为 AI_AUTO 闭环）-> 尝试分配在线坐席并切 HUMAN+IN_PROGRESS，否则 HUMAN+QUEUED
     * - 若尚未违约且 resolve_due_at 未到期，恢复 SLA 监控
     */
    public String reopenTicket(Ticket ticket) {
        if (!TicketStateMachine.RESOLVED.equals(ticket.getStatus())) {
            throw new BusinessException(
                    ErrorCode.CONFLICT,
                    "仅已解决状态的工单支持重开，当前状态: " + ticket.getStatus()
            );
        }
        Long tenantId = ticket.getTenantId();
        Long ticketId = ticket.getId();
        String nextStatus;
        if (ticket.getAssigneeId() != null
                && agentAssignmentService.tryAcquireSpecificAgent(tenantId, ticket.getAssigneeId())) {
            nextStatus = TicketStateMachine.IN_PROGRESS;
            stateMachine.validateTransition(ticket.getStatus(), nextStatus);
            ticketMapper.updateStatus(tenantId, ticketId, nextStatus);
        } else {
            Long assigneeId = ticket.getSkillGroupId() != null
                    ? agentAssignmentService.acquireAgentForSkillGroup(tenantId, ticket.getSkillGroupId())
                    : null;
            nextStatus = assigneeId != null ? TicketStateMachine.IN_PROGRESS : TicketStateMachine.QUEUED;
            stateMachine.validateTransition(ticket.getStatus(), nextStatus);
            ticketMapper.reopenOrAssignToHuman(tenantId, ticketId, assigneeId, nextStatus);
        }

        if (!Boolean.TRUE.equals(ticket.getSlaBreached())
                && ticket.getResolveDueAt() != null
                && ticket.getResolveDueAt().isAfter(OffsetDateTime.now())) {
            Ticket refreshed = ticketMapper.findByTenantAndId(tenantId, ticketId);
            if (refreshed != null) {
                SlaPolicy policy = ticketMapper.findActiveSlaPolicy(tenantId, refreshed.getPriority());
                slaEngineService.registerTicketSla(refreshed, policy);
            }
        }
        return nextStatus;
    }

    /**
     * 客户在 WAITING_CUSTOMER 状态下回复时的目标状态分流。
     */
    public String resolveStatusOnCustomerReply(Ticket ticket) {
        if (ticket.getAssigneeId() != null) {
            return TicketStateMachine.IN_PROGRESS;
        }
        if ("AI_AUTO".equals(ticket.getOwnerMode())) {
            return TicketStateMachine.AI_HANDLING;
        }
        return TicketStateMachine.QUEUED;
    }

    private String assignToHumanOrQueue(Ticket ticket) {
        Long assigneeId = ticket.getSkillGroupId() != null
                ? agentAssignmentService.acquireAgentForSkillGroup(ticket.getTenantId(), ticket.getSkillGroupId())
                : null;
        String nextStatus = assigneeId != null ? TicketStateMachine.IN_PROGRESS : TicketStateMachine.QUEUED;
        ticketMapper.reopenOrAssignToHuman(ticket.getTenantId(), ticket.getId(), assigneeId, nextStatus);
        return nextStatus;
    }
}
