package com.deskpilot.server.tenant.controller;

import com.deskpilot.server.common.api.ApiResponse;
import com.deskpilot.server.tenant.dto.AdminBootstrapResponse;
import com.deskpilot.server.tenant.dto.AgentBootstrapResponse;
import com.deskpilot.server.tenant.dto.TenantOverviewResponse;
import com.deskpilot.server.tenant.service.WorkspaceService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/v1")
public class WorkspaceController {

    private final WorkspaceService workspaceService;

    public WorkspaceController(WorkspaceService workspaceService) {
        this.workspaceService = workspaceService;
    }

    @GetMapping("/tenants/current/overview")
    @PreAuthorize("hasAnyRole('AGENT', 'SUPERVISOR', 'ADMIN')")
    public ApiResponse<TenantOverviewResponse> currentOverview() {
        return ApiResponse.ok(workspaceService.getCurrentTenantOverview());
    }

    @GetMapping("/agent/workspace/bootstrap")
    public ApiResponse<AgentBootstrapResponse> agentBootstrap() {
        return ApiResponse.ok(workspaceService.getAgentBootstrap());
    }

    @PostMapping("/agent/heartbeat")
    @PreAuthorize("hasAnyRole('AGENT', 'SUPERVISOR', 'ADMIN')")
    public ApiResponse<WorkspaceService.Heartbeat> heartbeat() {
        return ApiResponse.ok(workspaceService.heartbeat());
    }

    @PatchMapping("/agent/status")
    public ApiResponse<Map<String, String>> updateAgentStatus(@Valid @RequestBody UpdateAgentStatusRequest request) {
        String updated = workspaceService.updateMyAgentStatus(request.status());
        return ApiResponse.ok(Map.of("agentStatus", updated));
    }

    @GetMapping("/admin/bootstrap")
    public ApiResponse<AdminBootstrapResponse> adminBootstrap() {
        return ApiResponse.ok(workspaceService.getAdminBootstrap());
    }

    public record UpdateAgentStatusRequest(
            @NotBlank(message = "坐席状态不能为空")
            String status
    ) {
    }
}
