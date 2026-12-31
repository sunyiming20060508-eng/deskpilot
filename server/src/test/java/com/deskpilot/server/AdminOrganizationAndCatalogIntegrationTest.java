package com.deskpilot.server;

import com.deskpilot.server.tenant.service.TenantBootstrapService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class AdminOrganizationAndCatalogIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private TenantBootstrapService bootstrapService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    @org.springframework.transaction.annotation.Transactional
    void staffInvitationLifecycle() throws Exception {
        var tenant = bootstrapService.bootstrapTenant(new TenantBootstrapService.BootstrapCommand(
                "inviteflow", "Invitation test", "SaaS", "Test", "INV",
                "invite_admin", "admin@example.org", "Admin", "AdminPass123!"));
        String admin = "Bearer " + login("inviteflow", "invite_admin", "AdminPass123!");
        String path = "/api/v1/admin/invitations";
        var request = Map.of("username", "new_agent", "email", "new@example.org", "role", "AGENT");
        var response = mockMvc.perform(post(path).header("Authorization", admin)
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsBytes(request)))
                .andExpect(status().isOk()).andReturn();
        JsonNode issued = objectMapper.readTree(response.getResponse().getContentAsByteArray()).get("data");
        long id = issued.get("id").asLong();
        String token = issued.get("token").asText();
        assertThat(jdbcTemplate.queryForObject("SELECT active FROM sys_user WHERE id=?", Boolean.class, id)).isFalse();
        assertThat(jdbcTemplate.queryForObject("SELECT invitation_hash FROM sys_user WHERE id=?", String.class, id))
                .isNotEqualTo(token);
        mockMvc.perform(patch("/api/v1/admin/users/" + id).header("Authorization", admin)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"active\":true}"))
                .andExpect(status().isConflict());
        String link = path + "/" + id;
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete(link)
                        .header("Authorization", admin)).andExpect(status().isOk());
        activate(token).andExpect(status().isBadRequest());
        String expired = reissue(link, admin);
        jdbcTemplate.update("UPDATE sys_user SET invitation_expires_at=NOW() WHERE id=?", id);
        activate(expired).andExpect(status().isBadRequest());
        String old = reissue(link, admin);
        String fresh = reissue(link, admin);
        activate(old).andExpect(status().isBadRequest());
        activate(fresh).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.user.tenantCode").value(tenant.tenantCode()))
                .andExpect(jsonPath("$.data.user.role").value("AGENT"));
        activate(fresh).andExpect(status().isBadRequest());
        String agent = login("inviteflow", "new_agent", "NewStaff123!");
        mockMvc.perform(post(path).header("Authorization", "Bearer " + agent)
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsBytes(request)))
                .andExpect(status().isForbidden());
        mockMvc.perform(post(link).header("Authorization", admin)).andExpect(status().isNotFound());
    }

    private String reissue(String path, String admin) throws Exception {
        var result = mockMvc.perform(post(path).header("Authorization", admin)).andExpect(status().isOk()).andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsByteArray()).at("/data/token").asText();
    }

    private org.springframework.test.web.servlet.ResultActions activate(String token) throws Exception {
        return mockMvc.perform(post("/api/v1/auth/activate").contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsBytes(Map.of("token", token, "password", "NewStaff123!"))));
    }

    @Test
    void d01d02d03_fullTenantOnboardingOrgRoutingAndCapacityFlow() throws Exception {
        String tenantCode = "orgflow_" + (System.currentTimeMillis() % 100000);
        Long tenantId = null;
        try {
            // 1. 初始化空租户（零知识库）
            var boot = bootstrapService.bootstrapTenant(new TenantBootstrapService.BootstrapCommand(
                    tenantCode, "组织流测试租户", "SaaS", "组织与路由验收租户", "ORG",
                    "admin_org", "admin@" + tenantCode + ".com", "租户管理员", "AdminPass123!"
            ));
            tenantId = boot.tenantId();
            String adminToken = login(tenantCode, "admin_org", "AdminPass123!");

            // D01: 创建客户、坐席、主管并验证各自可登录
            long customerId = createUser(adminToken, "cust_1", "cust1@" + tenantCode + ".com", "客户甲", "CUSTOMER", "CustPass123!", 0);
            long agentId = createUser(adminToken, "agent_1", "agent1@" + tenantCode + ".com", "坐席甲", "AGENT", "AgentPass123!", 2);
            long supId = createUser(adminToken, "sup_1", "sup1@" + tenantCode + ".com", "主管甲", "SUPERVISOR", "SupPass123!", 4);
            assertThat(customerId).isPositive();
            assertThat(supId).isPositive();

            String customerToken = login(tenantCode, "cust_1", "CustPass123!");
            String agentToken = login(tenantCode, "agent_1", "AgentPass123!");
            String supToken = login(tenantCode, "sup_1", "SupPass123!");
            assertThat(supToken).isNotBlank();

            // 已打开的主管工作台随账号调整切换权限。
            for (String role : List.of("AGENT", "SUPERVISOR")) {
                mockMvc.perform(patch("/api/v1/admin/users/" + supId)
                                .header("Authorization", "Bearer " + adminToken)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(Map.of("role", role))))
                        .andExpect(status().isOk());
                mockMvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + supToken))
                        .andExpect(status().isOk()).andExpect(jsonPath("$.data.role").value(role));
                mockMvc.perform(get("/api/v1/admin/qa/audits").header("Authorization", "Bearer " + supToken))
                        .andExpect(role.equals("AGENT") ? status().isForbidden() : status().isOk());
            }

            // 将坐席置为 ONLINE
            mockMvc.perform(patch("/api/v1/agent/status")
                            .header("Authorization", "Bearer " + agentToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of("status", "ONLINE"))))
                    .andExpect(status().isOk());

            // D02: 创建 2 个技能组并将同一坐席加入两个组（验证容量按人合计=2，而非叠加成4）
            long billingGroupId = createSkillGroup(adminToken, "GRP_BILL", "账单组", 1);
            long techGroupId = createSkillGroup(adminToken, "GRP_TECH", "技术组", 1);
            addMember(adminToken, billingGroupId, agentId, 10);
            addMember(adminToken, techGroupId, agentId, 10);

            // R06a: exercise real pagination, then edit a member beyond the first 50 accounts.
            jdbcTemplate.update("""
                    INSERT INTO sys_user (tenant_id, username, email, display_name, password_hash, role,
                                          agent_status, max_concurrent_tickets, active, created_at, updated_at)
                    SELECT ?, 'staff_' || n, 'staff' || n || '@example.test', '员工' || n, 'fixture',
                           'AGENT', 'OFFLINE', 3, TRUE, NOW(), NOW()
                    FROM generate_series(1, 51) n
                    """, tenantId);
            MvcResult page = mockMvc.perform(get("/api/v1/admin/users")
                            .param("role", "AGENT").param("active", "true").param("keyword", "staff_")
                            .param("page", "2").param("size", "50")
                            .header("Authorization", "Bearer " + adminToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.total").value(51))
                    .andExpect(jsonPath("$.data.items.length()").value(1))
                    .andExpect(jsonPath("$.data.items[0].username").value("staff_51"))
                    .andReturn();
            long lastId = objectMapper.readTree(page.getResponse().getContentAsByteArray()).at("/data/items/0/id").asLong();
            mockMvc.perform(patch("/api/v1/admin/users/" + lastId)
                            .header("Authorization", "Bearer " + adminToken)
                            .contentType(MediaType.APPLICATION_JSON).content("{\"role\":\"SUPERVISOR\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.role").value("SUPERVISOR"))
                    .andExpect(jsonPath("$.data.maxConcurrentTickets").value(3));
            addMember(adminToken, techGroupId, lastId, 17);
            addMember(adminToken, techGroupId, lastId, 85);
            assertThat(jdbcTemplate.queryForObject("""
                    SELECT priority_weight FROM sys_group_member WHERE tenant_id=? AND skill_group_id=? AND user_id=?
                    """, Integer.class, tenantId, techGroupId, lastId)).isEqualTo(85);

            // D03: 零知识库下配置 2 个服务目录与 2 条路由规则（按 ruleOrder 生效）
            upsertCategory(adminToken, "BILL_CAT", "账单咨询", 10, true);
            upsertCategory(adminToken, "TECH_CAT", "技术排障", 20, true);
            createRoutingRule(adminToken, "账单路由", "BILL_CAT", List.of("发票", "退款"), billingGroupId, "P2", false, 10);
            createRoutingRule(adminToken, "技术路由", "TECH_CAT", List.of("报错", "超时"), techGroupId, "P1", false, 20);

            // 客户侧服务目录接口在 0 篇知识库下应返回这两个目录
            mockMvc.perform(get("/api/v1/portal/service-categories")
                            .header("Authorization", "Bearer " + customerToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.length()").value(2))
                    .andExpect(jsonPath("$.data[0].categoryCode").value("BILL_CAT"));

            // 路由试算结果应与实际提单路由一致
            mockMvc.perform(post("/api/v1/admin/routing-rules/dry-run")
                            .header("Authorization", "Bearer " + adminToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "category", "TECH_CAT", "title", "接口超时", "description", "调用报错 504"
                            ))))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.matched").value(true))
                    .andExpect(jsonPath("$.data.targetSkillGroupId").value(techGroupId))
                    .andExpect(jsonPath("$.data.defaultPriority").value("P1"));

            // 提第 1 单（账单组）-> 分配给 agent_1（负载 1/2）
            JsonNode t1 = createTicket(customerToken, "发票开具", "需要补开发票", "BILL_CAT");
            assertThat(t1.path("skillGroupId").asLong()).isEqualTo(billingGroupId);
            assertThat(t1.path("assigneeId").asLong()).isEqualTo(agentId);
            assertThat(t1.path("status").asText()).isEqualTo("IN_PROGRESS");

            // 提第 2 单（技术组）-> 分配给同一个 agent_1（跨组总负载 2/2）
            JsonNode t2 = createTicket(customerToken, "接口超时", "调用报错 504", "TECH_CAT");
            assertThat(t2.path("skillGroupId").asLong()).isEqualTo(techGroupId);
            assertThat(t2.path("assigneeId").asLong()).isEqualTo(agentId);

            // 提第 3 单（账单组）-> agent_1 跨组总容量已满（2/2），必须进入 QUEUED 排队不超配
            JsonNode t3 = createTicket(customerToken, "退款申请", "请帮忙退款", "BILL_CAT");
            assertThat(t3.path("status").asText()).isEqualTo("QUEUED");
            assertThat(t3.path("assigneeId").isNull()).isTrue();

            // D02: 降低坐席容量从 2 到 1，不挪动已在办单
            mockMvc.perform(patch("/api/v1/admin/users/" + agentId)
                            .header("Authorization", "Bearer " + adminToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of("maxConcurrentTickets", 1))))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.maxConcurrentTickets").value(1))
                    .andExpect(jsonPath("$.data.pendingHandoverTickets").value(2));

            assertThat(jdbcTemplate.queryForList("""
                    SELECT assignee_id FROM tkt_ticket WHERE tenant_id=? AND id IN (?, ?) AND status='IN_PROGRESS'
                    """, Long.class, tenantId, t1.path("id").asLong(), t2.path("id").asLong()))
                    .containsExactly(agentId, agentId);

            // D01: 停用坐席，展示待移交数量=2，停用后无法登录且不再接新单
            mockMvc.perform(patch("/api/v1/admin/users/" + agentId)
                            .header("Authorization", "Bearer " + adminToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of("active", false, "maxConcurrentTickets", 8))))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.active").value(false))
                    .andExpect(jsonPath("$.data.pendingHandoverTickets").value(2));

            mockMvc.perform(post("/api/v1/auth/login")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "tenantCode", tenantCode, "identifier", "agent_1", "password", "AgentPass123!"
                            ))))
                    .andExpect(status().isUnauthorized());

            mockMvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + agentToken))
                    .andExpect(status().isUnauthorized());
            mockMvc.perform(patch("/api/v1/agent/status").header("Authorization", "Bearer " + agentToken)
                            .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"ONLINE\"}"))
                    .andExpect(status().isUnauthorized());
            assertThat(jdbcTemplate.queryForList("""
                    SELECT assignee_id FROM tkt_ticket WHERE tenant_id=? AND id IN (?, ?)
                    """, Long.class, tenantId, t1.path("id").asLong(), t2.path("id").asLong()))
                    .containsExactly(agentId, agentId);
            JsonNode afterDisable = createTicket(customerToken, "停用后提单", "转人工咨询", "BILL_CAT");
            assertThat(afterDisable.path("status").asText()).isEqualTo("QUEUED");
            assertThat(afterDisable.path("assigneeId").isNull()).isTrue();
            mockMvc.perform(patch("/api/v1/admin/users/" + agentId)
                            .header("Authorization", "Bearer " + adminToken)
                            .contentType(MediaType.APPLICATION_JSON).content("{\"active\":true}"))
                    .andExpect(status().isOk());
            mockMvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + agentToken))
                    .andExpect(status().isUnauthorized());
            assertThat(login(tenantCode, "agent_1", "AgentPass123!")).isNotBlank();

            // D02: stale preview must not silently move newly changed tickets.
            String retirement = "/api/v1/admin/skill-groups/" + billingGroupId + "/retirement";
            mockMvc.perform(get(retirement).header("Authorization", "Bearer " + supToken))
                    .andExpect(status().isForbidden());
            var preview = mockMvc.perform(get(retirement).header("Authorization", "Bearer " + adminToken))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.rules.length()").value(1))
                    .andExpect(jsonPath("$.data.tickets.length()").value(3)).andReturn();
            String revision = objectMapper.readTree(preview.getResponse().getContentAsString()).at("/data/revision").asText();
            jdbcTemplate.update("UPDATE tkt_ticket SET status='RESOLVED' WHERE id=?", t3.path("id").asLong());
            mockMvc.perform(post(retirement).header("Authorization", "Bearer " + adminToken)
                            .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(
                                    Map.of("replacementGroupId", techGroupId, "revision", revision))))
                    .andExpect(status().isConflict());
            var fresh = mockMvc.perform(get(retirement).header("Authorization", "Bearer " + adminToken))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.tickets.length()").value(2)).andReturn();
            revision = objectMapper.readTree(fresh.getResponse().getContentAsString()).at("/data/revision").asText();
            mockMvc.perform(post(retirement).header("Authorization", "Bearer " + adminToken)
                            .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(
                                    Map.of("replacementGroupId", techGroupId, "revision", revision))))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.movedTickets").value(2))
                    .andExpect(jsonPath("$.data.updatedRules").value(1));
            assertThat(jdbcTemplate.queryForObject("SELECT skill_group_id FROM tkt_ticket WHERE id=? AND assignee_id=?",
                    Long.class, t1.path("id").asLong(), agentId)).isEqualTo(techGroupId);
            assertThat(jdbcTemplate.queryForObject("SELECT skill_group_id FROM tkt_ticket WHERE id=?",
                    Long.class, t3.path("id").asLong())).isEqualTo(billingGroupId);
            jdbcTemplate.update("UPDATE tkt_ticket SET status='QUEUED' WHERE id=?", t3.path("id").asLong());
            assertThat(jdbcTemplate.queryForObject("SELECT skill_group_id FROM tkt_ticket WHERE id=?",
                    Long.class, t3.path("id").asLong())).isEqualTo(techGroupId);
            assertThat(createTicket(customerToken, "退款申请", "请帮忙退款", "BILL_CAT").path("skillGroupId").asLong())
                    .isEqualTo(techGroupId);

            // D03: 禁用 BILL_CAT 分类后，客户端目录仅剩 1 个，但历史工单仍可正常查询
            upsertCategory(adminToken, "BILL_CAT", "账单咨询", 10, false);
            mockMvc.perform(get("/api/v1/portal/service-categories")
                            .header("Authorization", "Bearer " + customerToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.length()").value(1))
                    .andExpect(jsonPath("$.data[0].categoryCode").value("TECH_CAT"));

            mockMvc.perform(get("/api/v1/portal/tickets/" + t1.path("id").asLong())
                            .header("Authorization", "Bearer " + customerToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.category").value("BILL_CAT"));
        } finally {
            if (tenantId != null) {
                jdbcTemplate.update("DELETE FROM outbox_event WHERE tenant_id = ?", tenantId);
                jdbcTemplate.update("DELETE FROM tkt_message WHERE tenant_id = ?", tenantId);
                jdbcTemplate.update("DELETE FROM tkt_ticket WHERE tenant_id = ?", tenantId);
                jdbcTemplate.update("DELETE FROM tkt_service_category WHERE tenant_id = ?", tenantId);
                jdbcTemplate.update("DELETE FROM routing_rule WHERE tenant_id = ?", tenantId);
                jdbcTemplate.update("DELETE FROM sla_policy WHERE tenant_id = ?", tenantId);
                jdbcTemplate.update("DELETE FROM sys_group_member WHERE tenant_id = ?", tenantId);
                jdbcTemplate.update("DELETE FROM sys_skill_group WHERE tenant_id = ?", tenantId);
                jdbcTemplate.update("DELETE FROM sys_user WHERE tenant_id = ?", tenantId);
                jdbcTemplate.update("DELETE FROM sys_tenant WHERE id = ?", tenantId);
            }
        }
    }

    @Test
    void r01_rejectUnconfiguredOrDisabledCategoryAndFallbackToExplicitDefaultGroupRegardlessOfRuleOrder() throws Exception {
        String tenantCode = "r01_" + (System.currentTimeMillis() % 100000);
        Long tenantId = null;
        try {
            var boot = bootstrapService.bootstrapTenant(new TenantBootstrapService.BootstrapCommand(
                    tenantCode, "R01 新企业租户", "Manufacturing", "R01 分类与默认路由回归", "R01",
                    "admin_r01", "admin@" + tenantCode + ".com", "管理员", "AdminPass123!"
            ));
            tenantId = boot.tenantId();
            Long defaultGroupId = boot.defaultSkillGroupId();
            String adminToken = login(tenantCode, "admin_r01", "AdminPass123!");

            createUser(adminToken, "cust_r01", "cust@" + tenantCode + ".com", "客户", "CUSTOMER", "CustPass123!", 0);
            String customerToken = login(tenantCode, "cust_r01", "CustPass123!");

            // 空目录时不可提交演示分类
            mockMvc.perform(post("/api/v1/portal/tickets")
                            .header("Authorization", "Bearer " + customerToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "title", "空目录非法提交",
                                    "description", "尚未配置目录",
                                    "category", "ACCOUNT_AUTH",
                                    "requestHuman", true
                            ))))
                    .andExpect(status().isBadRequest());

            // 仅启用 REPAIR，新建维修组并将维修规则排到首位 (ruleOrder = 1)
            long repairGroupId = createSkillGroup(adminToken, "GRP_REPAIR", "设备维修组", 1);
            upsertCategory(adminToken, "REPAIR", "设备报修", 10, true);
            createRoutingRule(adminToken, "设备维修优先规则", "REPAIR", List.of("维修", "故障"), repairGroupId, "P1", false, 1);

            // 目录只有 REPAIR 时，后端必须拒绝 ACCOUNT_AUTH
            mockMvc.perform(post("/api/v1/portal/tickets")
                            .header("Authorization", "Bearer " + customerToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "title", "错误分类提单",
                                    "description", "提交未配置的演示分类",
                                    "category", "ACCOUNT_AUTH",
                                    "requestHuman", true
                            ))))
                    .andExpect(status().isBadRequest());

            // REPAIR 可正常提交并路由至维修组
            JsonNode repairTicket = createTicket(customerToken, "设备指示灯红灯", "现场设备需要维修", "REPAIR");
            assertThat(repairTicket.path("category").asText()).isEqualTo("REPAIR");
            assertThat(repairTicket.path("skillGroupId").asLong()).isEqualTo(repairGroupId);

            // 新增第二类服务 NEWREQUEST（零知识库文章、无匹配规则），无论维修规则如何排在首位，试算与真实建单都必须命中默认组
            upsertCategory(adminToken, "NEWREQUEST", "新业务需求", 20, true);
            mockMvc.perform(post("/api/v1/admin/routing-rules/dry-run")
                            .header("Authorization", "Bearer " + adminToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "category", "NEWREQUEST",
                                    "title", "新增审批流程诉求",
                                    "description", "希望增加季度对账导出功能"
                            ))))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.matched").value(true))
                    .andExpect(jsonPath("$.data.targetSkillGroupId").value(defaultGroupId));

            JsonNode newReqTicket = createTicket(customerToken, "新增审批流程诉求", "希望增加季度对账导出功能", "NEWREQUEST");
            assertThat(newReqTicket.path("category").asText()).isEqualTo("NEWREQUEST");
            assertThat(newReqTicket.path("skillGroupId").asLong()).isEqualTo(defaultGroupId);

            // 禁用 REPAIR 后不可再提交 REPAIR，但历史工单仍可正常查询
            upsertCategory(adminToken, "REPAIR", "设备报修", 10, false);
            mockMvc.perform(post("/api/v1/portal/tickets")
                            .header("Authorization", "Bearer " + customerToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "title", "禁用分类提单",
                                    "description", "应被拒绝",
                                    "category", "REPAIR",
                                    "requestHuman", true
                            ))))
                    .andExpect(status().isBadRequest());

            mockMvc.perform(get("/api/v1/portal/tickets/" + repairTicket.path("id").asLong())
                            .header("Authorization", "Bearer " + customerToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.category").value("REPAIR"));
        } finally {
            if (tenantId != null) {
                jdbcTemplate.update("DELETE FROM outbox_event WHERE tenant_id = ?", tenantId);
                jdbcTemplate.update("DELETE FROM tkt_message WHERE tenant_id = ?", tenantId);
                jdbcTemplate.update("DELETE FROM tkt_ticket WHERE tenant_id = ?", tenantId);
                jdbcTemplate.update("DELETE FROM tkt_service_category WHERE tenant_id = ?", tenantId);
                jdbcTemplate.update("DELETE FROM routing_rule WHERE tenant_id = ?", tenantId);
                jdbcTemplate.update("DELETE FROM sla_policy WHERE tenant_id = ?", tenantId);
                jdbcTemplate.update("DELETE FROM sys_group_member WHERE tenant_id = ?", tenantId);
                jdbcTemplate.update("DELETE FROM sys_skill_group WHERE tenant_id = ?", tenantId);
                jdbcTemplate.update("DELETE FROM sys_user WHERE tenant_id = ?", tenantId);
                jdbcTemplate.update("DELETE FROM sys_tenant WHERE id = ?", tenantId);
            }
        }
    }

    private String login(String tenantCode, String username, String password) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "tenantCode", tenantCode, "identifier", username, "password", password
                        ))))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).path("data").path("accessToken").asText();
    }

    private long createUser(String token, String username, String email, String displayName,
                            String role, String password, int cap) throws Exception {
        MvcResult r = mockMvc.perform(post("/api/v1/admin/users")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "username", username, "email", email, "displayName", displayName,
                                "role", role, "password", password, "maxConcurrentTickets", cap
                        ))))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(r.getResponse().getContentAsString()).path("data").path("id").asLong();
    }

    private long createSkillGroup(String token, String code, String name, int tier) throws Exception {
        MvcResult r = mockMvc.perform(post("/api/v1/admin/skill-groups")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "groupCode", code, "name", name, "tier", tier
                        ))))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(r.getResponse().getContentAsString()).path("data").path("id").asLong();
    }

    private void addMember(String token, long groupId, long userId, int weight) throws Exception {
        mockMvc.perform(put("/api/v1/admin/skill-groups/" + groupId + "/members/" + userId)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("priorityWeight", weight))))
                .andExpect(status().isOk());
    }

    private void upsertCategory(String token, String code, String name, int sortOrder, boolean active) throws Exception {
        mockMvc.perform(put("/api/v1/admin/service-categories")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "categoryCode", code, "name", name, "sortOrder", sortOrder, "active", active
                        ))))
                .andExpect(status().isOk());
    }

    private void createRoutingRule(String token, String name, String category, List<String> keywords,
                                   long targetGroupId, String priority, boolean autoAi, int ruleOrder) throws Exception {
        mockMvc.perform(post("/api/v1/admin/routing-rules")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", name, "category", category, "keywords", keywords,
                                "targetSkillGroupId", targetGroupId, "defaultPriority", priority,
                                "autoAiEnabled", autoAi, "ruleOrder", ruleOrder
                        ))))
                .andExpect(status().isOk());
    }

    private JsonNode createTicket(String customerToken, String title, String desc, String category) throws Exception {
        MvcResult r = mockMvc.perform(post("/api/v1/portal/tickets")
                        .header("Authorization", "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "title", title, "description", desc, "category", category, "requestHuman", true
                        ))))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(r.getResponse().getContentAsString()).path("data");
    }
}
