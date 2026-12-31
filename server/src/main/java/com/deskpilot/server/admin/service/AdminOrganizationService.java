package com.deskpilot.server.admin.service;

import com.deskpilot.server.common.exception.BusinessException;
import com.deskpilot.server.common.exception.ErrorCode;
import com.deskpilot.server.common.util.SqlLikeEscaper;
import com.deskpilot.server.config.DeskPilotProperties;
import com.deskpilot.server.security.TenantContext;
import com.deskpilot.server.tenant.domain.RoutingRule;
import com.deskpilot.server.tenant.mapper.WorkspaceQueryMapper;
import com.deskpilot.server.ticket.service.TicketRoutingService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * D01/D02/D03: 租户内账号生命周期、技能组与接待容量、服务目录与路由规则管理。
 */
@Service
public class AdminOrganizationService {

    private static final Set<String> ALLOWED_ROLES = Set.of("CUSTOMER", "AGENT", "SUPERVISOR", "ADMIN");
    private static final Set<String> ALLOWED_PRIORITIES = Set.of("P0", "P1", "P2", "P3");

    private final JdbcTemplate jdbcTemplate;
    private final PasswordEncoder passwordEncoder;
    private final WorkspaceQueryMapper workspaceQueryMapper;
    private final TicketRoutingService ticketRoutingService;
    private final DeskPilotProperties properties;
    public record AccountAccessChanged(Long tenantId, Long userId) {}

    private final ApplicationEventPublisher events;
    private final ObjectMapper objectMapper;

    public AdminOrganizationService(
            JdbcTemplate jdbcTemplate,
            PasswordEncoder passwordEncoder,
            WorkspaceQueryMapper workspaceQueryMapper,
            TicketRoutingService ticketRoutingService,
            DeskPilotProperties properties,
            ObjectMapper objectMapper,
            ApplicationEventPublisher events
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.passwordEncoder = passwordEncoder;
        this.workspaceQueryMapper = workspaceQueryMapper;
        this.ticketRoutingService = ticketRoutingService;
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.events = events;
    }

    // ===================== D01: Users & Accounts =====================

    public Map<String, Object> listUsers(String role, String keyword, Boolean active, int page, int size) {
        Long tenantId = TenantContext.requireTenantId();
        int safePage = Math.max(1, page);
        int safeSize = Math.min(Math.max(1, size), 100);
        int offset = (safePage - 1) * safeSize;

        StringBuilder where = new StringBuilder(" WHERE u.tenant_id = ?");
        List<Object> params = new ArrayList<>();
        params.add(tenantId);

        if (role != null && !role.isBlank()) {
            where.append(" AND u.role = ?");
            params.add(role.trim().toUpperCase(Locale.ROOT));
        }
        if (active != null) {
            where.append(" AND u.active = ?");
            params.add(active);
        }
        String escapedKw = SqlLikeEscaper.escape(keyword);
        if (escapedKw != null) {
            where.append(" AND (u.username ILIKE ? ESCAPE '!' OR u.email ILIKE ? ESCAPE '!' OR u.display_name ILIKE ? ESCAPE '!')");
            String pattern = "%" + escapedKw + "%";
            params.add(pattern);
            params.add(pattern);
            params.add(pattern);
        }

        Long total = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM sys_user u" + where,
                Long.class,
                params.toArray()
        );

