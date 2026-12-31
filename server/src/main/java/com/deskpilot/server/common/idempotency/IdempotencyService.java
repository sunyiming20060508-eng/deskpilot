package com.deskpilot.server.common.idempotency;

import com.deskpilot.server.common.exception.BusinessException;
import com.deskpilot.server.common.exception.ErrorCode;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;

@Service
public class IdempotencyService {

    private final IdempotencyKeyMapper mapper;

    public IdempotencyService(IdempotencyKeyMapper mapper) {
        this.mapper = mapper;
    }

    public String normalizeKey(String rawKey) {
        if (rawKey == null || rawKey.isBlank()) {
            return null;
        }
        String trimmed = rawKey.trim();
        if (trimmed.length() > 128) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "clientRequestId 长度不能超过 128");
        }
        return trimmed;
    }

    public String hashPayload(String canonicalPayload) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest((canonicalPayload == null ? "" : canonicalPayload).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    /**
     * 若相同 (tenant, user, operation, clientRequestId) 已存在：
     * - 请求体哈希一致 -> 返回原 targetId（幂等重放）；
     * - 请求体哈希不一致 -> 抛 409 CONFLICT。
     */
    public Long checkExisting(
            Long tenantId,
            Long userId,
            String operation,
            String clientRequestId,
            String requestHash
    ) {
        String key = normalizeKey(clientRequestId);
        if (key == null) {
            return null;
        }
        IdempotencyKeyMapper.IdempotencyRecord existing = mapper.findOne(tenantId, userId, operation, key);
        if (existing == null) {
            return null;
        }
        if (!existing.requestHash().equals(requestHash)) {
            throw new BusinessException(ErrorCode.CONFLICT, "相同请求 ID 不允许提交不同的请求内容");
        }
        return existing.targetId();
    }

    public void record(
            Long tenantId,
            Long userId,
            String operation,
            String clientRequestId,
            String requestHash,
            Long targetId
    ) {
        String key = normalizeKey(clientRequestId);
        if (key == null || targetId == null) {
            return;
        }
        mapper.insert(tenantId, userId, operation, key, requestHash, targetId);
    }
}
