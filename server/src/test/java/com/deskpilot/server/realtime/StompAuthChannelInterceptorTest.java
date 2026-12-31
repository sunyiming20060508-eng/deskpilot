package com.deskpilot.server.realtime;

import com.deskpilot.server.config.DeskPilotProperties;
import com.deskpilot.server.security.JwtTokenProvider;
import com.deskpilot.server.security.AccountSessionService;
import com.deskpilot.server.tenant.mapper.UserMapper;
import com.deskpilot.server.security.Role;
import com.deskpilot.server.security.TenantPrincipal;
import com.deskpilot.server.ticket.domain.Ticket;
import com.deskpilot.server.ticket.mapper.TicketMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.security.access.AccessDeniedException;

import java.security.Principal;
import java.time.Instant;
import java.util.HashMap;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class StompAuthChannelInterceptorTest {

    private JwtTokenProvider jwtTokenProvider;
    private TicketMapper ticketMapper;
    private StompAuthChannelInterceptor interceptor;
    private MessageChannel dummyChannel;

    @BeforeEach
    void setUp() {
        DeskPilotProperties props = new DeskPilotProperties();
        props.getJwt().setSecret("deskpilot-stomp-unit-test-secret-key-at-least-32-bytes");
        props.getJwt().setExpirationSeconds(3600);
        this.jwtTokenProvider = new JwtTokenProvider(props);
        this.ticketMapper = mock(TicketMapper.class);
        UserMapper users = mock(UserMapper.class);
        when(users.findSessionRole(1L, 103L, 0L)).thenReturn("AGENT");
        when(users.findSessionRole(1L, 101L, 0L)).thenReturn("CUSTOMER");
        this.interceptor = new StompAuthChannelInterceptor(new AccountSessionService(jwtTokenProvider, users), ticketMapper);
        this.dummyChannel = mock(MessageChannel.class);
    }

    @Test
    void shouldAllowValidJwtOnConnectAndRejectInvalidOrMissingJwt() {
        TenantPrincipal agent = new TenantPrincipal(103L, 1L, "yunfan", "agent_chen", "陈思源", Role.AGENT);
        String token = jwtTokenProvider.createToken(agent);

        StompHeaderAccessor validAccessor = StompHeaderAccessor.create(StompCommand.CONNECT);
        validAccessor.addNativeHeader("Authorization", "Bearer " + token);
        validAccessor.setSessionAttributes(new HashMap<>());
        validAccessor.setLeaveMutable(true);
        Message<byte[]> validMsg = MessageBuilder.createMessage(new byte[0], validAccessor.getMessageHeaders());

        Message<?> result = interceptor.preSend(validMsg, dummyChannel);
        StompHeaderAccessor post = StompHeaderAccessor.wrap(result);
        assertThat(post.getUser()).isInstanceOf(StompAuthChannelInterceptor.StompTenantPrincipal.class);

        assertThat(post.getSessionAttributes()).containsKey(StompAuthChannelInterceptor.ATTR_TOKEN_EXPIRES_AT);

        StompHeaderAccessor badAccessor = StompHeaderAccessor.create(StompCommand.CONNECT);
        badAccessor.addNativeHeader("Authorization", "Bearer invalid-token");
        Message<byte[]> badMsg = MessageBuilder.createMessage(new byte[0], badAccessor.getMessageHeaders());
        assertThatThrownBy(() -> interceptor.preSend(badMsg, dummyChannel))
                .isInstanceOf(AccessDeniedException.class);

        StompHeaderAccessor missingAccessor = StompHeaderAccessor.create(StompCommand.CONNECT);
        Message<byte[]> missingMsg = MessageBuilder.createMessage(new byte[0], missingAccessor.getMessageHeaders());
        assertThatThrownBy(() -> interceptor.preSend(missingMsg, dummyChannel))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void shouldBlockCrossTenantAndCustomerAgentTopicSubscriptions() {
        TenantPrincipal customer = new TenantPrincipal(101L, 1L, "yunfan", "customer_lin", "林致远", Role.CUSTOMER);
        Principal customerPrincipal = new StompAuthChannelInterceptor.StompTenantPrincipal(customer);

        // Cross-tenant subscribe -> denied
        assertThatThrownBy(() -> interceptor.preSend(
                buildSubscribe(customerPrincipal, "/topic/tenant/2/ticket/2001"), dummyChannel
        )).isInstanceOf(AccessDeniedException.class);

        // Customer subscribing to /agent/queue -> denied
        assertThatThrownBy(() -> interceptor.preSend(
                buildSubscribe(customerPrincipal, "/topic/tenant/1/agent/queue"), dummyChannel
        )).isInstanceOf(AccessDeniedException.class);

        assertThatCode(() -> interceptor.preSend(
                buildSubscribe(customerPrincipal, "/topic/tenant/1/customer/101/queue"), dummyChannel
        )).doesNotThrowAnyException();
        assertThatThrownBy(() -> interceptor.preSend(
                buildSubscribe(customerPrincipal, "/topic/tenant/1/customer/102/queue"), dummyChannel
        )).isInstanceOf(AccessDeniedException.class);

        // Customer subscribing to another customer's ticket -> denied
        when(ticketMapper.findByTenantCustomerAndId(1L, 101L, 999L)).thenReturn(null);
        assertThatThrownBy(() -> interceptor.preSend(
                buildSubscribe(customerPrincipal, "/topic/tenant/1/ticket/999"), dummyChannel
        )).isInstanceOf(AccessDeniedException.class);

        // Customer subscribing to own ticket -> allowed
        Ticket ownTicket = new Ticket();
        ownTicket.setId(1001L);
        when(ticketMapper.findByTenantCustomerAndId(1L, 101L, 1001L)).thenReturn(ownTicket);
        assertThatCode(() -> interceptor.preSend(
                buildSubscribe(customerPrincipal, "/topic/tenant/1/ticket/1001"), dummyChannel
        )).doesNotThrowAnyException();

        // Same-tenant agent subscribing to /agent/queue -> allowed
        TenantPrincipal agent = new TenantPrincipal(103L, 1L, "yunfan", "agent_chen", "陈思源", Role.AGENT);
        Principal agentPrincipal = new StompAuthChannelInterceptor.StompTenantPrincipal(agent);
        assertThatCode(() -> interceptor.preSend(
                buildSubscribe(agentPrincipal, "/topic/tenant/1/agent/queue"), dummyChannel
        )).doesNotThrowAnyException();
    }

    @Test
    void shouldRejectClientSendFramesOnAllTopics() {
        TenantPrincipal customer = new TenantPrincipal(101L, 1L, "yunfan", "customer_lin", "林致远", Role.CUSTOMER);
        Principal customerPrincipal = new StompAuthChannelInterceptor.StompTenantPrincipal(customer);
        TenantPrincipal agent = new TenantPrincipal(103L, 1L, "yunfan", "agent_chen", "陈思源", Role.AGENT);
        Principal agentPrincipal = new StompAuthChannelInterceptor.StompTenantPrincipal(agent);

        assertThatThrownBy(() -> interceptor.preSend(
                buildFrame(StompCommand.SEND, customerPrincipal, "/topic/tenant/1/ticket/1"), dummyChannel
        )).isInstanceOf(AccessDeniedException.class);

        assertThatThrownBy(() -> interceptor.preSend(
                buildFrame(StompCommand.SEND, customerPrincipal, "/topic/tenant/2/agent/queue"), dummyChannel
        )).isInstanceOf(AccessDeniedException.class);

        assertThatThrownBy(() -> interceptor.preSend(
                buildFrame(StompCommand.SEND, agentPrincipal, "/topic/tenant/1/ticket/1"), dummyChannel
        )).isInstanceOf(AccessDeniedException.class);

        assertThatThrownBy(() -> interceptor.preSend(
                buildFrame(StompCommand.SEND, agentPrincipal, "/topic/tenant/2/ticket/2001"), dummyChannel
        )).isInstanceOf(AccessDeniedException.class);

        assertThatThrownBy(() -> interceptor.preSend(
                buildFrame(StompCommand.MESSAGE, agentPrincipal, "/topic/tenant/1/agent/queue"), dummyChannel
        )).isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void rejectsConnectWithoutSessionAttributes() {
        String token = jwtTokenProvider.createToken(new TenantPrincipal(103L, 1L, "yunfan", "agent", "Agent", Role.AGENT));
        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.CONNECT);
        accessor.addNativeHeader("Authorization", "Bearer " + token);
        accessor.setLeaveMutable(true);
        Message<byte[]> message = MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());
        assertThatThrownBy(() -> interceptor.preSend(message, dummyChannel)).isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void rejectsConnectWithMissingOrExpiredExpiration() {
        AccountSessionService sessions = mock(AccountSessionService.class);
        when(sessions.resolve("token")).thenReturn(Optional.of(
                new TenantPrincipal(103L, 1L, "yunfan", "agent", "Agent", Role.AGENT)));
        StompAuthChannelInterceptor auth = new StompAuthChannelInterceptor(sessions, ticketMapper);
        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.CONNECT);
        accessor.addNativeHeader("Authorization", "Bearer token");
        accessor.setSessionAttributes(new HashMap<>());
        accessor.setLeaveMutable(true);
        Message<byte[]> message = MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());
        when(sessions.extractExpiration("token")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> auth.preSend(message, dummyChannel)).isInstanceOf(AccessDeniedException.class);
        when(sessions.extractExpiration("token")).thenReturn(Optional.of(Instant.now().minusSeconds(1)));
        assertThatThrownBy(() -> auth.preSend(message, dummyChannel)).isInstanceOf(AccessDeniedException.class);
        assertThat(accessor.getSessionAttributes()).isEmpty();
    }

    @Test
    void rejectsExpiredSubscription() {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
        accessor.setSessionAttributes(new java.util.HashMap<>(java.util.Map.of(
                StompAuthChannelInterceptor.ATTR_TOKEN_EXPIRES_AT, java.time.Instant.now().minusSeconds(1))));
        Message<byte[]> message = MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());
        assertThatThrownBy(() -> interceptor.preSend(message, dummyChannel)).isInstanceOf(AccessDeniedException.class);
    }

    private Message<byte[]> buildSubscribe(Principal user, String destination) {
        return buildFrame(StompCommand.SUBSCRIBE, user, destination);
    }

    private Message<byte[]> buildFrame(StompCommand command, Principal user, String destination) {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(command);
        accessor.setUser(user);
        accessor.setDestination(destination);
        return MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());
    }
}
