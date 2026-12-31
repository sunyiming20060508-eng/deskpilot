package com.deskpilot.server.realtime;

import com.deskpilot.server.common.tx.AfterCommitExecutor;
import com.deskpilot.server.ticket.domain.TicketMessage;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.messaging.simp.SimpMessagingTemplate;

import java.util.Map;

import static org.mockito.Mockito.*;

class TicketRealtimePublisherTest {
    @ParameterizedTest
    @ValueSource(strings = {"PUBLIC", "INTERNAL_NOTE"})
    void queueGetsOnlyAnUnreadSignalAndPortalGetsOnlyPublicMessages(String visibility) {
        var broker = mock(SimpMessagingTemplate.class);
        var publisher = new TicketRealtimePublisher(broker, new AfterCommitExecutor());
        var message = new TicketMessage();
        message.setTicketId(2L);
        message.setTenantId(1L);
        message.setVisibility(visibility);
        publisher.publishMessage(message, 101L);

        var payload = Map.of("type", "MESSAGE_CREATED", "ticketId", 2L, "message", message);
        verify(broker).convertAndSend("/topic/tenant/1/agent/queue",
                Map.of("type", "UNREAD_CHANGED", "ticketId", 2L));
        verify(broker).convertAndSend("/topic/tenant/1/agent/ticket/2", payload);
        if ("PUBLIC".equals(visibility)) {
            verify(broker).convertAndSend("/topic/tenant/1/ticket/2", payload);
            verify(broker).convertAndSend("/topic/tenant/1/customer/101/queue",
                    Map.of("type", "UNREAD_CHANGED", "ticketId", 2L));
        }
        verifyNoMoreInteractions(broker);
    }
}
