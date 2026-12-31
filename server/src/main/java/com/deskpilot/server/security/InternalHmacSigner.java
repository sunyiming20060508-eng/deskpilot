package com.deskpilot.server.security;

import com.deskpilot.server.config.DeskPilotProperties;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;

/**
 * Java <-> Python 内部调用 HMAC-SHA256 双向签名与验签器。
 * 签名原文格式：{timestamp}\n{method}\n{path}\n{tenantId}\n{nonce}\n{bodySha256}
 */
@Component
public class InternalHmacSigner {

    private static final String HMAC_ALG = "HmacSHA256";

    private final byte[] secretBytes;
    private final long allowedSkewSeconds;

    public InternalHmacSigner(DeskPilotProperties properties) {
        String secret = properties.getInternal().getHmacSecret();
        if (secret == null || secret.isBlank()) {
            throw new IllegalStateException("deskpilot.internal.hmac-secret must not be blank");
        }
        this.secretBytes = secret.getBytes(StandardCharsets.UTF_8);
        this.allowedSkewSeconds = properties.getInternal().getAllowedSkewSeconds();
    }

    public long getAllowedSkewSeconds() {
        return allowedSkewSeconds;
    }

    public String sign(long epochSeconds, String method, String path, String tenantId, String body) {
        return sign(epochSeconds, method, path, tenantId, "", body);
    }

    public String sign(long epochSeconds, String method, String path, String tenantId, String nonce, String body) {
        String payload = buildCanonicalString(epochSeconds, method, path, tenantId, nonce, body);
        try {
            Mac mac = Mac.getInstance(HMAC_ALG);
            mac.init(new SecretKeySpec(secretBytes, HMAC_ALG));
            byte[] raw = mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(raw);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Failed to compute internal HMAC signature", ex);
        }
    }

    public boolean verify(
            long epochSeconds,
            String method,
            String path,
            String tenantId,
            String body,
            String providedSignature,
            Instant now
    ) {
        return verify(epochSeconds, method, path, tenantId, "", body, providedSignature, now);
    }

    public boolean verify(
            long epochSeconds,
            String method,
            String path,
            String tenantId,
            String nonce,
            String body,
            String providedSignature,
            Instant now
    ) {
        if (providedSignature == null || providedSignature.isBlank()) {
            return false;
        }
        long skew = Math.abs(now.getEpochSecond() - epochSeconds);
        if (skew > allowedSkewSeconds) {
            return false;
        }
        String expected = sign(epochSeconds, method, path, tenantId, nonce, body);
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                providedSignature.toLowerCase().getBytes(StandardCharsets.UTF_8)
        );
    }

    private String buildCanonicalString(
            long epochSeconds,
            String method,
            String path,
            String tenantId,
            String nonce,
            String body
    ) {
        String normalizedMethod = method == null ? "" : method.toUpperCase();
        String normalizedPath = path == null ? "" : path;
        String normalizedTenant = tenantId == null ? "" : tenantId;
        String normalizedNonce = nonce == null ? "" : nonce;
        String bodyHash = sha256Hex(body == null ? "" : body);
        return epochSeconds + "\n"
                + normalizedMethod + "\n"
                + normalizedPath + "\n"
                + normalizedTenant + "\n"
                + normalizedNonce + "\n"
                + bodyHash;
    }

    private String sha256Hex(String content) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(content.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }
}
