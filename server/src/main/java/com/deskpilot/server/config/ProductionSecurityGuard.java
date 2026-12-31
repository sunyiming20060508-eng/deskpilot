package com.deskpilot.server.config;

import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.Locale;

@Component
public class ProductionSecurityGuard {
    public ProductionSecurityGuard(DeskPilotProperties properties, Environment environment) {
        if (!environment.acceptsProfiles(Profiles.of("prod"))) return;
        validateSecret("deskpilot.jwt.secret", properties.getJwt().getSecret());
        validateSecret("deskpilot.internal.hmac-secret", properties.getInternal().getHmacSecret());
        var origins = properties.getCors().getNormalizedAllowedOrigins();
        if (origins.isEmpty() || origins.contains("*")) {
            throw new IllegalStateException("Production CORS allowed origins must be nonempty and must not contain *");
        }
    }

    private void validateSecret(String name, String secret) {
        String lower = secret == null ? "" : secret.toLowerCase(Locale.ROOT);
        if (secret == null || secret.isBlank() || secret.getBytes(StandardCharsets.UTF_8).length < 32
                || lower.contains("change-me") || lower.contains("your_")
                || lower.contains("change-in-production")) {
            throw new IllegalStateException(name + " must be a strong non-default secret in production");
        }
    }
}
