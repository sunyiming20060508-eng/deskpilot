package com.deskpilot.server.realtime;

import com.deskpilot.server.admin.service.AdminOrganizationService.AccountAccessChanged;
import com.deskpilot.server.security.JwtTokenProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.support.TransactionTemplate;
import com.deskpilot.server.security.Role;
import com.deskpilot.server.security.TenantPrincipal;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.messaging.converter.MappingJackson2MessageConverter;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.messaging.simp.stomp.StompFrameHandler;
import org.springframework.messaging.simp.stomp.StompHeaders;
import org.springframework.messaging.simp.stomp.StompSession;
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.messaging.WebSocketStompClient;

import java.lang.reflect.Type;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class NativeWebSocketStompIntegrationTest {

    @LocalServerPort
    private int port;

    @Autowired
    private JwtTokenProvider jwtTokenProvider;

    @Autowired
    private SimpMessagingTemplate messagingTemplate;

    @Autowired
    private ApplicationEventPublisher events;

    @Autowired
    private TransactionTemplate transactions;

    @Test
    void nativeWebSocketEndpointShouldConnectWithJwtAndReceiveAgentQueueMessage() throws Exception {
        String agentJwt = jwtTokenProvider.createToken(
                new TenantPrincipal(103L, 1L, "yunfan", "agent_chen", "陈思源", Role.AGENT)
        );

        WebSocketStompClient stompClient = new WebSocketStompClient(new StandardWebSocketClient());
        stompClient.setMessageConverter(new MappingJackson2MessageConverter());

        StompHeaders connectHeaders = new StompHeaders();
        connectHeaders.add("Authorization", "Bearer " + agentJwt);

        String wsUrl = "ws://127.0.0.1:" + port + "/ws";
        StompSession session = stompClient
                .connectAsync(wsUrl, new WebSocketHttpHeaders(), connectHeaders, new StompSessionHandlerAdapter() {})
                .get(5, TimeUnit.SECONDS);

        try {
            assertThat(session.isConnected()).isTrue();

            CompletableFuture<Map<?, ?>> received = new CompletableFuture<>();
            session.subscribe("/topic/tenant/1/agent/queue", new StompFrameHandler() {
                @Override
                public Type getPayloadType(StompHeaders headers) {
                    return Map.class;
                }

                @Override
                public void handleFrame(StompHeaders headers, Object payload) {
                    received.complete((Map<?, ?>) payload);
                }
            });

            Thread.sleep(200);
            messagingTemplate.convertAndSend(
                    "/topic/tenant/1/agent/queue",
                    Map.of("type", "WS_PROBE", "ticketId", 1001)
            );

            Map<?, ?> body = received.get(5, TimeUnit.SECONDS);
            assertThat(body.get("type")).isEqualTo("WS_PROBE");

            transactions.executeWithoutResult(status -> events.publishEvent(new AccountAccessChanged(1L, 103L)));
            org.awaitility.Awaitility.await().atMost(5, TimeUnit.SECONDS).until(() -> !session.isConnected());
        } finally {
            if (session.isConnected()) session.disconnect();
            stompClient.stop();
        }
    }
}
