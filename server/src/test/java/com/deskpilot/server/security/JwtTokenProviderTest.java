package com.deskpilot.server.security;

import com.deskpilot.server.config.DeskPilotProperties;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JwtTokenProviderTest {

    private static final String TEST_SECRET = "deskpilot-unit-test-jwt-secret-key-at-least-32-bytes";

    private JwtTokenProvider buildProvider(long expirationSeconds) {
        DeskPilotProperties props = new DeskPilotProperties();
        props.getJwt().setSecret(TEST_SECRET);
        props.getJwt().setExpirationSeconds(expirationSeconds);
        return new JwtTokenProvider(props);
    }

    @Test
    void shouldCreateAndParseValidToken() {
        JwtTokenProvider provider = buildProvider(3600);
        TenantPrincipal principal = new TenantPrincipal(
                101L, 1L, "yunfan", "customer_lin", "林致远 (极光数科)", Role.CUSTOMER
        );

        String token = provider.createToken(principal);
        Optional<TenantPrincipal> parsed = provider.parseToken(token);

        assertThat(parsed).isPresent();
        assertThat(parsed.get()).isEqualTo(principal);
    }

    @Test
    void shouldRejectTamperedToken() {
        JwtTokenProvider provider = buildProvider(3600);
        TenantPrincipal principal = new TenantPrincipal(
                103L, 1L, "yunfan", "agent_chen", "陈思源", Role.AGENT
        );

        String token = provider.createToken(principal);
        String[] parts = token.split("\\.");
        assertThat(parts).hasSize(3);

        // Tamper signature tail
        String sig = parts[2];
        char flipped = sig.charAt(sig.length() - 1) == 'a' ? 'b' : 'a';
        String tampered = parts[0] + "." + parts[1] + "." + sig.substring(0, sig.length() - 1) + flipped;

        assertThat(provider.parseToken(tampered)).isEmpty();
        assertThat(provider.parseToken("not-a-valid-jwt")).isEmpty();
    }

    @Test
    void shouldRejectExpiredToken() {
        JwtTokenProvider expiredProvider = buildProvider(-10);
        TenantPrincipal principal = new TenantPrincipal(
                107L, 1L, "yunfan", "admin_yunfan", "苏清晏 (管理员)", Role.ADMIN
        );

        String expiredToken = expiredProvider.createToken(principal);
        JwtTokenProvider verifier = buildProvider(3600);

        assertThat(verifier.parseToken(expiredToken)).isEmpty();
    }

    @Test
    void shouldFailFastWhenSecretTooShort() {
        DeskPilotProperties props = new DeskPilotProperties();
        props.getJwt().setSecret("too-short-secret");
        assertThatThrownBy(() -> new JwtTokenProvider(props))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("at least 32 bytes");
    }
}
