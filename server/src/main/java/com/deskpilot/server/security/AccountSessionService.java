package com.deskpilot.server.security;

import com.deskpilot.server.tenant.mapper.UserMapper;
import org.springframework.stereotype.Service;

import java.util.Optional;

@Service
public class AccountSessionService {
    private final JwtTokenProvider tokens;
    private final UserMapper users;

    public AccountSessionService(JwtTokenProvider tokens, UserMapper users) {
        this.tokens = tokens;
        this.users = users;
    }

    public Optional<TenantPrincipal> resolve(String token) {
        return tokens.parseToken(token).flatMap(this::refresh);
    }

    public Optional<java.time.Instant> extractExpiration(String token) {
        return tokens.extractExpiration(token);
    }

    public Optional<TenantPrincipal> refresh(TenantPrincipal principal) {
        String role = users.findSessionRole(principal.tenantId(), principal.userId(), principal.sessionVersion());
        if (role == null) return Optional.empty();
        return Optional.of(new TenantPrincipal(principal.userId(), principal.tenantId(), principal.tenantCode(),
                principal.username(), principal.displayName(), Role.valueOf(role), principal.sessionVersion()));
    }
}
