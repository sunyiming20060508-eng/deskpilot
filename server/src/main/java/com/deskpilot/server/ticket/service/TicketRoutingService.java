package com.deskpilot.server.ticket.service;

import com.deskpilot.server.tenant.domain.RoutingRule;
import com.deskpilot.server.tenant.domain.SkillGroup;
import com.deskpilot.server.tenant.mapper.WorkspaceQueryMapper;
import com.deskpilot.server.ticket.mapper.TicketMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 统一的工单路由决策服务：供真实建单与管理端路由试算共用，确保两者口径一致。
 */
@Service
public class TicketRoutingService {

    private static final String DEFAULT_FALLBACK_CATEGORY = "GENERAL";

    private final WorkspaceQueryMapper workspaceQueryMapper;
    private final TicketMapper ticketMapper;
    private final ObjectMapper objectMapper;

    public TicketRoutingService(
            WorkspaceQueryMapper workspaceQueryMapper,
            TicketMapper ticketMapper,
            ObjectMapper objectMapper
    ) {
        this.workspaceQueryMapper = workspaceQueryMapper;
        this.ticketMapper = ticketMapper;
        this.objectMapper = objectMapper;
    }

    public RoutingDecision resolveRouting(Long tenantId, String category, String title, String description) {
        String cleanCat = category == null ? "" : category.trim().toUpperCase(Locale.ROOT);
        String text = ((title == null ? "" : title) + " " + (description == null ? "" : description)).toLowerCase(Locale.ROOT);
        List<RoutingRule> rules = workspaceQueryMapper.findRoutingRulesByTenant(tenantId).stream()
                .filter(r -> Boolean.TRUE.equals(r.getActive()))
                .toList();

        // 1. 分类 + 关键词精确命中（按 rule_order ASC）
        for (RoutingRule rule : rules) {
            if (cleanCat.equalsIgnoreCase(rule.getCategory()) && containsAnyKeyword(text, rule.getKeywordsJson())) {
                return fromRule(rule, "CATEGORY_AND_KEYWORD");
            }
        }
        // 2. 任意规则关键词命中
        for (RoutingRule rule : rules) {
            if (containsAnyKeyword(text, rule.getKeywordsJson())) {
                return fromRule(rule, "KEYWORD");
            }
        }
        // 3. 分类命中
        for (RoutingRule rule : rules) {
            if (cleanCat.equalsIgnoreCase(rule.getCategory())) {
                return fromRule(rule, "CATEGORY");
            }
        }

        // 4. 无匹配时走明确的租户默认技能组兜底，不随普通业务规则的 rule_order 变化
        SkillGroup defaultGroup = resolveDefaultSkillGroup(tenantId, rules);
        if (defaultGroup != null) {
            RoutingRule defaultRule = findDefaultFallbackRule(rules, defaultGroup.getId());
            if (defaultRule != null) {
                return fromRule(defaultRule, "DEFAULT_FALLBACK");
            }
            return new RoutingDecision(
                    true,
                    "DEFAULT_GROUP_FALLBACK",
                    null,
                    "默认技能组兜底",
                    defaultGroup.getId(),
                    defaultGroup.getName(),
                    "P2",
                    false
            );
        }

        return new RoutingDecision(false, "NO_ACTIVE_RULE", null, null, null, null, "P2", false);
    }

    public Long defaultGroupId(Long tenantId) {
        SkillGroup group = resolveDefaultSkillGroup(tenantId, workspaceQueryMapper.findRoutingRulesByTenant(tenantId)
                .stream().filter(r -> Boolean.TRUE.equals(r.getActive())).toList());
        return group == null ? null : group.getId();
    }