        List<Object> queryParams = new ArrayList<>(params);
        queryParams.add(safeSize);
        queryParams.add(offset);
        List<Map<String, Object>> items = jdbcTemplate.queryForList("""
                SELECT u.id, u.tenant_id AS "tenantId", u.username, u.email, u.display_name AS "displayName",
                       u.role, effective_agent_status(u.agent_status, u.agent_seen_at) AS "agentStatus", u.max_concurrent_tickets AS "maxConcurrentTickets",
                       u.active, u.created_at AS "createdAt",
                       CASE WHEN u.invitation_expires_at IS NULL THEN NULL
                            WHEN u.invitation_hash IS NULL THEN 'REVOKED'
                            WHEN u.invitation_expires_at <= NOW() THEN 'EXPIRED'
                            ELSE 'PENDING' END AS "invitationStatus",
                       COALESCE(w.active_cnt, 0) AS "activeTickets"
                FROM sys_user u
                LEFT JOIN (
                    SELECT assignee_id, COUNT(*) AS active_cnt
                    FROM tkt_ticket
                    WHERE tenant_id = ? AND assignee_id IS NOT NULL
                      AND status IN ('IN_PROGRESS', 'WAITING_CUSTOMER', 'WAITING_APPROVAL')
                    GROUP BY assignee_id
                ) w ON w.assignee_id = u.id
                """ + where + " ORDER BY u.id ASC LIMIT ? OFFSET ?",
                prepend(tenantId, queryParams).toArray()
        );

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("items", items);
        result.put("total", total == null ? 0L : total);
        result.put("page", safePage);
        result.put("size", safeSize);
        return result;
    }

    @Transactional
    public Map<String, Object> createUser(
            String username,
            String email,
            String displayName,
            String role,
            String password,
            Integer maxConcurrentTickets
    ) {
        Long tenantId = TenantContext.requireTenantId();
        String cleanUsername = requireNonBlank(username, "username");
        String cleanEmail = requireNonBlank(email, "email");
        String cleanDisplayName = (displayName == null || displayName.isBlank()) ? cleanUsername : displayName.trim();
        String normalizedRole = requireNonBlank(role, "role").toUpperCase(Locale.ROOT);
        if (!ALLOWED_ROLES.contains(normalizedRole)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "非法角色，允许值: CUSTOMER/AGENT/SUPERVISOR/ADMIN");
        }
        String rawPwd = requireNonBlank(password, "password");
        if (rawPwd.length() < 8) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "初始密码长度不能少于 8 位");
        }

        Integer dup = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM sys_user WHERE tenant_id = ? AND (username = ? OR email = ?)",
                Integer.class, tenantId, cleanUsername, cleanEmail
        );
        if (dup != null && dup > 0) {
            throw new BusinessException(ErrorCode.CONFLICT, "用户名或邮箱在本租户内已存在");
        }

        int capacity = "CUSTOMER".equals(normalizedRole) ? 0
                : Math.min(Math.max(1, maxConcurrentTickets == null ? 6 : maxConcurrentTickets), 50);
        String initAgentStatus = "CUSTOMER".equals(normalizedRole) ? "OFFLINE" : "OFFLINE";

        Long id = jdbcTemplate.queryForObject("""
                INSERT INTO sys_user (
                    tenant_id, username, email, password_hash, display_name, role,
                    agent_status, max_concurrent_tickets, active, created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, TRUE, NOW(), NOW())
                RETURNING id
                """, Long.class, tenantId, cleanUsername, cleanEmail, passwordEncoder.encode(rawPwd),
                cleanDisplayName, normalizedRole, initAgentStatus, capacity);

        return Map.of(
                "id", id,
                "tenantId", tenantId,
                "username", cleanUsername,
                "email", cleanEmail,
                "displayName", cleanDisplayName,
                "role", normalizedRole,
                "maxConcurrentTickets", capacity,
                "active", true
        );
    }

    @Transactional
    public Map<String, Object> updateUser(Long userId, String role, Boolean active, Integer maxConcurrentTickets) {
        Long tenantId = TenantContext.requireTenantId();
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT id, role, active, max_concurrent_tickets, invitation_expires_at FROM sys_user WHERE tenant_id = ? AND id = ? FOR UPDATE",
                tenantId, userId
        );
        if (rows.isEmpty()) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "用户不存在或不属于当前租户");
        }
        if (rows.get(0).get("invitation_expires_at") != null) {
            throw new BusinessException(ErrorCode.CONFLICT, "请先完成邀请激活，待激活账号不能直接启用或编辑");
        }
        String nextRole = (role != null && !role.isBlank())
                ? role.trim().toUpperCase(Locale.ROOT)
                : String.valueOf(rows.get(0).get("role"));
        if (!ALLOWED_ROLES.contains(nextRole)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "非法角色: " + nextRole);
        }
        boolean nextActive = active != null ? active : Boolean.TRUE.equals(rows.get(0).get("active"));
        int nextCap = maxConcurrentTickets != null
                ? Math.min(Math.max(0, maxConcurrentTickets), 50)
                : ((Number) rows.get(0).get("max_concurrent_tickets")).intValue();

        jdbcTemplate.update("""
                UPDATE sys_user
                SET role = ?,
                    active = ?,
                    session_version = session_version + CASE WHEN active AND NOT ? THEN 1 ELSE 0 END,
                    max_concurrent_tickets = ?,
                    agent_status = CASE WHEN ? = FALSE THEN 'OFFLINE' ELSE agent_status END,
                    updated_at = NOW()
                WHERE tenant_id = ? AND id = ?
                """, nextRole, nextActive, nextActive, nextCap, nextActive && !"CUSTOMER".equals(nextRole), tenantId, userId);

        if (!nextActive || !nextRole.equals(rows.get(0).get("role"))) {
            events.publishEvent(new AccountAccessChanged(tenantId, userId));
        }

        Integer pendingHandoverCount = jdbcTemplate.queryForObject("""
                SELECT COUNT(*)
                FROM tkt_ticket
                WHERE tenant_id = ? AND assignee_id = ?
                  AND status IN ('IN_PROGRESS', 'WAITING_CUSTOMER', 'WAITING_APPROVAL')
                """, Integer.class, tenantId, userId);

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("id", userId);
        res.put("role", nextRole);
        res.put("active", nextActive);
        res.put("maxConcurrentTickets", nextCap);
        res.put("pendingHandoverTickets", pendingHandoverCount == null ? 0 : pendingHandoverCount);
        return res;
    }

    // ===================== D02: Skill Groups & Members =====================

    private void requireActiveGroup(Long tenantId, Long id) {
        if (jdbcTemplate.queryForList("""
                SELECT id FROM sys_skill_group WHERE tenant_id=? AND id=? AND replacement_group_id IS NULL FOR SHARE
                """, Long.class, tenantId, id).isEmpty()) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "技能组不存在或已停用");
        }
    }

    public record GroupImpact(boolean defaultGroup, List<Map<String, Object>> rules,
                              List<Map<String, Object>> tickets, List<String> policies,
                              List<String> escalations, String revision) {}

    @Transactional
    public GroupImpact groupImpact(Long groupId) {
        Long tenant = TenantContext.requireTenantId();
        requireActiveGroup(tenant, groupId);
        return readImpact(tenant, groupId, false);
    }

    private GroupImpact readImpact(Long tenant, Long groupId, boolean lock) {
        boolean fallback = groupId.equals(ticketRoutingService.defaultGroupId(tenant));
        var rules = jdbcTemplate.queryForList("""
                SELECT id, name, active FROM routing_rule
                WHERE tenant_id=? AND target_skill_group_id=? ORDER BY id
                """, tenant, groupId);
        var tickets = jdbcTemplate.queryForList("""
                SELECT id, ticket_no AS "ticketNo", title, status FROM tkt_ticket
                WHERE tenant_id=? AND skill_group_id=? AND status NOT IN ('CLOSED','RESOLVED') ORDER BY id
                """ + (lock ? " FOR UPDATE" : ""), tenant, groupId);
        var policies = jdbcTemplate.queryForList("""
                SELECT name FROM sla_policy WHERE tenant_id=? AND escalation_group_id=? ORDER BY id
                """, String.class, tenant, groupId);
        var escalations = jdbcTemplate.queryForList("""
                SELECT name FROM sys_skill_group WHERE tenant_id=? AND escalation_group_id=?
                AND replacement_group_id IS NULL ORDER BY id
                """, String.class, tenant, groupId);
        String snapshot = toJson(List.of(tenant, groupId, fallback, rules, tickets, policies, escalations));
        String revision = java.util.UUID.nameUUIDFromBytes(snapshot.getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
        return new GroupImpact(fallback, rules, tickets, policies, escalations, revision);
    }

    @Transactional
    public Map<String, Object> retireGroup(Long source, Long target, String revision) {
        Long tenant = TenantContext.requireTenantId();
        if (target == null || source.equals(target)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请选择其他启用中的技能组");
        }
        // Serialize replacements within the tenant and block new references until commit.
        var active = jdbcTemplate.queryForList("""
                SELECT id FROM sys_skill_group WHERE tenant_id=? AND replacement_group_id IS NULL ORDER BY id FOR UPDATE
                """, Long.class, tenant);
        if (!active.contains(source) || !active.contains(target)) {
            throw new BusinessException(ErrorCode.CONFLICT, "原组或替代组不可用，请刷新技能组");
        }
        boolean cycle = Boolean.TRUE.equals(jdbcTemplate.queryForObject("""
                WITH RECURSIVE chain AS (
                    SELECT id, escalation_group_id FROM sys_skill_group WHERE tenant_id=? AND id=?
                    UNION
                    SELECT g.id, g.escalation_group_id FROM sys_skill_group g
                    JOIN chain c ON g.id=c.escalation_group_id WHERE g.tenant_id=?
                ) SELECT EXISTS(SELECT 1 FROM chain WHERE id=?)
                """, Boolean.class, tenant, target, tenant, source));
        if (cycle) throw new BusinessException(ErrorCode.CONFLICT, "替代组会形成循环升级，请选择其他组");
        GroupImpact impact = readImpact(tenant, source, true);
        if (!impact.revision().equals(revision)) {
            throw new BusinessException(ErrorCode.CONFLICT, "影响范围已变化，请刷新预览后重新确认");
        }
        if (impact.defaultGroup()) {
            jdbcTemplate.update("""
                    UPDATE sys_tenant SET settings_json=jsonb_set(settings_json,'{defaultSkillGroupId}',to_jsonb(?::bigint)),
                    updated_at=NOW() WHERE id=?
                    """, target, tenant);
        }
        int rules = jdbcTemplate.update("UPDATE routing_rule SET target_skill_group_id=? WHERE tenant_id=? AND target_skill_group_id=?",
                target, tenant, source);
        jdbcTemplate.update("UPDATE sla_policy SET escalation_group_id=? WHERE tenant_id=? AND escalation_group_id=?",
                target, tenant, source);
        jdbcTemplate.update("""
                UPDATE sys_skill_group SET escalation_group_id=? WHERE tenant_id=? AND escalation_group_id=?
                AND replacement_group_id IS NULL
                """, target, tenant, source);
        int moved = jdbcTemplate.update("""
                WITH moved AS (
                    UPDATE tkt_ticket SET skill_group_id=?, version=version+1, updated_at=NOW()
                    WHERE tenant_id=? AND skill_group_id=? AND status NOT IN ('RESOLVED','CLOSED') RETURNING id
                )
                INSERT INTO tkt_event_log(tenant_id,ticket_id,event_type,actor_type,actor_id,payload_json,created_at)
                SELECT ?,id,'SKILL_GROUP_REPLACED','ADMIN',?,
                    jsonb_build_object('previousSkillGroupId',?::bigint,'targetSkillGroupId',?::bigint),NOW() FROM moved
                """, target, tenant, source, tenant, TenantContext.requireUserId(), source, target);
        // Keep the redirect one hop long even if a replacement is retired later.
        jdbcTemplate.update("""
                UPDATE sys_skill_group SET replacement_group_id=? WHERE tenant_id=? AND (id=? OR replacement_group_id=?)
                """, target, tenant, source, source);
        return Map.of("movedTickets", moved, "updatedRules", rules);
    }

    public List<Map<String, Object>> listSkillGroupsWithMembers() {
        Long tenantId = TenantContext.requireTenantId();
        List<Map<String, Object>> groups = jdbcTemplate.queryForList("""
                SELECT sg.id, sg.tenant_id AS "tenantId", sg.group_code AS "groupCode", sg.name,
                       sg.description, sg.tier, sg.escalation_group_id AS "escalationGroupId",
                       (SELECT COUNT(*) FROM tkt_ticket t WHERE t.tenant_id = sg.tenant_id AND t.skill_group_id = sg.id
                         AND t.status NOT IN ('RESOLVED', 'CLOSED')) AS "activeTicketCount"
                FROM sys_skill_group sg
                WHERE sg.tenant_id = ? AND sg.replacement_group_id IS NULL
                ORDER BY sg.tier ASC, sg.id ASC
                """, tenantId);

        for (Map<String, Object> g : groups) {
            Long gid = ((Number) g.get("id")).longValue();
            List<Map<String, Object>> members = jdbcTemplate.queryForList("""
                    SELECT gm.user_id AS "userId", u.username, u.display_name AS "displayName",
                           u.role, effective_agent_status(u.agent_status, u.agent_seen_at) AS "agentStatus", u.active,
                           u.max_concurrent_tickets AS "maxConcurrentTickets",
                           gm.priority_weight AS "priorityWeight",
                           (SELECT COUNT(*) FROM tkt_ticket t WHERE t.tenant_id = u.tenant_id AND t.assignee_id = u.id
                             AND t.status IN ('IN_PROGRESS', 'WAITING_CUSTOMER', 'WAITING_APPROVAL')) AS "currentLoad"
                    FROM sys_group_member gm
                    JOIN sys_user u ON u.id = gm.user_id AND u.tenant_id = gm.tenant_id
                    WHERE gm.tenant_id = ? AND gm.skill_group_id = ?
                    ORDER BY gm.priority_weight DESC, u.id ASC
                    """, tenantId, gid);
            g.put("members", members);
        }
        return groups;
    }

    @Transactional
    public Map<String, Object> createSkillGroup(String groupCode, String name, String description, Integer tier, Long escalationGroupId) {
        Long tenantId = TenantContext.requireTenantId();
        if (escalationGroupId != null) requireActiveGroup(tenantId, escalationGroupId);
        String code = requireNonBlank(groupCode, "groupCode").toUpperCase(Locale.ROOT);
        String cleanName = requireNonBlank(name, "name");
        int safeTier = (tier == null || tier < 1) ? 1 : Math.min(tier, 3);
        Integer dup = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM sys_skill_group WHERE tenant_id = ? AND group_code = ?",
                Integer.class, tenantId, code
        );
        if (dup != null && dup > 0) {
            throw new BusinessException(ErrorCode.CONFLICT, "技能组编码已存在: " + code);
        }
        Long id = jdbcTemplate.queryForObject("""
                INSERT INTO sys_skill_group (tenant_id, group_code, name, description, tier, escalation_group_id, created_at)
                VALUES (?, ?, ?, ?, ?, ?, NOW())
                RETURNING id
                """, Long.class, tenantId, code, cleanName, description == null ? "" : description.trim(), safeTier, escalationGroupId);
        return Map.of("id", id, "groupCode", code, "name", cleanName, "tier", safeTier);
    }

    @Transactional
    public void upsertGroupMember(Long skillGroupId, Long userId, Integer priorityWeight) {
        Long tenantId = TenantContext.requireTenantId();
        int weight = priorityWeight == null ? 10 : Math.min(Math.max(1, priorityWeight), 100);
        requireActiveGroup(tenantId, skillGroupId);
        Integer uCnt = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM sys_user WHERE tenant_id = ? AND id = ? AND role IN ('AGENT', 'SUPERVISOR', 'ADMIN')",
                Integer.class, tenantId, userId
        );
        if (uCnt == null || uCnt == 0) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "技能组或坐席不存在");
        }
        jdbcTemplate.update("""
                INSERT INTO sys_group_member (tenant_id, skill_group_id, user_id, priority_weight, created_at)
                VALUES (?, ?, ?, ?, NOW())
                ON CONFLICT (skill_group_id, user_id) DO UPDATE SET priority_weight = EXCLUDED.priority_weight
                """, tenantId, skillGroupId, userId, weight);
    }

    @Transactional
    public void removeGroupMember(Long skillGroupId, Long userId) {
        Long tenantId = TenantContext.requireTenantId();
        requireActiveGroup(tenantId, skillGroupId);
        jdbcTemplate.update(
                "DELETE FROM sys_group_member WHERE tenant_id = ? AND skill_group_id = ? AND user_id = ?",
                tenantId, skillGroupId, userId
        );
    }

    // ===================== D03: Service Catalog & Routing Rules =====================

    public List<Map<String, Object>> listServiceCategories(boolean activeOnly) {
        Long tenantId = TenantContext.requireTenantId();
        String sql = """
                SELECT id, tenant_id AS "tenantId", category_code AS "categoryCode", name, description,
                       sort_order AS "sortOrder", active
                FROM tkt_service_category
                WHERE tenant_id = ?
                """ + (activeOnly ? " AND active = TRUE" : "") + " ORDER BY sort_order ASC, id ASC";
        return jdbcTemplate.queryForList(sql, tenantId);
    }

    @Transactional
    public Map<String, Object> upsertServiceCategory(
            String categoryCode,
            String name,
            String description,
            Integer sortOrder,
            Boolean active
    ) {
        Long tenantId = TenantContext.requireTenantId();
        String code = requireNonBlank(categoryCode, "categoryCode").toUpperCase(Locale.ROOT);
        String cleanName = requireNonBlank(name, "name");
        int order = sortOrder == null ? 100 : sortOrder;
        boolean isActive = active == null || active;
        Long id = jdbcTemplate.queryForObject("""
                INSERT INTO tkt_service_category (tenant_id, category_code, name, description, sort_order, active, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, NOW(), NOW())
                ON CONFLICT (tenant_id, category_code) DO UPDATE SET
                    name = EXCLUDED.name,
                    description = EXCLUDED.description,
                    sort_order = EXCLUDED.sort_order,
                    active = EXCLUDED.active,
                    updated_at = NOW()
                RETURNING id
                """, Long.class, tenantId, code, cleanName, description == null ? "" : description.trim(), order, isActive);
        return Map.of("id", id, "categoryCode", code, "name", cleanName, "sortOrder", order, "active", isActive);
    }

    @Transactional
    public Map<String, Object> createRoutingRule(
            String name,
            String category,
            List<String> keywords,
            Long targetSkillGroupId,
            String defaultPriority,
            Boolean autoAiEnabled,
            Integer ruleOrder
    ) {
        Long tenantId = TenantContext.requireTenantId();
        String cleanName = requireNonBlank(name, "name");
        String cleanCat = requireNonBlank(category, "category").toUpperCase(Locale.ROOT);
        String prio = (defaultPriority == null || defaultPriority.isBlank()) ? "P2" : defaultPriority.trim().toUpperCase(Locale.ROOT);
        if (!ALLOWED_PRIORITIES.contains(prio)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "非法默认优先级");
        }
        requireActiveGroup(tenantId, targetSkillGroupId);
        int order = ruleOrder == null ? 100 : ruleOrder;
        String kwJson = toJson(keywords == null ? List.of() : keywords);
        Long id = jdbcTemplate.queryForObject("""
                INSERT INTO routing_rule (
                    tenant_id, name, category, keywords_json, target_skill_group_id,
                    default_priority, auto_ai_enabled, rule_order, active, created_at
                ) VALUES (?, ?, ?, CAST(? AS jsonb), ?, ?, ?, ?, TRUE, NOW())
                RETURNING id
                """, Long.class, tenantId, cleanName, cleanCat, kwJson, targetSkillGroupId,
                prio, Boolean.TRUE.equals(autoAiEnabled), order);
        return Map.of("id", id, "name", cleanName, "category", cleanCat, "ruleOrder", order);
    }

    @Transactional
    public void deleteRoutingRule(Long ruleId) {
        Long tenantId = TenantContext.requireTenantId();
        int deleted = jdbcTemplate.update("DELETE FROM routing_rule WHERE tenant_id = ? AND id = ?", tenantId, ruleId);
        if (deleted == 0) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "路由规则不存在或不属于当前租户");
        }
    }

    public Map<String, Object> dryRunRouting(String category, String title, String description) {
        Long tenantId = TenantContext.requireTenantId();
        TicketRoutingService.RoutingDecision decision = ticketRoutingService.resolveRouting(tenantId, category, title, description);

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("matched", decision.matched());
        res.put("matchReason", decision.matchReason());
        if (decision.matched()) {
            res.put("ruleId", decision.ruleId());
            res.put("ruleName", decision.ruleName());
            res.put("targetSkillGroupId", decision.targetSkillGroupId());
            res.put("targetSkillGroupName", decision.targetSkillGroupName());
            res.put("defaultPriority", decision.defaultPriority());
            res.put("autoAiEnabled", decision.autoAiEnabled() && properties.getDeployment().isAutoAiAllowed());
        }
        return res;
    }

    public Map<String, Object> getDeploymentCapabilities() {
        var dep = properties.getDeployment();
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("deploymentMode", dep.getMode());
        map.put("autoAiAllowed", dep.isAutoAiAllowed());
        map.put("copilotDraftAllowed", dep.isCopilotDraftAllowed());
        map.put("allowMockTools", dep.isAllowMockTools());
        map.put("embeddingModel", dep.getEmbeddingModel());
        map.put("embeddingDimension", dep.getEmbeddingDimension());
        return map;
    }

    private List<Object> prepend(Object first, List<Object> rest) {
        List<Object> all = new ArrayList<>(rest.size() + 1);
        all.add(first);
        all.addAll(rest);
        return all;
    }

    private String requireNonBlank(String val, String field) {
        if (val == null || val.isBlank()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, field + " 不能为空");
        }
        return val.trim();
    }

    private String toJson(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (JsonProcessingException ex) {
            return "[]";
        }
    }
}
