package com.deskpilot.server.ai.service;

import com.deskpilot.server.config.DeskPilotProperties;
import com.deskpilot.server.realtime.TicketRealtimePublisher;
import com.deskpilot.server.ticket.domain.Ticket;
import com.deskpilot.server.ticket.domain.TicketEventLog;
import com.deskpilot.server.ticket.domain.TicketMessage;
import com.deskpilot.server.ticket.mapper.TicketEventLogMapper;
import com.deskpilot.server.ticket.mapper.TicketMapper;
import com.deskpilot.server.ticket.service.AgentAssignmentService;
import com.deskpilot.server.ticket.service.TicketMessageService;
import com.deskpilot.server.ticket.service.TicketStateMachine;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class AiDegradeWatchdogService {

    private static final Logger log = LoggerFactory.getLogger(AiDegradeWatchdogService.class);

    private final TicketMapper ticketMapper;
    private final TicketEventLogMapper eventLogMapper;
    private final TicketMessageService messageService;
    private final AgentAssignmentService agentAssignmentService;
    private final TicketRealtimePublisher realtimePublisher;
    private final DeskPilotProperties properties;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;
    private final Counter degradeCounter;

    public AiDegradeWatchdogService(
            TicketMapper ticketMapper,
            TicketEventLogMapper eventLogMapper,
            TicketMessageService messageService,
            AgentAssignmentService agentAssignmentService,
            TicketRealtimePublisher realtimePublisher,
            DeskPilotProperties properties,
            ObjectMapper objectMapper,
            TransactionTemplate transactionTemplate,
            MeterRegistry meterRegistry
    ) {
        this.ticketMapper = ticketMapper;
        this.eventLogMapper = eventLogMapper;
        this.messageService = messageService;
        this.agentAssignmentService = agentAssignmentService;
        this.realtimePublisher = realtimePublisher;
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.transactionTemplate = transactionTemplate;
        this.degradeCounter = Counter.builder("deskpilot_ai_degrade_total")
                .description("Total AI_HANDLING tickets automatically degraded to human queue")
                .register(meterRegistry);
    }

    @Scheduled(fixedDelay = 10000)
    public void scheduledWatchdog() {
        try {
            long timeoutSec = Math.max(5L, properties.getAiEngine().getTriageTimeoutSeconds());
            degradeTimedOutAiTickets(Duration.ofSeconds(timeoutSec));
        } catch (Exception ex) {
            log.warn("AI degrade watchdog tick failed: {}", ex.getMessage());
        }
    }

    public int degradeTimedOutAiTickets(Duration timeout) {
        OffsetDateTime cutoff = OffsetDateTime.now().minus(timeout);
        List<Ticket> timedOut = ticketMapper.findTimedOutAiTickets(cutoff);
        int degraded = 0;

        for (Ticket ticket : timedOut) {
            Boolean didDegrade = transactionTemplate.execute(txStatus -> {
                Long locked = ticketMapper.lockByTenantAndId(ticket.getTenantId(), ticket.getId());
                if (locked == null) {
                    return false;
                }
                Ticket current = ticketMapper.findByTenantAndId(ticket.getTenantId(), ticket.getId());
                OffsetDateTime turnStart = current != null && current.getAiTurnStartedAt() != null
                        ? current.getAiTurnStartedAt()
                        : (current != null ? current.getUpdatedAt() : null);
                if (current == null || !"AI_AUTO".equals(current.getOwnerMode())
                        || !TicketStateMachine.AI_HANDLING.equals(current.getStatus())
                        || current.getPendingCustomerMsgSeq() == null
                        || (turnStart != null && turnStart.isAfter(cutoff))) {
                    return false;
                }

                Long assigneeId = current.getSkillGroupId() != null
                        ? agentAssignmentService.acquireAgentForSkillGroup(current.getTenantId(), current.getSkillGroupId())
                        : null;
                String nextStatus = assigneeId != null ? TicketStateMachine.IN_PROGRESS : TicketStateMachine.QUEUED;

                Map<String, Object> brief = new LinkedHashMap<>();
                brief.put("reason", "AI_ENGINE_UNAVAILABLE");
                brief.put("intent", current.getCategory());
                brief.put("sentiment", "NEUTRAL");
                brief.put("retrievedSummary", "AI 引擎响应超时，已由守护进程自动降级转人工处理。");
                brief.put("knowledgeGap", "AI_TIMEOUT_DEGRADED");

                int updated = ticketMapper.handoffAiToHuman(
                        current.getTenantId(),
                        current.getId(),
                        current.getAssignmentEpoch(),
                        toJson(brief),
                        current.getSkillGroupId(),
                        assigneeId,
                        nextStatus
                );
                if (updated == 0) {
                    return false;
                }

                TicketMessage sysMsg = messageService.insertNextSeqMessage(
                        current.getTenantId(),
                        current.getId(),
                        "SYSTEM",
                        null,
                        "PUBLIC",
                        "智能分流繁忙，已自动为您转接人工坐席队列，请稍候。",
                        null,
                        "{\"reason\":\"AI_ENGINE_UNAVAILABLE\"}"
                );
                ticketMapper.touchOnMessage(current.getTenantId(), current.getId(), false, null);

                TicketEventLog eventLog = new TicketEventLog();
                eventLog.setTenantId(current.getTenantId());
                eventLog.setTicketId(current.getId());
                eventLog.setEventType("AI_DEGRADED_TO_HUMAN");
                eventLog.setActorType("SYSTEM");
                eventLog.setActorId(null);
                eventLog.setPayloadJson(toJson(brief));
                eventLogMapper.insert(eventLog);

                Ticket refreshed = ticketMapper.findByTenantAndId(current.getTenantId(), current.getId());
                realtimePublisher.publishMessage(sysMsg, current.getCustomerId());
                realtimePublisher.publishAgentEventLog(eventLog);
                realtimePublisher.publishTicketUpdated(refreshed, "AI_DEGRADED_TO_HUMAN");
                return true;
            });
            if (Boolean.TRUE.equals(didDegrade)) {
                degradeCounter.increment();
                degraded++;
            }
        }
        return degraded;
    }

    private String toJson(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (JsonProcessingException ex) {
            return "{}";
        }
    }
}