    private SkillGroup resolveDefaultSkillGroup(Long tenantId, List<RoutingRule> activeRules) {
        List<SkillGroup> groups = workspaceQueryMapper.findSkillGroupsByTenant(tenantId);
        if (groups.isEmpty()) {
            return null;
        }

        Long configuredGroupId = readConfiguredDefaultSkillGroupId(tenantId);
        if (configuredGroupId != null) {
            for (SkillGroup group : groups) {
                if (configuredGroupId.equals(group.getId())) {
                    return group;
                }
            }
        }

        // 历史租户未写 defaultSkillGroupId 时，优先使用 GENERAL 兜底规则指向的组
        for (RoutingRule rule : activeRules) {
            if (DEFAULT_FALLBACK_CATEGORY.equalsIgnoreCase(rule.getCategory()) && rule.getTargetSkillGroupId() != null) {
                for (SkillGroup group : groups) {
                    if (rule.getTargetSkillGroupId().equals(group.getId())) {
                        return group;
                    }
                }
            }
        }

        // 其次查找编码以 _DEFAULT 结尾的默认组
        for (SkillGroup group : groups) {
            if (group.getGroupCode() != null && group.getGroupCode().toUpperCase(Locale.ROOT).endsWith("_DEFAULT")) {
                return group;
            }
        }

        // 最后按 tier ASC, id ASC 取租户第一个基础组
        return groups.get(0);
    }

    private RoutingRule findDefaultFallbackRule(List<RoutingRule> activeRules, Long defaultGroupId) {
        for (RoutingRule rule : activeRules) {
            if (DEFAULT_FALLBACK_CATEGORY.equalsIgnoreCase(rule.getCategory())
                    && defaultGroupId.equals(rule.getTargetSkillGroupId())
                    && isKeywordsEmpty(rule.getKeywordsJson())) {
                return rule;
            }
        }
        return null;
    }

    private Long readConfiguredDefaultSkillGroupId(Long tenantId) {
        try {
            String settingsJson = ticketMapper.findTenantSettingsJson(tenantId);
            if (settingsJson == null || settingsJson.isBlank()) {
                return null;
            }
            Map<String, Object> settings = objectMapper.readValue(settingsJson, new TypeReference<>() {});
            Object raw = settings.get("defaultSkillGroupId");
            if (raw instanceof Number n) {
                return n.longValue();
            }
            if (raw instanceof String s && !s.isBlank()) {
                return Long.parseLong(s.trim());
            }
        } catch (Exception ignored) {
            return null;
        }
        return null;
    }

    private RoutingDecision fromRule(RoutingRule rule, String matchReason) {
        return new RoutingDecision(
                true,
                matchReason,
                rule.getId(),
                rule.getName(),
                rule.getTargetSkillGroupId(),
                rule.getTargetSkillGroupName(),
                rule.getDefaultPriority(),
                Boolean.TRUE.equals(rule.getAutoAiEnabled())
        );
    }

    private boolean isKeywordsEmpty(String keywordsJson) {
        if (keywordsJson == null || keywordsJson.isBlank()) {
            return true;
        }
        try {
            List<String> keywords = objectMapper.readValue(keywordsJson, new TypeReference<>() {});
            return keywords == null || keywords.stream().allMatch(k -> k == null || k.isBlank());
        } catch (JsonProcessingException ignored) {
            return true;
        }
    }

    private boolean containsAnyKeyword(String text, String keywordsJson) {
        if (keywordsJson == null || keywordsJson.isBlank()) {
            return false;
        }
        try {
            List<String> keywords = objectMapper.readValue(keywordsJson, new TypeReference<>() {});
            for (String kw : keywords) {
                if (kw != null && !kw.isBlank() && text.contains(kw.toLowerCase(Locale.ROOT))) {
                    return true;
                }
            }
        } catch (JsonProcessingException ignored) {
            return false;
        }
        return false;
    }

    public record RoutingDecision(
            boolean matched,
            String matchReason,
            Long ruleId,
            String ruleName,
            Long targetSkillGroupId,
            String targetSkillGroupName,
            String defaultPriority,
            boolean autoAiEnabled
    ) {
    }
}
