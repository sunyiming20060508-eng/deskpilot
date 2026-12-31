package com.deskpilot.server.auth.service;

import com.deskpilot.server.auth.dto.LoginRequest;
import com.deskpilot.server.auth.dto.LoginResponse;
import com.deskpilot.server.auth.dto.TenantPublicDto;
import com.deskpilot.server.common.exception.BusinessException;
import com.deskpilot.server.common.exception.ErrorCode;
import com.deskpilot.server.security.JwtTokenProvider;
import com.deskpilot.server.security.Role;
import com.deskpilot.server.security.TenantContext;
import com.deskpilot.server.security.TenantPrincipal;
import com.deskpilot.server.tenant.domain.SkillGroup;
import com.deskpilot.server.tenant.domain.Tenant;
import com.deskpilot.server.tenant.domain.UserAccount;
import com.deskpilot.server.tenant.mapper.TenantMapper;
import com.deskpilot.server.tenant.mapper.UserMapper;
import com.deskpilot.server.tenant.mapper.WorkspaceQueryMapper;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class AuthService {

    private final TenantMapper tenantMapper;
    private final UserMapper userMapper;
    private final WorkspaceQueryMapper workspaceQueryMapper;
    private final PasswordEncoder passwordEncoder;
    private final JwtTokenProvider jwtTokenProvider;

    public AuthService(
            TenantMapper tenantMapper,
            UserMapper userMapper,
            WorkspaceQueryMapper workspaceQueryMapper,
            PasswordEncoder passwordEncoder,
            JwtTokenProvider jwtTokenProvider
    ) {
        this.tenantMapper = tenantMapper;
        this.userMapper = userMapper;
        this.workspaceQueryMapper = workspaceQueryMapper;
        this.passwordEncoder = passwordEncoder;
        this.jwtTokenProvider = jwtTokenProvider;
    }

    public List<TenantPublicDto> listActiveTenants() {
        return tenantMapper.findAllActive().stream()
                .map(t -> new TenantPublicDto(t.getTenantCode(), t.getName(), t.getIndustry(), t.getDescription()))
                .toList();
    }

    public LoginResponse login(LoginRequest request) {
        Tenant tenant = tenantMapper.findActiveByCode(request.tenantCode().trim().toLowerCase());
        if (tenant == null) {
            throw new BusinessException(ErrorCode.INVALID_CREDENTIALS);
        }

        UserAccount user = userMapper.findActiveByTenantAndIdentifier(tenant.getId(), request.identifier().trim());
        if (user == null || !passwordEncoder.matches(request.password(), user.getPasswordHash())) {
            throw new BusinessException(ErrorCode.INVALID_CREDENTIALS);
        }

        Role role = Role.valueOf(user.getRole());
        TenantPrincipal principal = new TenantPrincipal(
                user.getId(),
                tenant.getId(),
                tenant.getTenantCode(),
                user.getUsername(),
                user.getDisplayName(),
                role, user.getSessionVersion()
        );
        String token = jwtTokenProvider.createToken(principal);
        List<String> groups = workspaceQueryMapper.findSkillGroupsByMember(tenant.getId(), user.getId())
                .stream()
                .map(SkillGroup::getName)
                .toList();

        return new LoginResponse(
                token,
                "Bearer",
                jwtTokenProvider.getExpirationSeconds(),
                new LoginResponse.UserProfile(
                        user.getId(),
                        tenant.getId(),
                        tenant.getTenantCode(),
                        tenant.getName(),
                        user.getUsername(),
                        user.getEmail(),
                        user.getDisplayName(),
                        role.name(),
                        user.getAgentStatus(),
                        groups
                )
        );
    }

    public LoginResponse.UserProfile currentProfile() {
        TenantPrincipal principal = TenantContext.require();
        Tenant tenant = tenantMapper.findById(principal.tenantId());
        UserAccount user = userMapper.findByTenantAndId(principal.tenantId(), principal.userId());
        if (tenant == null || user == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED, "用户或租户状态已失效");
        }
        List<String> groups = workspaceQueryMapper.findSkillGroupsByMember(tenant.getId(), user.getId())
                .stream()
                .map(SkillGroup::getName)
                .toList();

        return new LoginResponse.UserProfile(
                user.getId(),
                tenant.getId(),
                tenant.getTenantCode(),
                tenant.getName(),
                user.getUsername(),
                user.getEmail(),
                user.getDisplayName(),
                user.getRole(),
                user.getAgentStatus(),
                groups
        );
    }
}
