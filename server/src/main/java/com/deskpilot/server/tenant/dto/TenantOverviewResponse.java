package com.deskpilot.server.tenant.dto;

import java.util.List;

public record TenantOverviewResponse(
        Long tenantId,
        String tenantCode,
        String tenantName,
        String industry,
        long userCount,
        long skillGroupCount,
        long slaPolicyCount,
        long publishedKbCount,
        long ticketCount,
        List<CategoryStat> kbCategoryStats
) {
    public record CategoryStat(String category, long docCount) {
    }
}
