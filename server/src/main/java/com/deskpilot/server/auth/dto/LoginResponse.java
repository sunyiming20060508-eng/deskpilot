package com.deskpilot.server.auth.dto;

import java.util.List;

public record LoginResponse(
        String accessToken,
        String tokenType,
        long expiresIn,
        UserProfile user
) {
    public record UserProfile(
            Long userId,
            Long tenantId,
            String tenantCode,
            String tenantName,
            String username,
            String email,
            String displayName,
            String role,
            String agentStatus,
            List<String> skillGroups
    ) {
    }
}
