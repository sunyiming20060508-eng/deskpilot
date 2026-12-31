package com.deskpilot.server.security;

import com.deskpilot.server.config.DeskPilotProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class InternalHmacSignerTest {

    private InternalHmacSigner signer;

    @BeforeEach
    void setUp() {
        DeskPilotProperties props = new DeskPilotProperties();
        props.getInternal().setHmacSecret("deskpilot-unit-test-internal-hmac-secret");
        props.getInternal().setAllowedSkewSeconds(300);
        this.signer = new InternalHmacSigner(props);
    }

    @Test
    void shouldSignAndVerifyValidRequest() {
        Instant now = Instant.ofEpochSecond(1_760_000_000L);
        String body = "{\"ticketId\":1001,\"action\":\"refund\"}";
        String nonce = "nonce-001";

        String sig = signer.sign(now.getEpochSecond(), "POST", "/internal/tools/refund", "1", nonce, body);

        assertThat(signer.verify(now.getEpochSecond(), "POST", "/internal/tools/refund", "1", nonce, body, sig, now))
                .isTrue();
        // Case-insensitive method and hex signature
        assertThat(signer.verify(now.getEpochSecond(), "post", "/internal/tools/refund", "1", nonce, body, sig.toUpperCase(), now))
                .isTrue();
        // Tampered or missing nonce MUST fail verification
        assertThat(signer.verify(now.getEpochSecond(), "POST", "/internal/tools/refund", "1", "nonce-002", body, sig, now))
                .isFalse();
        assertThat(signer.verify(now.getEpochSecond(), "POST", "/internal/tools/refund", "1", "", body, sig, now))
                .isFalse();
    }

    @Test
    void shouldRejectTamperedBodyOrTenant() {
        Instant now = Instant.ofEpochSecond(1_760_000_000L);
        String body = "{\"ticketId\":1001,\"amountCents\":1000}";
        String sig = signer.sign(now.getEpochSecond(), "POST", "/internal/tools/refund", "1", body);

        // Tampered body
        assertThat(signer.verify(
                now.getEpochSecond(), "POST", "/internal/tools/refund", "1",
                "{\"ticketId\":1001,\"amountCents\":99999}", sig, now
        )).isFalse();

        // Tampered tenantId (cross-tenant spoofing)
        assertThat(signer.verify(
                now.getEpochSecond(), "POST", "/internal/tools/refund", "2",
                body, sig, now
        )).isFalse();

        // Tampered path
        assertThat(signer.verify(
                now.getEpochSecond(), "POST", "/internal/tools/reset-key", "1",
                body, sig, now
        )).isFalse();
    }

    @Test
    void shouldRejectTimestampOutsideAllowedWindow() {
        Instant now = Instant.ofEpochSecond(1_760_000_000L);
        long expiredTs = now.getEpochSecond() - 301;
        long futureTs = now.getEpochSecond() + 301;
        long boundaryTs = now.getEpochSecond() - 300;

        String body = "{}";
        String expiredSig = signer.sign(expiredTs, "GET", "/internal/health", "1", body);
        String futureSig = signer.sign(futureTs, "GET", "/internal/health", "1", body);
        String boundarySig = signer.sign(boundaryTs, "GET", "/internal/health", "1", body);

        assertThat(signer.verify(expiredTs, "GET", "/internal/health", "1", body, expiredSig, now)).isFalse();
        assertThat(signer.verify(futureTs, "GET", "/internal/health", "1", body, futureSig, now)).isFalse();
        assertThat(signer.verify(boundaryTs, "GET", "/internal/health", "1", body, boundarySig, now)).isTrue();
    }
}
