package com.deskpilot.server.tenant.service;

import com.deskpilot.server.common.exception.BusinessException;
import com.deskpilot.server.common.exception.ErrorCode;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * C03: 可重复运行的企业租户与首位管理员初始化服务。
 * 单事务内建立企业、默认接待组、首位管理员、基础 SLA 策略（P0-P3）及人工兜底路由规则。
 * 已有同名租户时不覆盖已有配置，明确报告差异。
 */
@Service
public class TenantBootstrapService {

    private final JdbcTemplate jdbcTemplate;
    private final PasswordEncoder passwordEncoder;
    private final ObjectMapper objectMapper;

    public TenantBootstrapService(
            JdbcTemplate jdbcTemplate,
            PasswordEncoder passwordEncoder,
            ObjectMapper objectMapper
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.passwordEncoder = passwordEncoder;
        this.objectMapper = objectMapper;
    }

    @Transactional
    public BootstrapResult bootstrapTenant(BootstrapCommand cmd) {
        if (cmd == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "初始化参数不能为空");
        }
        String tenantCode = requireTrimmed(cmd.tenantCode(), "tenantCode").toLowerCase(Locale.ROOT);
        if (!tenantCode.matches("[a-z0-9][a-z0-9_-]{1,31}")) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "tenantCode 仅允许小写字母、数字、下划线和短横线（2-32 位）");
        }
        String tenantName = requireTrimmed(cmd.tenantName(), "tenantName");
        String industry = (cmd.industry() == null || cmd.industry().isBlank()) ? "Enterprise" : cmd.industry().trim();
        String adminUsername = requireTrimmed(cmd.adminUsername(), "adminUsername");
        String adminEmail = requireTrimmed(cmd.adminEmail(), "adminEmail");
        String adminDisplayName = (cmd.adminDisplayName() == null || cmd.adminDisplayName().isBlank())
                ? adminUsername : cmd.adminDisplayName().trim();
        String adminPassword = requireTrimmed(cmd.adminPassword(), "adminPassword");
        if (adminPassword.length() < 8) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "管理员初始密码长度至少 8 位");
        }

        List<Map<String, Object>> existingTenants = jdbcTemplate.queryForList(
                "SELECT id, name, industry, status FROM sys_tenant WHERE tenant_code = ?",
                tenantCode
        );
        if (!existingTenants.isEmpty()) {
            Map<String, Object> existing = existingTenants.get(0);
            Long existingTenantId = ((Number) existing.get("id")).longValue();
            List<String> diffs = new ArrayList<>();
            if (!tenantName.equals(existing.get("name"))) {
                diffs.add("name: existing='" + existing.get("name") + "', requested='" + tenantName + "'");
            }
            if (!industry.equals(existing.get("industry"))) {
                diffs.add("industry: existing='" + existing.get("industry") + "', requested='" + industry + "'");
            }
            Integer adminCnt = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM sys_user WHERE tenant_id = ? AND username = ?",
                    Integer.class, existingTenantId, adminUsername
            );
            if (adminCnt == null || adminCnt == 0) {
                diffs.add("adminUsername '" + adminUsername + "' not present in existing tenant");
            }
            return new BootstrapResult(
                    existingTenantId,
                    tenantCode,
                    null,
                    null,
                    true,
                    diffs,
                    "租户已存在，未覆盖现有配置"
            );
        }

        String ticketPrefix = (cmd.ticketPrefix() == null || cmd.ticketPrefix().isBlank())
                ? tenantCode.replaceAll("[^a-z0-9]", "").toUpperCase(Locale.ROOT)
                : cmd.ticketPrefix().trim().toUpperCase(Locale.ROOT);
        if (ticketPrefix.length() > 6) {
            ticketPrefix = ticketPrefix.substring(0, 6);
        }

        Map<String, Object> settings = new LinkedHashMap<>();
        settings.put("ticketPrefix", ticketPrefix);
        settings.put("deploymentMode", "HUMAN_ONLY");
        settings.put("onboardingCompleted", false);

        Long tenantId = jdbcTemplate.queryForObject("""
                INSERT INTO sys_tenant (tenant_code, name, industry, description, status, settings_json, created_at, updated_at)
                VALUES (?, ?, ?, ?, 'ACTIVE', CAST(? AS jsonb), NOW(), NOW())
                RETURNING id
                """, Long.class, tenantCode, tenantName, industry,
                cmd.description() == null ? (tenantName + " 客户支持空间") : cmd.description().trim(),
                toJson(settings));

        // 1. Default human support skill group
        String groupCode = ticketPrefix + "_DEFAULT";
        Long defaultGroupId = jdbcTemplate.queryForObject("""
                INSERT INTO sys_skill_group (tenant_id, group_code, name, description, tier, created_at)
                VALUES (?, ?, '默认人工接待组', '系统初始化创建的默认人工兜底接待组', 1, NOW())
                RETURNING id
                """, Long.class, tenantId, groupCode);

        jdbcTemplate.update("""
                UPDATE sys_tenant
                SET settings_json = jsonb_set(COALESCE(settings_json, '{}'::jsonb), '{defaultSkillGroupId}', to_jsonb(?::bigint), true),
                    updated_at = NOW()
                WHERE id = ?
                """, defaultGroupId, tenantId);

        // 2. First tenant ADMIN user
        String passwordHash = passwordEncoder.encode(adminPassword);
        Long adminUserId = jdbcTemplate.queryForObject("""
                INSERT INTO sys_user (
                    tenant_id, username, email, password_hash, display_name, role,
                    agent_status, max_concurrent_tickets, active, created_at, updated_at
                ) VALUES (
                    ?, ?, ?, ?, ?, 'ADMIN',
                    'ONLINE', 8, TRUE, NOW(), NOW()
                ) RETURNING id
                """, Long.class, tenantId, adminUsername, adminEmail, passwordHash, adminDisplayName);

        jdbcTemplate.update("""
                INSERT INTO sys_group_member (tenant_id, skill_group_id, user_id, priority_weight, created_at)
                VALUES (?, ?, ?, 10, NOW())
                """, tenantId, defaultGroupId, adminUserId);

        // 3. Baseline SLA policies (P0-P3)
        Object[][] policies = {
                {"P0", "P0 紧急阻断", 15, 120},
                {"P1", "P1 高优先级", 30, 240},
                {"P2", "P2 常规支持", 60, 720},
                {"P3", "P3 低优先级咨询", 120, 1440},
        };
        for (Object[] p : policies) {
            jdbcTemplate.update("""
                    INSERT INTO sla_policy (
                        tenant_id, priority, name, first_response_minutes, resolve_minutes,
                        warn_ratio, escalation_group_id, active, created_at, updated_at
                    ) VALUES (?, ?, ?, ?, ?, 0.80, ?, TRUE, NOW(), NOW())
                    """, tenantId, p[0], p[1], p[2], p[3], defaultGroupId);
        }

        // 4. Default human fallback routing rule (auto_ai_enabled = FALSE by default)
        jdbcTemplate.update("""
                INSERT INTO routing_rule (
                    tenant_id, name, category, keywords_json, target_skill_group_id,
                    default_priority, auto_ai_enabled, rule_order, active, created_at
                ) VALUES (?, '默认人工兜底路由', 'GENERAL', '[]'::jsonb, ?, 'P2', FALSE, 100, TRUE, NOW())
                """, tenantId, defaultGroupId);

        return new BootstrapResult(
                tenantId,
                tenantCode,
                adminUserId,
                defaultGroupId,
                false,
                List.of(),
                "已成功初始化企业租户、首位管理员、默认接待组与基础 SLA 策略"
        );
    }

    private String requireTrimmed(String val, String field) {
        if (val == null || val.isBlank()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, field + " 不能为空");
        }
        return val.trim();
    }

    private String toJson(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (JsonProcessingException ex) {
            return "{}";
        }
    }

    public record BootstrapCommand(
            String tenantCode,
            String tenantName,
            String industry,
            String description,
            String ticketPrefix,
            String adminUsername,
            String adminEmail,
            String adminDisplayName,
            String adminPassword
    ) {
    }

    public record BootstrapResult(
            Long tenantId,
            String tenantCode,
            Long adminUserId,
            Long defaultSkillGroupId,
            boolean alreadyExists,
            List<String> differences,
            String message
    ) {
    }
}
