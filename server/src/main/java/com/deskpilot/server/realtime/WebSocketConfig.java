package com.deskpilot.server.realtime;

import com.deskpilot.server.admin.service.AdminOrganizationService.AccountAccessChanged;
import com.deskpilot.server.config.DeskPilotProperties;
import com.deskpilot.server.security.TenantPrincipal;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.config.annotation.WebSocketTransportRegistration;
import org.springframework.web.socket.handler.WebSocketHandlerDecorator;
import org.springframework.context.annotation.Configuration;
import org.springframework.boot.task.ThreadPoolTaskSchedulerBuilder;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;

import java.io.IOException;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

@Configuration
@EnableWebSocketMessageBroker
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {

    private static final Logger log = LoggerFactory.getLogger(WebSocketConfig.class);
    private final Set<WebSocketSession> connections = ConcurrentHashMap.newKeySet();

    @Override
    public void configureWebSocketTransport(WebSocketTransportRegistration registration) {
        registration.addDecoratorFactory(handler -> new WebSocketHandlerDecorator(handler) {
            @Override
            public void afterConnectionEstablished(WebSocketSession session) throws Exception {
                super.afterConnectionEstablished(session);
                connections.add(session);
            }

            @Override
            public void afterConnectionClosed(WebSocketSession session, CloseStatus status) throws Exception {
                connections.remove(session);
                super.afterConnectionClosed(session, status);
            }
        });
    }

    // The simple broker keeps existing subscriptions until the socket closes.
    @TransactionalEventListener
    public void disconnectChangedAccount(AccountAccessChanged change) {
        for (WebSocketSession socket : connections) {
            Object account = socket.getAttributes().get(TenantPrincipal.class.getName());
            if (account instanceof TenantPrincipal p && p.tenantId().equals(change.tenantId())
                    && p.userId().equals(change.userId())) {
                try {
                    socket.close(CloseStatus.POLICY_VIOLATION);
                } catch (IOException ex) {
                    log.warn("Failed to close account connection {}", socket.getId(), ex);
                }
            }
        }
    }

    private final StompAuthChannelInterceptor authChannelInterceptor;
    private final DeskPilotProperties properties;

    public WebSocketConfig(StompAuthChannelInterceptor authChannelInterceptor, DeskPilotProperties properties) {
        this.authChannelInterceptor = authChannelInterceptor;
        this.properties = properties;
    }

    @Override
    public void configureMessageBroker(MessageBrokerRegistry registry) {
        registry.enableSimpleBroker("/topic").setTaskScheduler(webSocketHeartbeatScheduler()).setHeartbeatValue(new long[]{15000, 15000});
        registry.setApplicationDestinationPrefixes("/app");
    }

    @Bean("taskScheduler")
    @Primary
    public ThreadPoolTaskScheduler taskScheduler(ThreadPoolTaskSchedulerBuilder builder) {
        return builder.build();
    }

    @Bean
    public ThreadPoolTaskScheduler webSocketHeartbeatScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(2);
        scheduler.setThreadNamePrefix("deskpilot-ws-heartbeat-");
        return scheduler;
    }

    @Scheduled(fixedDelay = 30000)
    public void disconnectExpiredConnections() {
        for (WebSocketSession socket : connections) {
            Object expiry = socket.getAttributes().get(StompAuthChannelInterceptor.ATTR_TOKEN_EXPIRES_AT);
            if (expiry instanceof java.time.Instant instant && !java.time.Instant.now().isBefore(instant)) {
                try {
                    socket.close(CloseStatus.POLICY_VIOLATION);
                } catch (IOException ex) {
                    log.warn("Failed to close expired connection {}", socket.getId(), ex);
                }
            }
        }
    }

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        String[] origins = properties.getCors().getNormalizedAllowedOrigins().toArray(String[]::new);
        String[] patterns = origins;
        registry.addEndpoint("/ws").setAllowedOriginPatterns(patterns);
        registry.addEndpoint("/ws-sockjs").setAllowedOriginPatterns(patterns).withSockJS();
    }

    @Override
    public void configureClientInboundChannel(ChannelRegistration registration) {
        registration.interceptors(authChannelInterceptor);
    }
}
