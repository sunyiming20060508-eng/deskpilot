package com.deskpilot.server.tenant.dto;

import com.deskpilot.server.tenant.domain.RoutingRule;
import com.deskpilot.server.tenant.domain.SkillGroup;
import com.deskpilot.server.tenant.domain.SlaPolicy;

import java.util.List;

public record AdminBootstrapResponse(
        TenantOverviewResponse overview,
        List<SkillGroup> skillGroups,
        List<SlaPolicy> slaPolicies,
        List<RoutingRule> routingRules,
        List<StaffSummary> staffMembers,
        List<TicketStatusStat> ticketStatusStats,
        long slaWarnedCount,
        long slaBreachedCount
) {
    public record TicketStatusStat(String status, long count) {
    }

    public record StaffSummary(
            Long id,
            String username,
            String email,
            String displayName,
            String role,
            String agentStatus,
            Integer maxConcurrentTickets,
            Boolean active
    ) {
    }
}
