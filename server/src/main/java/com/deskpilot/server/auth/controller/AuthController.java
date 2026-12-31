package com.deskpilot.server.auth.controller;

import com.deskpilot.server.auth.dto.LoginRequest;
import com.deskpilot.server.auth.dto.LoginResponse;
import com.deskpilot.server.auth.dto.TenantPublicDto;
import com.deskpilot.server.auth.service.AuthService;
import com.deskpilot.server.common.api.ApiResponse;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    @GetMapping("/tenants")
    public ApiResponse<List<TenantPublicDto>> listTenants() {
        return ApiResponse.ok(authService.listActiveTenants());
    }

    @PostMapping("/login")
    public ApiResponse<LoginResponse> login(@Valid @RequestBody LoginRequest request) {
        return ApiResponse.ok(authService.login(request));
    }

    @GetMapping("/me")
    public ApiResponse<LoginResponse.UserProfile> me() {
        return ApiResponse.ok(authService.currentProfile());
    }
}
