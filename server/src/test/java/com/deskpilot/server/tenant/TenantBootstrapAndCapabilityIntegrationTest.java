package com.deskpilot.server.tenant;

import com.deskpilot.server.common.exception.BusinessException;
import com.deskpilot.server.common.exception.ErrorCode;
import com.deskpilot.server.config.DeskPilotProperties;
import com.deskpilot.server.security.Role;
import com.deskpilot.server.security.TenantContext;
import com.deskpilot.server.security.TenantPrincipal;
import com.deskpilot.server.sla.SlaEngineService;
import com.deskpilot.server.tenant.service.TenantBootstrapService;
import com.deskpilot.server.ticket.domain.Ticket;
import com.deskpilot.server.ticket.service.TicketService;
import com.deskpilot.server.tool.service.ToolGatewayService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
class TenantBootstrapAndCapabilityIntegrationTest {

    @Autowired
    private TenantBootstrapService bootstrapService;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private DeskPilotProperties properties;

    @Autowired
    private TicketService ticketService;

    @Autowired
    private ToolGatewayService toolGatewayService;

    @Autowired
    private SlaEngineService slaEngineService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private final List<Long> createdTenantIds = new ArrayList<>();
    private final List<Long> createdTicketIds = new ArrayList<>();

    @AfterEach
    void cleanup() {
        TenantContext.clear();
        properties.getDeployment().setMode("FULL_AI");
        properties.getDeployment().setAllowMockTools(true);
        for (Long tid : createdTicketIds) {
            slaEngineService.clearAll(1L, tid);
            jdbcTemplate.update("DELETE FROM outbox_event WHERE aggregate_type = 'TICKET' AND aggregate_id = ?", tid);
            jdbcTemplate.update("DELETE FROM tkt_ticket WHERE id = ?", tid);
        }
        createdTicketIds.clear();
        for (Long tenantId : createdTenantIds) {
            jdbcTemplate.update("DELETE FROM routing_rule WHERE tenant_id = ?", tenantId);
            jdbcTemplate.update("DELETE FROM sla_policy WHERE tenant_id = ?", tenantId);
            jdbcTemplate.update("DELETE FROM sys_group_member WHERE tenant_id = ?", tenantId);
            jdbcTemplate.update("DELETE FROM sys_skill_group WHERE tenant_id = ?", tenantId);
            jdbcTemplate.update("DELETE FROM sys_user WHERE tenant_id = ?", tenantId);
            jdbcTemplate.update("DELETE FROM sys_tenant WHERE id = ?", tenantId);
        }
        createdTenantIds.clear();
    }

    @Test
    void bootstrapShouldCreateTwoIndependentIndustryTenantsIdempotentlyAndAllowAdminLogin() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 6).toLowerCase();
        String medCode = "med_" + suffix;
        String eduCode = "edu_" + suffix;

        // 1. Create two tenants of different industries
        var medRes = bootstrapService.bootstrapTenant(new TenantBootstrapService.BootstrapCommand(
                medCode, "安康医疗设备", "Healthcare", "医疗设备售后中心", "MED",
                "med_admin", "admin@" + medCode + ".io", "安康管理员", "MedAdmin@2026!"
        ));
        createdTenantIds.add(medRes.tenantId());
        assertThat(medRes.alreadyExists()).isFalse();
        assertThat(medRes.adminUserId()).isNotNull();
        assertThat(medRes.defaultSkillGroupId()).isNotNull();

        var eduRes = bootstrapService.bootstrapTenant(new TenantBootstrapService.BootstrapCommand(
                eduCode, "启航在线教育", "Education", "教育平台客服中心", "EDU",
                "edu_admin", "admin@" + eduCode + ".io", "启航管理员", "EduAdmin@2026!"
        ));
        createdTenantIds.add(eduRes.tenantId());
        assertThat(eduRes.alreadyExists()).isFalse();

        // 2. Re-running bootstrap with different name must NOT overwrite and MUST report differences
        var repeatRes = bootstrapService.bootstrapTenant(new TenantBootstrapService.BootstrapCommand(
                medCode, "改名后的医疗设备", "Healthcare", null, "MED",
                "med_admin", "admin@" + medCode + ".io", "安康管理员", "MedAdmin@2026!"
        ));
        assertThat(repeatRes.alreadyExists()).isTrue();
        assertThat(repeatRes.tenantId()).isEqualTo(medRes.tenantId());
        assertThat(repeatRes.differences()).anyMatch(d -> d.contains("name:"));

        // 3. Both admins can log in via /api/v1/auth/login without manual SQL
        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "tenantCode", medCode,
                                "identifier", "med_admin",
                                "password", "MedAdmin@2026!"
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.user.tenantCode").value(medCode))
                .andExpect(jsonPath("$.data.user.role").value("ADMIN"));

        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "tenantCode", eduCode,
                                "identifier", "edu_admin",
                                "password", "EduAdmin@2026!"
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.user.tenantCode").value(eduCode))
                .andExpect(jsonPath("$.data.user.role").value("ADMIN"));
    }

    @Test
    void deploymentModeHumanOnlyShouldRouteTicketsToHumanAndBlockMockTools() throws Exception {
        properties.getDeployment().setMode("HUMAN_ONLY");
        properties.getDeployment().setAllowMockTools(false);

        TenantContext.set(new TenantPrincipal(101L, 1L, "yunfan", "customer_lin", "林致远", Role.CUSTOMER));
        Ticket ticket = ticketService.createPortalTicket(
                "C04 纯人工模式建单测试",
                "验证 HUMAN_ONLY 下强制人工流程",
                "API_INTEGRATION",
                "P2",
                false
        );
        createdTicketIds.add(ticket.getId());
        assertThat(ticket.getOwnerMode()).isEqualTo("HUMAN");
        assertThat(ticket.getStatus()).isIn("IN_PROGRESS", "QUEUED");

        assertThatThrownBy(() -> toolGatewayService.executeTool(
                1L,
                new ToolGatewayService.ExecuteToolCommand(
                        ticket.getId(), "query_order", Map.of("orderNo", "YF-ORD-20260401-001"), null, null, null
                )
        )).isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.CONFLICT);

        // R05: HUMAN_ONLY 关闭草稿能力时，调用 Copilot 草稿流必须直接拒绝（409），不得调用外部 AI 引擎
        TenantContext.clear();
        String agentToken = objectMapper.readTree(
                mockMvc.perform(post("/api/v1/auth/login")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(Map.of(
                                        "tenantCode", "yunfan",
                                        "identifier", "agent_chen",
                                        "password", "DeskPilot@2026"
                                ))))
                        .andExpect(status().isOk())
                        .andReturn().getResponse().getContentAsString()
        ).path("data").path("accessToken").asText();

        mockMvc.perform(post("/api/v1/agent/tickets/" + ticket.getId() + "/copilot/draft/stream")
                        .header("Authorization", "Bearer " + agentToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"agentHint\":\"测试\"}"))
                .andExpect(status().isConflict());
    }
}
