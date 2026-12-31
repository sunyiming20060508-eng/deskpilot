package com.deskpilot.server.security;

public record TenantPrincipal(
        Long userId,
        Long tenantId,
        String tenantCode,
        String username,
        String displayName,
        Role role,
        long sessionVersion
) {
    public TenantPrincipal(Long userId, Long tenantId, String tenantCode, String username,
                           String displayName, Role role) {
        this(userId, tenantId, tenantCode, username, displayName, role, 0);
    }
}
