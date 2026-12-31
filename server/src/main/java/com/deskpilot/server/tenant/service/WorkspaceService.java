package com.deskpilot.server.tenant.service;

import com.deskpilot.server.common.exception.BusinessException;
import com.deskpilot.server.common.exception.ErrorCode;
import com.deskpilot.server.config.DeskPilotProperties;
import com.deskpilot.server.security.TenantContext;
import com.deskpilot.server.security.TenantPrincipal;
import com.deskpilot.server.tenant.domain.Tenant;
import com.deskpilot.server.tenant.domain.UserAccount;
import com.deskpilot.server.tenant.dto.AdminBootstrapResponse;
import com.deskpilot.server.tenant.dto.AgentBootstrapResponse;
import com.deskpilot.server.tenant.dto.TenantOverviewResponse;
import com.deskpilot.server.tenant.mapper.TenantMapper;
import com.deskpilot.server.tenant.mapper.UserMapper;
import com.deskpilot.server.tenant.mapper.WorkspaceQueryMapper;
import com.deskpilot.server.ticket.service.TicketOperationsService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;
import com.deskpilot.server.tenant.mapper.WorkspaceQueryMapper.TransferMember;
import java.util.Set;

@Service
public class WorkspaceService {

    private static final Set<String> ALLOWED_AGENT_STATUSES = Set.of("ONLINE", "BUSY", "AWAY", "OFFLINE");

    private final TenantMapper tenantMapper;
    private final UserMapper userMapper;
    private final WorkspaceQueryMapper queryMapper;
    private final TicketOperationsService ticketOperationsService;
    private final DeskPilotProperties properties;

    public WorkspaceService(
            TenantMapper tenantMapper,
            UserMapper userMapper,
            WorkspaceQueryMapper queryMapper,
            TicketOperationsService ticketOperationsService,
            DeskPilotProperties properties
    ) {
        this.tenantMapper = tenantMapper;
        this.userMapper = userMapper;
        this.queryMapper = queryMapper;
        this.ticketOperationsService = ticketOperationsService;
        this.properties = properties;
    }

    public TenantOverviewResponse getCurrentTenantOverview() {
        Long tenantId = TenantContext.requireTenantId();
        Tenant tenant = tenantMapper.findById(tenantId);
        if (tenant == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "租户不存在");
        }

        List<TenantOverviewResponse.CategoryStat> categoryStats = queryMapper.countKbDocsByCategory(tenantId)
                .stream()
                .map(row -> new TenantOverviewResponse.CategoryStat(
                        String.valueOf(row.get("category")),
                        ((Number) row.get("doc_count")).longValue()
                ))
                .toList();

        return new TenantOverviewResponse(
                tenant.getId(),
                tenant.getTenantCode(),
                tenant.getName(),
                tenant.getIndustry(),
                queryMapper.countUsersByTenant(tenantId),
                queryMapper.countSkillGroupsByTenant(tenantId),
                queryMapper.countSlaPoliciesByTenant(tenantId),
                queryMapper.countPublishedKbDocsByTenant(tenantId),
                queryMapper.countTicketsByTenant(tenantId),
                categoryStats
        );
    }

    public AgentBootstrapResponse getAgentBootstrap() {
        TenantPrincipal principal = TenantContext.require();
        Tenant tenant = tenantMapper.findById(principal.tenantId());
        UserAccount user = userMapper.findByTenantAndId(principal.tenantId(), principal.userId());
        if (tenant == null || user == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }

        var staffOptions = queryMapper.findTransferMembers(principal.tenantId()).stream()
                .collect(Collectors.groupingBy(TransferMember::id, LinkedHashMap::new, Collectors.toList()))
                .values().stream()
                .map(rows -> {
                    TransferMember u = rows.get(0);
                    var groups = rows.stream().map(TransferMember::skillGroupId).filter(Objects::nonNull).toList();
                    return new AgentBootstrapResponse.StaffOption(
                            u.id(), u.displayName(), u.role(), u.agentStatus(), groups, u.maxConcurrentTickets(),
                            Math.max(0, u.maxConcurrentTickets() - u.activeCount()));
                })
                .toList();

        var deployment = properties.getDeployment();
        AgentBootstrapResponse.DeploymentCapabilities capabilities =
                new AgentBootstrapResponse.DeploymentCapabilities(
                        deployment.getMode(),
                        deployment.isAutoAiAllowed(),
                        deployment.isCopilotDraftAllowed()
                );

        return new AgentBootstrapResponse(
                tenant.getTenantCode(),
                tenant.getName(),
                user.getAgentStatus(),
                user.getMaxConcurrentTickets(),
                queryMapper.findSkillGroupsByMember(principal.tenantId(), principal.userId()),
                queryMapper.findSkillGroupsByTenant(principal.tenantId()),
                queryMapper.findRecentTicketsByTenant(principal.tenantId(), 20),
                staffOptions,
                capabilities
        );
    }

    public record Heartbeat(String agentStatus, int dispatched) {}

    @Transactional
    public Heartbeat heartbeat() {
        TenantPrincipal principal = TenantContext.require();
        Long tenant = principal.tenantId();
        Long agent = principal.userId();
        String previous = userMapper.lockPresence(tenant, agent);
        if (previous == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        String manual = userMapper.renewPresence(tenant, agent);
        int dispatched = "ONLINE".equals(manual) && !"ONLINE".equals(previous)
                ? ticketOperationsService.dispatchQueuedTicketsForAgent(tenant, agent) : 0;
        return new Heartbeat(manual, dispatched);
    }

    @Transactional
    public String updateMyAgentStatus(String status) {
        String normalized = status == null ? "" : status.trim().toUpperCase();
        if (!ALLOWED_AGENT_STATUSES.contains(normalized)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "非法坐席状态，允许值: ONLINE/BUSY/AWAY/OFFLINE");
        }
        TenantPrincipal principal = TenantContext.require();
        userMapper.updateAgentStatus(principal.tenantId(), principal.userId(), normalized);
        if ("ONLINE".equals(normalized)) {
            ticketOperationsService.dispatchQueuedTicketsForAgent(principal.tenantId(), principal.userId());
        }
        return normalized;
    }

    public AdminBootstrapResponse getAdminBootstrap() {
        Long tenantId = TenantContext.requireTenantId();
        TenantOverviewResponse overview = getCurrentTenantOverview();
        List<AdminBootstrapResponse.StaffSummary> staff = userMapper.findStaffByTenant(tenantId)
                .stream()
                .map(u -> new AdminBootstrapResponse.StaffSummary(
                        u.getId(),
                        u.getUsername(),
                        u.getEmail(),
                        u.getDisplayName(),
                        u.getRole(),
                        u.getAgentStatus(),
                        u.getMaxConcurrentTickets(),
                        u.getActive()
                ))
                .toList();

        List<AdminBootstrapResponse.TicketStatusStat> ticketStatusStats = queryMapper.countTicketsByStatus(tenantId)
                .stream()
                .map(row -> new AdminBootstrapResponse.TicketStatusStat(
                        String.valueOf(row.get("status")),
                        ((Number) row.get("status_count")).longValue()
                ))
                .toList();

        return new AdminBootstrapResponse(
                overview,
                queryMapper.findSkillGroupsByTenant(tenantId),
                queryMapper.findSlaPoliciesByTenant(tenantId),
                queryMapper.findRoutingRulesByTenant(tenantId),
                staff,
                ticketStatusStats,
                queryMapper.countSlaWarnedActiveTickets(tenantId),
                queryMapper.countSlaBreachedActiveTickets(tenantId)
        );
    }
}
