package com.deskpilot.server.auth.service;

import com.deskpilot.server.admin.service.AdminOrganizationService;
import com.deskpilot.server.auth.dto.LoginRequest;
import com.deskpilot.server.auth.dto.LoginResponse;
import com.deskpilot.server.common.exception.BusinessException;
import com.deskpilot.server.common.exception.ErrorCode;
import com.deskpilot.server.security.TenantContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.OffsetDateTime;
import java.util.HexFormat;

@Service
public class InvitationService {
    private static final SecureRandom RANDOM = new SecureRandom();
    private final JdbcTemplate jdbc;
    private final AdminOrganizationService org;
    private final PasswordEncoder encoder;
    private final AuthService auth;

    public InvitationService(JdbcTemplate jdbc, AdminOrganizationService org, PasswordEncoder encoder, AuthService auth) {
        this.jdbc = jdbc;
        this.org = org;
        this.encoder = encoder;
        this.auth = auth;
    }

    public record Issued(long id, String username, String token, OffsetDateTime expiresAt) {}

    private static String randomValue() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    @Transactional
    public Issued invite(String username, String email, String displayName, String role, Integer capacity) {
        if (role == null || "CUSTOMER".equalsIgnoreCase(role.trim())) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "邀请仅适用于员工账号");
        }
        // Reuse account validation. The account stays invisible until the transaction commits.
        var user = org.createUser(username, email, displayName, role, randomValue(), capacity);
        long id = ((Number) user.get("id")).longValue();
        jdbc.update("""
                UPDATE sys_user SET active = FALSE, invitation_expires_at = NOW()
                WHERE tenant_id = ? AND id = ?
                """, TenantContext.requireTenantId(), id);
        return issue(id);
    }

    @Transactional
    public Issued issue(long id) {
        String token = randomValue();
        var rows = jdbc.query("""
                UPDATE sys_user SET invitation_hash = encode(sha256(convert_to(?, 'UTF8')), 'hex'),
                       invitation_expires_at = NOW() + INTERVAL '24 hours', updated_at = NOW()
                WHERE tenant_id = ? AND id = ? AND NOT active AND invitation_expires_at IS NOT NULL
                RETURNING username, invitation_expires_at
                """, (rs, n) -> new Issued(id, rs.getString(1), token, rs.getObject(2, OffsetDateTime.class)),
                token, TenantContext.requireTenantId(), id);
        if (rows.isEmpty()) throw new BusinessException(ErrorCode.NOT_FOUND, "未找到待激活的员工");
        return rows.get(0);
    }

    public void revoke(long id) {
        int count = jdbc.update("""
                UPDATE sys_user SET invitation_hash = NULL, updated_at = NOW()
                WHERE tenant_id = ? AND id = ? AND NOT active AND invitation_hash IS NOT NULL
                """, TenantContext.requireTenantId(), id);
        if (count == 0) throw new BusinessException(ErrorCode.NOT_FOUND, "未找到可撤销的邀请");
    }

    @Transactional
    public LoginResponse activate(String token, String password) {
        if (password == null || password.isBlank() || password.length() < 8
                || password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "密码至少 8 位，最多 72 字节");
        }
        if (token == null || !token.matches("[0-9a-f]{64}")) throw invalidInvitation();
        var users = jdbc.query("""
                SELECT u.id, u.username, t.tenant_code FROM sys_user u
                JOIN sys_tenant t ON t.id = u.tenant_id AND t.status = 'ACTIVE'
                WHERE u.invitation_hash = encode(sha256(convert_to(?, 'UTF8')), 'hex')
                  AND u.invitation_expires_at > NOW() AND NOT u.active FOR UPDATE OF u
                """, (rs, n) -> new Account(rs.getLong(1), rs.getString(2), rs.getString(3)), token);
        if (users.isEmpty()) throw invalidInvitation();
        Account account = users.get(0);
        jdbc.update("""
                UPDATE sys_user SET password_hash = ?, active = TRUE, invitation_hash = NULL,
                       invitation_expires_at = NULL, updated_at = NOW() WHERE id = ?
                """, encoder.encode(password), account.id());
        return auth.login(new LoginRequest(account.tenantCode(), account.username(), password));
    }

    private record Account(long id, String username, String tenantCode) {}

    private BusinessException invalidInvitation() {
        return new BusinessException(ErrorCode.BAD_REQUEST, "邀请无效或已过期，请联系管理员重新生成");
    }
}
