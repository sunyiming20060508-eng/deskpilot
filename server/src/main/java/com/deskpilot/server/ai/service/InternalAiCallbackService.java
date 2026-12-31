package com.deskpilot.server.ai.service;

import com.deskpilot.server.common.exception.BusinessException;
import com.deskpilot.server.common.exception.ErrorCode;
import com.deskpilot.server.realtime.TicketRealtimePublisher;
import com.deskpilot.server.tenant.domain.SkillGroup;
import com.deskpilot.server.tenant.mapper.WorkspaceQueryMapper;
import com.deskpilot.server.ticket.domain.Ticket;
import com.deskpilot.server.ticket.domain.TicketEventLog;
import com.deskpilot.server.ticket.domain.TicketMessage;
import com.deskpilot.server.ticket.mapper.TicketEventLogMapper;
import com.deskpilot.server.ticket.mapper.TicketMapper;
import com.deskpilot.server.ticket.mapper.TicketMessageMapper;
import com.deskpilot.server.ticket.service.AgentAssignmentService;
import com.deskpilot.server.ticket.service.TicketMessageService;
import com.deskpilot.server.ticket.service.TicketStateMachine;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class InternalAiCallbackService {

    private final TicketMapper ticketMapper;
    private final TicketMessageMapper messageMapper;
    private final TicketEventLogMapper eventLogMapper;
    private final WorkspaceQueryMapper workspaceQueryMapper;
    private final TicketMessageService messageService;
    private final AgentAssignmentService agentAssignmentService;
    private final TicketRealtimePublisher realtimePublisher;
    private final ObjectMapper objectMapper;

    public InternalAiCallbackService(
            TicketMapper ticketMapper,
            TicketMessageMapper messageMapper,
            TicketEventLogMapper eventLogMapper,
            WorkspaceQueryMapper workspaceQueryMapper,
            TicketMessageService messageService,
            AgentAssignmentService agentAssignmentService,
            TicketRealtimePublisher realtimePublisher,
            ObjectMapper objectMapper
    ) {
        this.ticketMapper = ticketMapper;
        this.messageMapper = messageMapper;
        this.eventLogMapper = eventLogMapper;
        this.workspaceQueryMapper = workspaceQueryMapper;
        this.messageService = messageService;
        this.agentAssignmentService = agentAssignmentService;
        this.realtimePublisher = realtimePublisher;
        this.objectMapper = objectMapper;
    }

    public InternalTicketContext getTicketContext(Long tenantId, Long ticketId) {
        Ticket ticket = ticketMapper.findByTenantAndId(tenantId, ticketId);
        if (ticket == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "工单不存在或不属于当前租户");
        }
        List<TicketMessage> recent = new java.util.ArrayList<>(messageMapper.findRecentPublicMessages(tenantId, ticketId, 20));
        java.util.Collections.reverse(recent);
        List<SkillGroupSummary> skillGroups = workspaceQueryMapper.findSkillGroupsByTenant(tenantId).stream()
                .map(sg -> new SkillGroupSummary(sg.getGroupCode(), sg.getName(), sg.getDescription()))
                .toList();
        return new InternalTicketContext(
                ticket.getId(),
                ticket.getTenantId(),
                ticket.getTicketNo(),
                ticket.getTitle(),
                ticket.getDescription(),
                ticket.getCategory(),
                ticket.getStatus(),
                ticket.getPriority(),
                ticket.getOwnerMode(),
                ticket.getAssignmentEpoch(),
                ticket.getPendingCustomerMsgSeq(),
                ticket.getSkillGroupId(),
                ticket.getCsatScore(),
                ticket.getCsatComment(),
                Boolean.TRUE.equals(ticket.getSlaBreached()),
                ticket.getHandoffBriefJson(),
                recent,
                skillGroups
        );
    }

    public AiReplyResult handleAiReply(
            Long tenantId,
            Long ticketId,
            Long expectedEpoch,
            Long expectedMsgSeq,
            String content,
            List<Map<String, Object>> citations,
            String traceId
    ) {
        String citationsJson = (citations == null || citations.isEmpty()) ? null : toJson(citations);
        TicketMessage saved = messageService.appendAiReplyWithEpochGuard(
                tenantId, ticketId, expectedEpoch, expectedMsgSeq, content, citationsJson
        );
        boolean deliveredToCustomer = "PUBLIC".equals(saved.getVisibility());
        if (deliveredToCustomer) {
            TicketEventLog eventLog = recordEvent(
                    tenantId, ticketId, "AI_REPLIED", "AI",
                    Map.of(
                            "messageId", saved.getId(),
                            "msgSeq", saved.getMsgSeq(),
                            "traceId", traceId == null ? "" : traceId,
                            "citationCount", citations == null ? 0 : citations.size()
                    )
            );
            realtimePublisher.publishAgentEventLog(eventLog);
        }
        return new AiReplyResult(deliveredToCustomer, saved.getVisibility(), saved.getId(), saved.getMsgSeq());
    }

    @Transactional
    public AiHandoffResult handleAiHandoff(
            Long tenantId,
            Long ticketId,
            Long expectedEpoch,
            String reason,
            String intent,
            String sentiment,
            String retrievedSummary,
            String knowledgeGap,
            String suggestedSkillGroupCode,
            String traceId
    ) {
        Long locked = ticketMapper.lockByTenantAndId(tenantId, ticketId);
        if (locked == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "工单不存在或不属于当前租户");
        }
        Ticket existing = ticketMapper.findByTenantAndId(tenantId, ticketId);
        if (!"AI_AUTO".equals(existing.getOwnerMode()) || !existing.getAssignmentEpoch().equals(expectedEpoch)) {
            return new AiHandoffResult(true, existing.getStatus(), existing.getAssigneeId(), existing.getSkillGroupId());
        }

        Long targetSkillGroupId = null;
        if (suggestedSkillGroupCode != null && !suggestedSkillGroupCode.isBlank()) {
            targetSkillGroupId = ticketMapper.findSkillGroupIdByCode(tenantId, suggestedSkillGroupCode.trim());
        }
        if (targetSkillGroupId == null) {
            targetSkillGroupId = existing.getSkillGroupId();
        }

        Long assigneeId = targetSkillGroupId != null
                ? agentAssignmentService.acquireAgentForSkillGroup(tenantId, targetSkillGroupId)
                : null;
        String nextStatus = assigneeId != null ? TicketStateMachine.IN_PROGRESS : TicketStateMachine.QUEUED;

        Map<String, Object> brief = new LinkedHashMap<>();
        brief.put("reason", reason == null ? "LOW_CONFIDENCE" : reason);
        brief.put("intent", intent == null ? "" : intent);
        brief.put("sentiment", sentiment == null ? "NEUTRAL" : sentiment);
        brief.put("retrievedSummary", retrievedSummary == null ? "" : retrievedSummary);
        brief.put("knowledgeGap", knowledgeGap == null ? "" : knowledgeGap);
        brief.put("suggestedSkillGroupCode", suggestedSkillGroupCode == null ? "" : suggestedSkillGroupCode);
        brief.put("traceId", traceId == null ? "" : traceId);

        int updated = ticketMapper.handoffAiToHuman(
                tenantId, ticketId, expectedEpoch, toJson(brief), targetSkillGroupId, assigneeId, nextStatus
        );
        if (updated == 0) {
            Ticket current = ticketMapper.findByTenantAndId(tenantId, ticketId);
            return new AiHandoffResult(true, current.getStatus(), current.getAssigneeId(), current.getSkillGroupId());
        }

        TicketMessage sysMsg = messageService.insertNextSeqMessage(
                tenantId, ticketId, "SYSTEM", null, "PUBLIC",
                "已为您转接人工专家处理，交接摘要已同步坐席",
                null,
                toJson(Map.of("reason", brief.get("reason"), "traceId", brief.get("traceId")))
        );
        ticketMapper.touchOnMessage(tenantId, ticketId, false, null);

        TicketEventLog eventLog = recordEvent(tenantId, ticketId, "AI_HANDOFF", "AI", brief);
        Ticket refreshed = ticketMapper.findByTenantAndId(tenantId, ticketId);

        realtimePublisher.publishMessage(sysMsg, existing.getCustomerId());
        realtimePublisher.publishAgentEventLog(eventLog);
        realtimePublisher.publishTicketUpdated(refreshed, "AI_HANDOFF");

        return new AiHandoffResult(false, refreshed.getStatus(), refreshed.getAssigneeId(), refreshed.getSkillGroupId());
    }

    private TicketEventLog recordEvent(Long tenantId, Long ticketId, String eventType, String actorType, Map<String, Object> payload) {
        TicketEventLog entry = new TicketEventLog();
        entry.setTenantId(tenantId);
        entry.setTicketId(ticketId);
        entry.setEventType(eventType);
        entry.setActorType(actorType);
        entry.setActorId(null);
        entry.setPayloadJson(toJson(payload));
        eventLogMapper.insert(entry);
        return entry;
    }

    private String toJson(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (JsonProcessingException ex) {
            return "{}";
        }
    }

    public record InternalTicketContext(
            Long ticketId,
            Long tenantId,
            String ticketNo,
            String title,
            String description,
            String category,
            String status,
            String priority,
            String ownerMode,
            Long assignmentEpoch,
            Long pendingCustomerMsgSeq,
            Long skillGroupId,
            Integer csatScore,
            String csatComment,
            Boolean slaBreached,
            String handoffBriefJson,
            List<TicketMessage> recentMessages,
            List<SkillGroupSummary> skillGroups
    ) {
    }

    public record SkillGroupSummary(
            String groupCode,
            String name,
            String description
    ) {
    }

    public record AiReplyResult(
            boolean deliveredToCustomer,
            String visibility,
            Long messageId,
            Long msgSeq
    ) {
    }

    public record AiHandoffResult(
            boolean alreadyHuman,
            String status,
            Long assigneeId,
            Long skillGroupId
    ) {
    }
}
