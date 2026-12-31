package com.deskpilot.server.config;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import java.util.List;
import static org.assertj.core.api.Assertions.*;

class ProductionSecurityGuardTest {
    private DeskPilotProperties valid() {
        DeskPilotProperties p = new DeskPilotProperties();
        p.getJwt().setSecret("0123456789abcdef0123456789abcdef");
        p.getInternal().setHmacSecret("abcdef0123456789abcdef0123456789");
        p.getCors().setAllowedOrigins(List.of(" https://example.com ", "https://example.com"));
        return p;
    }
    @Test void validatesProductionSettings() {
        MockEnvironment prod = new MockEnvironment(); prod.setActiveProfiles("prod");
        DeskPilotProperties p = valid();
        assertThatCode(() -> new ProductionSecurityGuard(p, prod)).doesNotThrowAnyException();
        assertThat(p.getCors().getNormalizedAllowedOrigins()).containsExactly("https://example.com");
        p.getJwt().setSecret("deskpilot-jwt-secret-change-in-production-at-least-32-chars");
        assertThatThrownBy(() -> new ProductionSecurityGuard(p, prod)).isInstanceOf(IllegalStateException.class);
        p.getJwt().setSecret("short");
        assertThatThrownBy(() -> new ProductionSecurityGuard(p, prod)).isInstanceOf(IllegalStateException.class);
        DeskPilotProperties h = valid();
        h.getInternal().setHmacSecret("deskpilot-internal-hmac-secret-change-me");
        assertThatThrownBy(() -> new ProductionSecurityGuard(h, prod)).isInstanceOf(IllegalStateException.class);
        h.getInternal().setHmacSecret("deskpilot-internal-hmac-secret-change-in-production");
        assertThatThrownBy(() -> new ProductionSecurityGuard(h, prod)).isInstanceOf(IllegalStateException.class);
        h.getInternal().setHmacSecret("short");
        assertThatThrownBy(() -> new ProductionSecurityGuard(h, prod)).isInstanceOf(IllegalStateException.class);
        h.getInternal().setHmacSecret("abcdef0123456789abcdef0123456789");
        h.getCors().setAllowedOrigins(List.of(" "));
        assertThatThrownBy(() -> new ProductionSecurityGuard(h, prod)).isInstanceOf(IllegalStateException.class);
        h.getCors().setAllowedOrigins(List.of(" * "));
        assertThatThrownBy(() -> new ProductionSecurityGuard(h, prod)).isInstanceOf(IllegalStateException.class);
        assertThatCode(() -> new ProductionSecurityGuard(new DeskPilotProperties(), new MockEnvironment())).doesNotThrowAnyException();
    }
}
