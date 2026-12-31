package com.deskpilot.server.realtime;

import com.deskpilot.server.common.tx.AfterCommitExecutor;
import com.deskpilot.server.ticket.domain.Ticket;
import com.deskpilot.server.ticket.domain.TicketEventLog;
import com.deskpilot.server.ticket.domain.TicketMessage;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

@Component
public class TicketRealtimePublisher {

    private final SimpMessagingTemplate messagingTemplate;
    private final AfterCommitExecutor afterCommitExecutor;

    public TicketRealtimePublisher(
            SimpMessagingTemplate messagingTemplate,
            AfterCommitExecutor afterCommitExecutor
    ) {
        this.messagingTemplate = messagingTemplate;
        this.afterCommitExecutor = afterCommitExecutor;
    }

    public void publishMessage(TicketMessage message, Long customerId) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", "MESSAGE_CREATED");
        payload.put("ticketId", message.getTicketId());
        payload.put("message", message);

        Long tenantId = message.getTenantId();
        Long ticketId = message.getTicketId();
        boolean isPublic = "PUBLIC".equals(message.getVisibility());

        // A message need not change ticket status. Notify the queue without broadcasting its content.
        publishQueueEvent(tenantId, "UNREAD_CHANGED", Map.of("ticketId", ticketId));
        afterCommitExecutor.run(() -> {
            // Agent channel always receives PUBLIC, INTERNAL_NOTE, COPILOT_DRAFT
            messagingTemplate.convertAndSend(agentTicketTopic(tenantId, ticketId), payload);
            // Customer channel strictly receives PUBLIC only
            if (isPublic) {
                messagingTemplate.convertAndSend(publicTicketTopic(tenantId, ticketId), payload);
                if (customerId != null) {
                    messagingTemplate.convertAndSend("/topic/tenant/" + tenantId + "/customer/" + customerId + "/queue",
                            Map.of("type", "UNREAD_CHANGED", "ticketId", ticketId));
                }
            }
        });
    }

    public void publishTicketUpdated(Ticket ticket, String reason) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", "TICKET_UPDATED");
        payload.put("reason", reason);
        payload.put("ticketId", ticket.getId());
        payload.put("status", ticket.getStatus());
        payload.put("priority", ticket.getPriority());
        payload.put("ownerMode", ticket.getOwnerMode());
        payload.put("assignmentEpoch", ticket.getAssignmentEpoch());
        payload.put("version", ticket.getVersion());
        payload.put("assigneeId", ticket.getAssigneeId());
        payload.put("assigneeName", ticket.getAssigneeName());
        payload.put("skillGroupId", ticket.getSkillGroupId());
        payload.put("skillGroupName", ticket.getSkillGroupName());
        payload.put("slaWarned", ticket.getSlaWarned());
        payload.put("slaBreached", ticket.getSlaBreached());
        payload.put("slaEscalated", ticket.getSlaEscalated());

        Long tenantId = ticket.getTenantId();
        Long ticketId = ticket.getId();
        afterCommitExecutor.run(() -> {
            messagingTemplate.convertAndSend(publicTicketTopic(tenantId, ticketId), payload);
            messagingTemplate.convertAndSend(agentTicketTopic(tenantId, ticketId), payload);
            messagingTemplate.convertAndSend(agentQueueTopic(tenantId), payload);
        });
    }

    public void publishAgentEventLog(TicketEventLog eventLog) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", "EVENT_LOG");
        payload.put("ticketId", eventLog.getTicketId());
        payload.put("event", eventLog);
        Long tenantId = eventLog.getTenantId();
        Long ticketId = eventLog.getTicketId();
        afterCommitExecutor.run(() ->
                messagingTemplate.convertAndSend(agentTicketTopic(tenantId, ticketId), payload)
        );
    }

    public void publishQueueAlert(Long tenantId, Long ticketId, String alertType, Map<String, Object> extra) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", alertType);
        payload.put("ticketId", ticketId);
        if (extra != null) {
            payload.putAll(extra);
        }
        afterCommitExecutor.run(() -> {
            messagingTemplate.convertAndSend(agentQueueTopic(tenantId), payload);
            messagingTemplate.convertAndSend(agentTicketTopic(tenantId, ticketId), payload);
        });
    }

    public void publishQueueEvent(Long tenantId, String eventType, Map<String, Object> extra) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", eventType);
        if (extra != null) {
            payload.putAll(extra);
        }
        afterCommitExecutor.run(() ->
                messagingTemplate.convertAndSend(agentQueueTopic(tenantId), payload)
        );
    }

    public static String publicTicketTopic(Long tenantId, Long ticketId) {
        return "/topic/tenant/" + tenantId + "/ticket/" + ticketId;
    }

    public static String agentTicketTopic(Long tenantId, Long ticketId) {
        return "/topic/tenant/" + tenantId + "/agent/ticket/" + ticketId;
    }

    public static String agentQueueTopic(Long tenantId) {
        return "/topic/tenant/" + tenantId + "/agent/queue";
    }
}
