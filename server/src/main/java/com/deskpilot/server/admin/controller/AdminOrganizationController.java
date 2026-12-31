package com.deskpilot.server.admin.controller;

import com.deskpilot.server.admin.service.AdminOrganizationService;
import com.deskpilot.server.common.api.ApiResponse;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
public class AdminOrganizationController {

    private final AdminOrganizationService orgService;

    public AdminOrganizationController(AdminOrganizationService orgService) {
        this.orgService = orgService;
    }

    // ---- D01: Users ----
    @GetMapping("/api/v1/admin/users")
    public ApiResponse<Map<String, Object>> listUsers(
            @RequestParam(required = false) String role,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Boolean active,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return ApiResponse.ok(orgService.listUsers(role, keyword, active, page, size));
    }

    @PostMapping("/api/v1/admin/users")
    public ApiResponse<Map<String, Object>> createUser(@RequestBody CreateUserRequest req) {
        return ApiResponse.ok(orgService.createUser(
                req.username(), req.email(), req.displayName(), req.role(), req.password(), req.maxConcurrentTickets()
        ));
    }

    @PatchMapping("/api/v1/admin/users/{id}")
    public ApiResponse<Map<String, Object>> updateUser(@PathVariable Long id, @RequestBody UpdateUserRequest req) {
        return ApiResponse.ok(orgService.updateUser(id, req.role(), req.active(), req.maxConcurrentTickets()));
    }

    // ---- D02: Skill Groups & Members ----
    @GetMapping("/api/v1/admin/skill-groups")
    public ApiResponse<List<Map<String, Object>>> listSkillGroups() {
        return ApiResponse.ok(orgService.listSkillGroupsWithMembers());
    }

    @PostMapping("/api/v1/admin/skill-groups")
    public ApiResponse<Map<String, Object>> createSkillGroup(@RequestBody CreateSkillGroupRequest req) {
        return ApiResponse.ok(orgService.createSkillGroup(
                req.groupCode(), req.name(), req.description(), req.tier(), req.escalationGroupId()
        ));
    }

    public record RetireGroupRequest(Long replacementGroupId, String revision) {}

    @GetMapping("/api/v1/admin/skill-groups/{groupId}/retirement")
    public ApiResponse<AdminOrganizationService.GroupImpact> groupImpact(@PathVariable Long groupId) {
        return ApiResponse.ok(orgService.groupImpact(groupId));
    }

    @PostMapping("/api/v1/admin/skill-groups/{groupId}/retirement")
    public ApiResponse<Map<String, Object>> retireGroup(@PathVariable Long groupId, @RequestBody RetireGroupRequest req) {
        return ApiResponse.ok(orgService.retireGroup(groupId, req.replacementGroupId(), req.revision()));
    }

    @PutMapping("/api/v1/admin/skill-groups/{groupId}/members/{userId}")
    public ApiResponse<Map<String, Object>> upsertGroupMember(
            @PathVariable Long groupId,
            @PathVariable Long userId,
            @RequestBody(required = false) GroupMemberWeightRequest req
    ) {
        orgService.upsertGroupMember(groupId, userId, req == null ? 10 : req.priorityWeight());
        return ApiResponse.ok(Map.of("skillGroupId", groupId, "userId", userId));
    }

    @DeleteMapping("/api/v1/admin/skill-groups/{groupId}/members/{userId}")
    public ApiResponse<Map<String, Object>> removeGroupMember(@PathVariable Long groupId, @PathVariable Long userId) {
        orgService.removeGroupMember(groupId, userId);
        return ApiResponse.ok(Map.of("removed", true));
    }

    // ---- D03: Service Categories & Routing Rules ----
    @GetMapping("/api/v1/admin/service-categories")
    public ApiResponse<List<Map<String, Object>>> listAdminServiceCategories() {
        return ApiResponse.ok(orgService.listServiceCategories(false));
    }

    @GetMapping("/api/v1/portal/service-categories")
    public ApiResponse<List<Map<String, Object>>> listPortalServiceCategories() {
        return ApiResponse.ok(orgService.listServiceCategories(true));
    }

    @PutMapping("/api/v1/admin/service-categories")
    public ApiResponse<Map<String, Object>> upsertServiceCategory(@RequestBody ServiceCategoryRequest req) {
        return ApiResponse.ok(orgService.upsertServiceCategory(
                req.categoryCode(), req.name(), req.description(), req.sortOrder(), req.active()
        ));
    }

    @PostMapping("/api/v1/admin/routing-rules")
    public ApiResponse<Map<String, Object>> createRoutingRule(@RequestBody CreateRoutingRuleRequest req) {
        return ApiResponse.ok(orgService.createRoutingRule(
                req.name(), req.category(), req.keywords(), req.targetSkillGroupId(),
                req.defaultPriority(), req.autoAiEnabled(), req.ruleOrder()
        ));
    }

    @DeleteMapping("/api/v1/admin/routing-rules/{id}")
    public ApiResponse<Map<String, Object>> deleteRoutingRule(@PathVariable Long id) {
        orgService.deleteRoutingRule(id);
        return ApiResponse.ok(Map.of("deleted", true));
    }

    @PostMapping("/api/v1/admin/routing-rules/dry-run")
    public ApiResponse<Map<String, Object>> dryRunRouting(@RequestBody DryRunRoutingRequest req) {
        return ApiResponse.ok(orgService.dryRunRouting(req.category(), req.title(), req.description()));
    }

    @GetMapping("/api/v1/admin/capabilities")
    public ApiResponse<Map<String, Object>> capabilities() {
        return ApiResponse.ok(orgService.getDeploymentCapabilities());
    }

    public record CreateUserRequest(
            String username, String email, String displayName, String role, String password, Integer maxConcurrentTickets
    ) {}

    public record UpdateUserRequest(String role, Boolean active, Integer maxConcurrentTickets) {}

    public record CreateSkillGroupRequest(
            String groupCode, String name, String description, Integer tier, Long escalationGroupId
    ) {}

    public record GroupMemberWeightRequest(Integer priorityWeight) {}

    public record ServiceCategoryRequest(
            String categoryCode, String name, String description, Integer sortOrder, Boolean active
    ) {}

    public record CreateRoutingRuleRequest(
            String name, String category, List<String> keywords, Long targetSkillGroupId,
            String defaultPriority, Boolean autoAiEnabled, Integer ruleOrder
    ) {}

    public record DryRunRoutingRequest(String category, String title, String description) {}
}
