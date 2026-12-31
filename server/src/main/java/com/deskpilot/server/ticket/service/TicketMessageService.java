package com.deskpilot.server.ticket.service;

import com.deskpilot.server.common.exception.BusinessException;
import com.deskpilot.server.common.exception.ErrorCode;
import com.deskpilot.server.common.idempotency.IdempotencyService;
import com.deskpilot.server.outbox.service.OutboxService;
import com.deskpilot.server.realtime.TicketRealtimePublisher;
import com.deskpilot.server.security.TenantContext;
import com.deskpilot.server.security.TenantPrincipal;
import com.deskpilot.server.sla.SlaEngineService;
import com.deskpilot.server.ticket.domain.Ticket;
import com.deskpilot.server.ticket.domain.TicketEventLog;
import com.deskpilot.server.ticket.domain.TicketMessage;
import com.deskpilot.server.ticket.mapper.TicketEventLogMapper;
import com.deskpilot.server.ticket.mapper.TicketMapper;
import com.deskpilot.server.ticket.mapper.TicketMessageMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class TicketMessageService {

    private final TicketMapper ticketMapper;
    private final TicketMessageMapper messageMapper;
    private final TicketEventLogMapper eventLogMapper;
    private final TicketStateMachine stateMachine;
    private final TicketRecoveryService ticketRecoveryService;
    private final IdempotencyService idempotencyService;
    private final OutboxService outboxService;
    private final SlaEngineService slaEngineService;
    private final TicketRealtimePublisher realtimePublisher;
    private final ObjectMapper objectMapper;
    private final Counter aiRaceDroppedCounter;

    public TicketMessageService(
            TicketMapper ticketMapper,
            TicketMessageMapper messageMapper,
            TicketEventLogMapper eventLogMapper,
            TicketStateMachine stateMachine,
            TicketRecoveryService ticketRecoveryService,
            IdempotencyService idempotencyService,
            OutboxService outboxService,
            SlaEngineService slaEngineService,
            TicketRealtimePublisher realtimePublisher,
            ObjectMapper objectMapper,
            MeterRegistry meterRegistry
    ) {
        this.ticketMapper = ticketMapper;
        this.messageMapper = messageMapper;
        this.eventLogMapper = eventLogMapper;
        this.stateMachine = stateMachine;
        this.ticketRecoveryService = ticketRecoveryService;
        this.idempotencyService = idempotencyService;
        this.outboxService = outboxService;
        this.slaEngineService = slaEngineService;
        this.realtimePublisher = realtimePublisher;
        this.objectMapper = objectMapper;
        this.aiRaceDroppedCounter = Counter.builder("deskpilot_ai_race_dropped_total")
                .description("AI replies downgraded to COPILOT_DRAFT due to assignment_epoch mismatch")
                .register(meterRegistry);
    }

    public List<TicketMessage> listCustomerMessages(Long ticketId, long afterSeq) {
        TenantPrincipal principal = TenantContext.require();
        Ticket ticket = ticketMapper.findByTenantCustomerAndId(principal.tenantId(), principal.userId(), ticketId);
        if (ticket == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "工单不存在或无权访问");
        }
        return messageMapper.findPublicAfterSeq(principal.tenantId(), ticketId, Math.max(0, afterSeq));
    }

    public List<TicketMessage> listAgentMessages(Long ticketId, long afterSeq) {
        Long tenantId = TenantContext.requireTenantId();
        Ticket ticket = ticketMapper.findByTenantAndId(tenantId, ticketId);
        if (ticket == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "工单不存在或不属于当前租户");
        }
        return messageMapper.findAllAfterSeq(tenantId, ticketId, Math.max(0, afterSeq));
    }

    @Transactional
    public TicketMessage sendCustomerMessage(Long ticketId, String content) {
        return sendCustomerMessage(ticketId, content, null);
    }

    @Transactional
    public TicketMessage sendCustomerMessage(Long ticketId, String content, String clientRequestId) {
        TenantPrincipal principal = TenantContext.require();
        Long lockedId = ticketMapper.lockByTenantAndId(principal.tenantId(), ticketId);
        if (lockedId == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "工单不存在或无权访问");
        }
        String reqHash = idempotencyService.hashPayload("CUSTOMER|" + ticketId + "|" + (content == null ? "" : content.trim()));
        Long existingMsgId = idempotencyService.checkExisting(
                principal.tenantId(), principal.userId(), "SEND_CUSTOMER_MESSAGE", clientRequestId, reqHash
        );
        if (existingMsgId != null) {
            TicketMessage existing = messageMapper.findById(existingMsgId);
            if (existing != null) {
                return existing;
            }
        }
        Ticket ticket = ticketMapper.findByTenantCustomerAndId(principal.tenantId(), principal.userId(), ticketId);
        if (ticket == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "工单不存在或无权访问");
        }
        stateMachine.assertNotClosed(ticket.getStatus());

        String nextStatus = null;
        boolean reopenedFromResolved = false;
        String reopenedStatus = null;
        if (TicketStateMachine.WAITING_CUSTOMER.equals(ticket.getStatus())) {
            String target = ticketRecoveryService.resolveStatusOnCustomerReply(ticket);
            stateMachine.validateTransition(ticket.getStatus(), target);
            nextStatus = target;
        } else if (TicketStateMachine.RESOLVED.equals(ticket.getStatus())) {
            reopenedStatus = ticketRecoveryService.reopenTicket(ticket);
            reopenedFromResolved = true;
        }

        TicketMessage saved = insertNextSeqMessage(
                principal.tenantId(), ticketId, "CUSTOMER", principal.userId(), "PUBLIC", content, null, null
        );
        idempotencyService.record(
                principal.tenantId(), principal.userId(), "SEND_CUSTOMER_MESSAGE", clientRequestId, reqHash, saved.getId()
        );
        ticketMapper.touchOnMessage(principal.tenantId(), ticketId, false, nextStatus);
        if ("AI_AUTO".equals(ticket.getOwnerMode())
                && !reopenedFromResolved
                && !TicketStateMachine.WAITING_APPROVAL.equals(ticket.getStatus())) {
            ticketMapper.markPendingAiTurn(principal.tenantId(), ticketId, saved.getMsgSeq());
        }

        Map<String, Object> outboxPayload = new LinkedHashMap<>();
        outboxPayload.put("ticketId", ticketId);
        outboxPayload.put("messageId", saved.getId());
        outboxPayload.put("msgSeq", saved.getMsgSeq());
        outboxPayload.put("triggerMsgSeq", saved.getMsgSeq());
        outboxPayload.put("senderType", "CUSTOMER");
        outboxPayload.put("visibility", "PUBLIC");
        outboxService.appendEvent(principal.tenantId(), "TICKET", ticketId, "MESSAGE_CREATED", outboxPayload);

        realtimePublisher.publishMessage(saved, ticket.getCustomerId());
        if (reopenedFromResolved) {
            TicketEventLog reopenLog = new TicketEventLog();
            reopenLog.setTenantId(principal.tenantId());
            reopenLog.setTicketId(ticketId);
            reopenLog.setEventType("TICKET_REOPENED");
            reopenLog.setActorType("CUSTOMER");
            reopenLog.setActorId(principal.userId());
            try {
                reopenLog.setPayloadJson(objectMapper.writeValueAsString(Map.of(
                        "fromStatus", TicketStateMachine.RESOLVED,
                        "toStatus", reopenedStatus,
                        "trigger", "CUSTOMER_MESSAGE"
                )));
            } catch (JsonProcessingException ex) {
                reopenLog.setPayloadJson("{}");
            }
            eventLogMapper.insert(reopenLog);
            realtimePublisher.publishAgentEventLog(reopenLog);
            Ticket updated = ticketMapper.findByTenantAndId(principal.tenantId(), ticketId);
            if (updated != null) {
                realtimePublisher.publishTicketUpdated(updated, "TICKET_REOPENED");
            }
        } else if (nextStatus != null) {
            Ticket updated = ticketMapper.findByTenantAndId(principal.tenantId(), ticketId);
            if (updated != null) {
                realtimePublisher.publishTicketUpdated(updated, "CUSTOMER_REPLIED");
            }
        }
        return saved;
    }

    @Transactional
    public TicketMessage sendAgentMessage(Long ticketId, String visibility, String content, boolean waitCustomer) {
        return sendAgentMessage(ticketId, visibility, content, waitCustomer, null);
    }

    @Transactional
    public TicketMessage sendAgentMessage(
            Long ticketId,
            String visibility,
            String content,
            boolean waitCustomer,
            String clientRequestId
    ) {
        TenantPrincipal principal = TenantContext.require();
        String normalizedVis = (visibility == null || visibility.isBlank()) ? "PUBLIC" : visibility.trim().toUpperCase();
        if (!"PUBLIC".equals(normalizedVis) && !"INTERNAL_NOTE".equals(normalizedVis)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "非法消息可见性，仅允许 PUBLIC 或 INTERNAL_NOTE");
        }

        Long lockedId = ticketMapper.lockByTenantAndId(principal.tenantId(), ticketId);
        if (lockedId == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "工单不存在或不属于当前租户");
        }
        String reqHash = idempotencyService.hashPayload(
                "AGENT|" + ticketId + "|" + normalizedVis + "|" + waitCustomer + "|" + (content == null ? "" : content.trim())
        );
        Long existingMsgId = idempotencyService.checkExisting(
                principal.tenantId(), principal.userId(), "SEND_AGENT_MESSAGE", clientRequestId, reqHash
        );
        if (existingMsgId != null) {
            TicketMessage existing = messageMapper.findById(existingMsgId);
            if (existing != null) {
                return existing;
            }
        }
        Ticket ticket = ticketMapper.findByTenantAndId(principal.tenantId(), ticketId);
        stateMachine.assertNotClosed(ticket.getStatus());

        boolean isPublic = "PUBLIC".equals(normalizedVis);
        boolean autoTookOver = false;
        TicketEventLog takeoverLog = null;
        String effectiveStatus = ticket.getStatus();
        if (isPublic && "AI_AUTO".equals(ticket.getOwnerMode()) && !stateMachine.isTerminal(ticket.getStatus())) {
            Long effectiveAssigneeId = ticket.getAssigneeId() != null ? ticket.getAssigneeId() : principal.userId();
            int updated = ticketMapper.takeoverFromAi(principal.tenantId(), ticketId, effectiveAssigneeId);
            if (updated == 1) {
                autoTookOver = true;
                effectiveStatus = TicketStateMachine.IN_PROGRESS;
                Ticket refreshedAfterTakeover = ticketMapper.findByTenantAndId(principal.tenantId(), ticketId);
                Map<String, Object> takeoverPayload = new LinkedHashMap<>();
                takeoverPayload.put("assigneeId", effectiveAssigneeId);
                takeoverPayload.put("previousEpoch", ticket.getAssignmentEpoch());
                takeoverPayload.put(
                        "assignmentEpoch",
                        refreshedAfterTakeover != null ? refreshedAfterTakeover.getAssignmentEpoch() : ticket.getAssignmentEpoch() + 1
                );
                takeoverPayload.put("trigger", "AGENT_PUBLIC_REPLY");

                takeoverLog = new TicketEventLog();
                takeoverLog.setTenantId(principal.tenantId());
                takeoverLog.setTicketId(ticketId);
                takeoverLog.setEventType("HUMAN_TAKEOVER");
                takeoverLog.setActorType("AGENT");
                takeoverLog.setActorId(principal.userId());
                try {
                    takeoverLog.setPayloadJson(objectMapper.writeValueAsString(takeoverPayload));
                } catch (JsonProcessingException ex) {
                    takeoverLog.setPayloadJson("{}");
                }
                eventLogMapper.insert(takeoverLog);
                outboxService.appendEvent(principal.tenantId(), "TICKET", ticketId, "TICKET_TAKEOVER", takeoverPayload);
            }
        }

        String nextStatus = null;
        if (isPublic && waitCustomer && stateMachine.canTransition(effectiveStatus, TicketStateMachine.WAITING_CUSTOMER)) {
            nextStatus = TicketStateMachine.WAITING_CUSTOMER;
        }

        TicketMessage saved = insertNextSeqMessage(
                principal.tenantId(), ticketId, "AGENT", principal.userId(), normalizedVis, content, null, null
        );
        idempotencyService.record(
                principal.tenantId(), principal.userId(), "SEND_AGENT_MESSAGE", clientRequestId, reqHash, saved.getId()
        );
        ticketMapper.touchOnMessage(principal.tenantId(), ticketId, isPublic, nextStatus);

        if (isPublic && ticket.getFirstRespondedAt() == null) {
            slaEngineService.clearFrt(principal.tenantId(), ticketId);
        }

        Map<String, Object> outboxPayload = new LinkedHashMap<>();
        outboxPayload.put("ticketId", ticketId);
        outboxPayload.put("messageId", saved.getId());
        outboxPayload.put("msgSeq", saved.getMsgSeq());
        outboxPayload.put("senderType", "AGENT");
        outboxPayload.put("visibility", normalizedVis);
        outboxService.appendEvent(principal.tenantId(), "TICKET", ticketId, "MESSAGE_CREATED", outboxPayload);

        realtimePublisher.publishMessage(saved, ticket.getCustomerId());
        if (takeoverLog != null) {
            realtimePublisher.publishAgentEventLog(takeoverLog);
        }
        if (nextStatus != null || autoTookOver) {
            Ticket updated = ticketMapper.findByTenantAndId(principal.tenantId(), ticketId);
            if (updated != null) {
                realtimePublisher.publishTicketUpdated(updated, nextStatus != null ? "WAITING_CUSTOMER" : "HUMAN_TAKEOVER");
            }
        }
        return saved;
    }

    /**
     * Phase 3 AI 回调复用入口：严格按 assignment_epoch 防撞车。
     * 若期间工单被人工接管/转派，拒绝推送给客户并降级落库为 COPILOT_DRAFT，同时递增 deskpilot_ai_race_dropped_total。
     */
    @Transactional
    public TicketMessage appendAiReplyWithEpochGuard(
            Long tenantId,
            Long ticketId,
            Long expectedEpoch,
            Long expectedMsgSeq,
            String content,
            String citationsJson
    ) {
        if (expectedMsgSeq == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "expectedMsgSeq 不能为空");
        }
        Long lockedId = ticketMapper.lockByTenantAndId(tenantId, ticketId);
        if (lockedId == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "工单不存在或不属于当前租户");
        }
        Ticket ticket = ticketMapper.findByTenantAndId(tenantId, ticketId);
        stateMachine.assertNotClosed(ticket.getStatus());

        int guardedRows = ticketMapper.guardAiReplyByEpochAndTurn(tenantId, ticketId, expectedEpoch, expectedMsgSeq);
        if (guardedRows == 1) {
            TicketMessage saved = insertNextSeqMessage(
                    tenantId, ticketId, "AI", null, "PUBLIC", content, citationsJson,
                    "{\"expectedEpoch\":" + expectedEpoch
                            + (expectedMsgSeq != null ? ",\"expectedMsgSeq\":" + expectedMsgSeq : "")
                            + ",\"downgraded\":false}"
            );
            slaEngineService.clearFrt(tenantId, ticketId);
            realtimePublisher.publishMessage(saved, ticket.getCustomerId());
            Ticket refreshed = ticketMapper.findByTenantAndId(tenantId, ticketId);
            if (refreshed != null) {
                realtimePublisher.publishTicketUpdated(refreshed, "AI_REPLIED");
            }
            return saved;
        }

        // Epoch or turn mismatch, or human already took over -> downgrade to COPILOT_DRAFT (agent-only)
        aiRaceDroppedCounter.increment();
        TicketMessage draft = insertNextSeqMessage(
                tenantId, ticketId, "AI", null, "COPILOT_DRAFT", content, citationsJson,
                "{\"expectedEpoch\":" + expectedEpoch
                        + ",\"actualEpoch\":" + ticket.getAssignmentEpoch()
                        + (expectedMsgSeq != null ? ",\"expectedMsgSeq\":" + expectedMsgSeq : "")
                        + (ticket.getPendingCustomerMsgSeq() != null ? ",\"actualPendingMsgSeq\":" + ticket.getPendingCustomerMsgSeq() : "")
                        + ",\"ownerMode\":\"" + ticket.getOwnerMode() + "\",\"downgraded\":true}"
        );
        realtimePublisher.publishMessage(draft, ticket.getCustomerId());
        return draft;
    }

    public TicketMessage insertNextSeqMessage(
            Long tenantId,
            Long ticketId,
            String senderType,
            Long senderId,
            String visibility,
            String content,
            String citationsJson,
            String metadataJson
    ) {
        long nextSeq = messageMapper.findMaxMsgSeq(ticketId) + 1;
        TicketMessage msg = new TicketMessage();
        msg.setTenantId(tenantId);
        msg.setTicketId(ticketId);
        msg.setMsgSeq(nextSeq);
        msg.setSenderType(senderType);
        msg.setSenderId(senderId);
        msg.setVisibility(visibility);
        msg.setContent(content);
        msg.setCitationsJson(citationsJson);
        msg.setMetadataJson(metadataJson);
        messageMapper.insert(msg);
        return messageMapper.findById(msg.getId());
    }
}
