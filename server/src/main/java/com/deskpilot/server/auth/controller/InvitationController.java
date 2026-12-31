package com.deskpilot.server.auth.controller;

import com.deskpilot.server.auth.dto.LoginResponse;
import com.deskpilot.server.auth.service.InvitationService;
import com.deskpilot.server.common.api.ApiResponse;
import org.springframework.web.bind.annotation.*;

@RestController
public class InvitationController {
    private final InvitationService invitations;

    public InvitationController(InvitationService invitations) {
        this.invitations = invitations;
    }

    public record Invite(String username, String email, String displayName, String role, Integer maxConcurrentTickets) {}
    public record Activation(String token, String password) {}

    @PostMapping("/api/v1/admin/invitations")
    public ApiResponse<InvitationService.Issued> invite(@RequestBody Invite request) {
        return ApiResponse.ok(invitations.invite(request.username(), request.email(), request.displayName(),
                request.role(), request.maxConcurrentTickets()));
    }

    @PostMapping("/api/v1/admin/invitations/{id}")
    public ApiResponse<InvitationService.Issued> reissue(@PathVariable long id) {
        return ApiResponse.ok(invitations.issue(id));
    }

    @DeleteMapping("/api/v1/admin/invitations/{id}")
    public ApiResponse<Boolean> revoke(@PathVariable long id) {
        invitations.revoke(id);
        return ApiResponse.ok(true);
    }

    @PostMapping("/api/v1/auth/activate")
    public ApiResponse<LoginResponse> activate(@RequestBody Activation request) {
        return ApiResponse.ok(invitations.activate(request.token(), request.password()));
    }
}
