package com.deskpilot.server.realtime;

import com.deskpilot.server.security.AccountSessionService;
import com.deskpilot.server.security.Role;
import com.deskpilot.server.security.TenantPrincipal;
import com.deskpilot.server.ticket.mapper.TicketMapper;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;

import java.security.Principal;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public class StompAuthChannelInterceptor implements ChannelInterceptor {

    public static final String ATTR_TOKEN_EXPIRES_AT = "DESKPILOT_TOKEN_EXPIRES_AT";
    private static final Pattern TENANT_TOPIC_PATTERN = Pattern.compile(
            "^/topic/tenant/(\\d+)(/.*)$"
    );
    private static final Pattern TICKET_TOPIC_PATTERN = Pattern.compile(
            "^/ticket/(\\d+)$"
    );

    private final AccountSessionService sessions;
    private final TicketMapper ticketMapper;

    public StompAuthChannelInterceptor(AccountSessionService sessions, TicketMapper ticketMapper) {
        this.sessions = sessions;
        this.ticketMapper = ticketMapper;
    }

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        if (accessor == null || accessor.getCommand() == null) {
            return message;
        }

        if (StompCommand.CONNECT.equals(accessor.getCommand())) {
            String authHeader = resolveAuthorizationHeader(accessor);
            if (authHeader == null || !authHeader.startsWith("Bearer ")) {
                throw new AccessDeniedException("缺少有效的 STOMP Bearer 令牌");
            }
            String token = authHeader.substring(7).trim();
            TenantPrincipal principal = sessions.resolve(token)
                    .orElseThrow(() -> new AccessDeniedException("STOMP JWT 令牌无效或已过期"));
            var attributes = accessor.getSessionAttributes();
            if (attributes == null) {
                throw new AccessDeniedException("缺少 STOMP 会话属性");
            }
            var expiry = sessions.extractExpiration(token)
                    .filter(value -> value.isAfter(java.time.Instant.now()))
                    .orElseThrow(() -> new AccessDeniedException("STOMP JWT 缺少有效过期时间"));
            attributes.put(TenantPrincipal.class.getName(), principal);
            attributes.put(ATTR_TOKEN_EXPIRES_AT, expiry);
            accessor.setUser(new StompTenantPrincipal(principal));
            return message;
        }

        if (StompCommand.SEND.equals(accessor.getCommand()) || StompCommand.MESSAGE.equals(accessor.getCommand())) {
            throw new AccessDeniedException("禁止客户端直接发送 STOMP 广播消息");
        }

        if (StompCommand.SUBSCRIBE.equals(accessor.getCommand())) {
            Object expiry = accessor.getSessionAttributes() == null ? null : accessor.getSessionAttributes().get(ATTR_TOKEN_EXPIRES_AT);
            if (expiry instanceof java.time.Instant instant && !java.time.Instant.now().isBefore(instant)) {
                throw new AccessDeniedException("STOMP JWT 令牌已过期");
            }
            Principal user = accessor.getUser();
            if (!(user instanceof StompTenantPrincipal stompPrincipal)) {
                throw new AccessDeniedException("未认证的 STOMP 订阅请求");
            }
            String destination = accessor.getDestination();
            TenantPrincipal current = sessions.refresh(stompPrincipal.principal())
                    .orElseThrow(() -> new AccessDeniedException("账号已失效"));
            validateSubscription(current, destination);
        }

        return message;
    }

    private void validateSubscription(TenantPrincipal principal, String destination) {
        if (destination == null || destination.isBlank()) {
            throw new AccessDeniedException("订阅目标不能为空");
        }
        Matcher matcher = TENANT_TOPIC_PATTERN.matcher(destination);
        if (!matcher.matches()) {
            throw new AccessDeniedException("非法的租户订阅频道: " + destination);
        }

        long destinationTenantId = Long.parseLong(matcher.group(1));
        String subPath = matcher.group(2);

        if (!principal.tenantId().equals(destinationTenantId)) {
            throw new AccessDeniedException("禁止跨租户订阅频道: " + destination);
        }

        if (subPath.startsWith("/agent/") || "/agent".equals(subPath)) {
            if (principal.role() == Role.CUSTOMER) {
                throw new AccessDeniedException("客户角色禁止订阅坐席专用频道: " + destination);
            }
            return;
        }

        if (principal.role() == Role.CUSTOMER && subPath.equals("/customer/" + principal.userId() + "/queue")) {
            return;
        }

        Matcher ticketMatcher = TICKET_TOPIC_PATTERN.matcher(subPath);
        if (ticketMatcher.matches()) {
            if (principal.role() == Role.CUSTOMER) {
                long ticketId = Long.parseLong(ticketMatcher.group(1));
                if (ticketMapper.findByTenantCustomerAndId(principal.tenantId(), principal.userId(), ticketId) == null) {
                    throw new AccessDeniedException("客户无权订阅非本人创建的工单频道: " + destination);
                }
            }
            return;
        }

        throw new AccessDeniedException("不支持的订阅频道: " + destination);
    }

    private String resolveAuthorizationHeader(StompHeaderAccessor accessor) {
        List<String> values = accessor.getNativeHeader("Authorization");
        if (values == null || values.isEmpty()) {
            values = accessor.getNativeHeader("authorization");
        }
        return (values == null || values.isEmpty()) ? null : values.get(0);
    }

    public record StompTenantPrincipal(TenantPrincipal principal) implements Principal {
        @Override
        public String getName() {
            return principal.tenantCode() + ":" + principal.username();
        }
    }
}
