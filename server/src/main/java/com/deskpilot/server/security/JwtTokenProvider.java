package com.deskpilot.server.security;

import com.deskpilot.server.config.DeskPilotProperties;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.Optional;

@Component
public class JwtTokenProvider {

    private final SecretKey secretKey;
    private final long expirationSeconds;

    public JwtTokenProvider(DeskPilotProperties properties) {
        String rawSecret = properties.getJwt().getSecret();
        if (rawSecret == null || rawSecret.getBytes(StandardCharsets.UTF_8).length < 32) {
            throw new IllegalStateException("deskpilot.jwt.secret must be at least 32 bytes");
        }
        this.secretKey = Keys.hmacShaKeyFor(rawSecret.getBytes(StandardCharsets.UTF_8));
        this.expirationSeconds = properties.getJwt().getExpirationSeconds();
    }

    public String createToken(TenantPrincipal principal) {
        Instant now = Instant.now();
        Instant expiry = now.plusSeconds(expirationSeconds);
        return Jwts.builder()
                .subject(String.valueOf(principal.userId()))
                .claim("sv", principal.sessionVersion())
                .claim("tid", principal.tenantId())
                .claim("tcode", principal.tenantCode())
                .claim("uname", principal.username())
                .claim("dname", principal.displayName())
                .claim("role", principal.role().name())
                .issuedAt(Date.from(now))
                .expiration(Date.from(expiry))
                .signWith(secretKey)
                .compact();
    }

    public long getExpirationSeconds() {
        return expirationSeconds;
    }

    public Optional<Instant> extractExpiration(String token) {
        try {
            Date expiry = Jwts.parser().verifyWith(secretKey).build().parseSignedClaims(token).getPayload().getExpiration();
            return expiry == null ? Optional.empty() : Optional.of(expiry.toInstant());
        } catch (JwtException | IllegalArgumentException ex) {
            return Optional.empty();
        }
    }

    public Optional<TenantPrincipal> parseToken(String token) {
        try {
            Claims claims = Jwts.parser()
                    .verifyWith(secretKey)
                    .build()
                    .parseSignedClaims(token)
                    .getPayload();

            Long userId = Long.parseLong(claims.getSubject());
            Long tenantId = claims.get("tid", Number.class).longValue();
            String tenantCode = claims.get("tcode", String.class);
            String username = claims.get("uname", String.class);
            String displayName = claims.get("dname", String.class);
            Role role = Role.valueOf(claims.get("role", String.class));

            Number version = claims.get("sv", Number.class);
            return Optional.of(new TenantPrincipal(userId, tenantId, tenantCode, username, displayName, role,
                    version == null ? 0 : version.longValue()));
        } catch (JwtException | IllegalArgumentException | NullPointerException ex) {
            return Optional.empty();
        }
    }
}
