package com.deskpilot.server.auth.dto;

public record TenantPublicDto(
        String tenantCode,
        String name,
        String industry,
        String description
) {
}
