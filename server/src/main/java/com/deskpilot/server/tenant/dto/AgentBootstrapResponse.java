package com.deskpilot.server.tenant.dto;

import com.deskpilot.server.tenant.domain.SkillGroup;
import com.deskpilot.server.tenant.domain.TicketPreview;

import java.util.List;

public record AgentBootstrapResponse(
        String tenantCode,
        String tenantName,
        String currentAgentStatus,
        int maxConcurrentTickets,
        List<SkillGroup> mySkillGroups,
        List<SkillGroup> allSkillGroups,
        List<TicketPreview> ticketQueuePreview,
        List<StaffOption> staffMembers,
        DeploymentCapabilities capabilities
) {
    public AgentBootstrapResponse(
            String tenantCode,
            String tenantName,
            String currentAgentStatus,
            int maxConcurrentTickets,
            List<SkillGroup> mySkillGroups,
            List<SkillGroup> allSkillGroups,
            List<TicketPreview> ticketQueuePreview
    ) {
        this(
                tenantCode,
                tenantName,
                currentAgentStatus,
                maxConcurrentTickets,
                mySkillGroups,
                allSkillGroups,
                ticketQueuePreview,
                List.of(),
                new DeploymentCapabilities("FULL_AI", true, true)
        );
    }

    public AgentBootstrapResponse(
            String tenantCode,
            String tenantName,
            String currentAgentStatus,
            int maxConcurrentTickets,
            List<SkillGroup> mySkillGroups,
            List<SkillGroup> allSkillGroups,
            List<TicketPreview> ticketQueuePreview,
            List<StaffOption> staffMembers
    ) {
        this(
                tenantCode,
                tenantName,
                currentAgentStatus,
                maxConcurrentTickets,
                mySkillGroups,
                allSkillGroups,
                ticketQueuePreview,
                staffMembers,
                new DeploymentCapabilities("FULL_AI", true, true)
        );
    }

    public record StaffOption(
            Long id,
            String displayName,
            String role,
            String agentStatus,
            List<Long> skillGroupIds,
            int maxConcurrentTickets,
            int availableCapacity
    ) {
    }

    public record DeploymentCapabilities(
            String deploymentMode,
            boolean autoAiAllowed,
            boolean copilotDraftAllowed
    ) {
    }
}
