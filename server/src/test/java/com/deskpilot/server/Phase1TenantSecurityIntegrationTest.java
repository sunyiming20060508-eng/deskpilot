package com.deskpilot.server;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
class Phase1TenantSecurityIntegrationTest {

    private static final String DEV_PASSWORD = "DeskPilot@2026";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void healthEndpointShouldReportPostgresPgvectorAndRedisUp() throws Exception {
        MvcResult result = mockMvc.perform(get("/api/v1/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("OK"))
                .andExpect(jsonPath("$.data.status").value("UP"))
                .andExpect(jsonPath("$.data.postgres").value("UP"))
                .andExpect(jsonPath("$.data.redis").value("UP"))
                .andReturn();

        JsonNode root = objectMapper.readTree(result.getResponse().getContentAsString());
        assertThat(root.path("data").path("pgvector").asText()).isNotBlank();
    }

    @Test
    void authenticationShouldEnforcePasswordAndTenantBinding() throws Exception {
        // Valid Yunfan & Xinghe logins
        String yunfanToken = loginAndGetToken("yunfan", "customer_lin", DEV_PASSWORD);
        String xingheToken = loginAndGetToken("xinghe", "customer_song", DEV_PASSWORD);
        assertThat(yunfanToken).isNotBlank();
        assertThat(xingheToken).isNotBlank();

        // Wrong password -> 401
        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "tenantCode", "yunfan",
                                "identifier", "customer_lin",
                                "password", "WrongPassword@123"
                        ))))
                .andExpect(status().isUnauthorized());

        // Cross-tenant login (Xinghe tenantCode + Yunfan username) -> 401
        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "tenantCode", "xinghe",
                                "identifier", "customer_lin",
                                "password", DEV_PASSWORD
                        ))))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void rbacMatrixShouldRestrictAgentAndAdminEndpoints() throws Exception {
        String customerToken = loginAndGetToken("yunfan", "customer_lin", DEV_PASSWORD);
        String agentToken = loginAndGetToken("yunfan", "agent_chen", DEV_PASSWORD);
        String adminToken = loginAndGetToken("yunfan", "admin_yunfan", DEV_PASSWORD);

        // CUSTOMER -> /agent/workspace/bootstrap (403) & /admin/bootstrap (403)
        mockMvc.perform(get("/api/v1/agent/workspace/bootstrap")
                        .header("Authorization", "Bearer " + customerToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/admin/bootstrap")
                        .header("Authorization", "Bearer " + customerToken))
                .andExpect(status().isForbidden());

        // AGENT -> /agent/workspace/bootstrap (200) & /admin/bootstrap (403)
        mockMvc.perform(get("/api/v1/agent/workspace/bootstrap")
                        .header("Authorization", "Bearer " + agentToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.tenantCode").value("yunfan"));
        mockMvc.perform(get("/api/v1/admin/bootstrap")
                        .header("Authorization", "Bearer " + agentToken))
                .andExpect(status().isForbidden());

        // ADMIN -> both 200
        mockMvc.perform(get("/api/v1/agent/workspace/bootstrap")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/admin/bootstrap")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.overview.publishedKbCount").value(60));
    }

    @Test
    void multiTenantIsolationShouldPreventCrossTenantLeakage() throws Exception {
        String yunfanCustomerToken = loginAndGetToken("yunfan", "customer_lin", DEV_PASSWORD);
        String yunfanAgentToken = loginAndGetToken("yunfan", "agent_chen", DEV_PASSWORD);
        String yunfanAdminToken = loginAndGetToken("yunfan", "admin_yunfan", DEV_PASSWORD);
        String xingheCustomerToken = loginAndGetToken("xinghe", "customer_song", DEV_PASSWORD);
        String xingheAgentToken = loginAndGetToken("xinghe", "agent_lu", DEV_PASSWORD);

        // 0. CUSTOMER MUST NOT access /tenants/current/overview (P0-3)
        mockMvc.perform(get("/api/v1/tenants/current/overview")
                        .header("Authorization", "Bearer " + yunfanCustomerToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/tenants/current/overview")
                        .header("Authorization", "Bearer " + xingheCustomerToken))
                .andExpect(status().isForbidden());

        // 0b. /actuator/prometheus & /actuator/metrics require ADMIN role (P0-4)
        mockMvc.perform(get("/actuator/prometheus"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/actuator/prometheus")
                        .header("Authorization", "Bearer " + yunfanCustomerToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/actuator/metrics")
                        .header("Authorization", "Bearer " + yunfanAdminToken))
                .andExpect(status().isOk());

        // 1. Yunfan overview (as AGENT): 60 published KB docs, 6 tickets
        mockMvc.perform(get("/api/v1/tenants/current/overview")
                        .header("Authorization", "Bearer " + yunfanAgentToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.tenantCode").value("yunfan"))
                .andExpect(jsonPath("$.data.publishedKbCount").value(60))
                .andExpect(jsonPath("$.data.ticketCount").value(6));

        // 2. Yunfan portal KB articles: 60 items, zero XH- docs
        MvcResult yfKbRes = mockMvc.perform(get("/api/v1/portal/kb/articles?page=1&size=100")
                        .header("Authorization", "Bearer " + yunfanCustomerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(60))
                .andReturn();
        JsonNode yfItems = objectMapper.readTree(yfKbRes.getResponse().getContentAsString())
                .path("data").path("items");
        assertThat(yfItems).hasSize(60);
        for (JsonNode item : yfItems) {
            assertThat(item.path("docCode").asText()).startsWith("YF-").doesNotStartWith("XH-");
        }
        long yunfanDocId = yfItems.get(0).path("id").asLong();

        // 3. Xinghe overview (as AGENT): 10 published KB docs, 2 tickets
        mockMvc.perform(get("/api/v1/tenants/current/overview")
                        .header("Authorization", "Bearer " + xingheAgentToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.tenantCode").value("xinghe"))
                .andExpect(jsonPath("$.data.publishedKbCount").value(10))
                .andExpect(jsonPath("$.data.ticketCount").value(2));

        // 4. Xinghe portal KB articles: 10 items, zero YF- docs
        MvcResult xhKbRes = mockMvc.perform(get("/api/v1/portal/kb/articles?page=1&size=100")
                        .header("Authorization", "Bearer " + xingheCustomerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(10))
                .andReturn();
        JsonNode xhItems = objectMapper.readTree(xhKbRes.getResponse().getContentAsString())
                .path("data").path("items");
        assertThat(xhItems).hasSize(10);
        for (JsonNode item : xhItems) {
            assertThat(item.path("docCode").asText()).startsWith("XH-").doesNotStartWith("YF-");
        }
        long xingheDocId = xhItems.get(0).path("id").asLong();

        // 5. Cross-tenant KB detail access MUST return 404
        mockMvc.perform(get("/api/v1/portal/kb/articles/" + xingheDocId)
                        .header("Authorization", "Bearer " + yunfanCustomerToken))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/portal/kb/articles/" + yunfanDocId)
                        .header("Authorization", "Bearer " + xingheCustomerToken))
                .andExpect(status().isNotFound());

        // 6. Xinghe agent ticket queue MUST contain only XH- tickets
        MvcResult xhAgentRes = mockMvc.perform(get("/api/v1/agent/workspace/bootstrap")
                        .header("Authorization", "Bearer " + xingheAgentToken))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode xhTickets = objectMapper.readTree(xhAgentRes.getResponse().getContentAsString())
                .path("data").path("ticketQueuePreview");
        assertThat(xhTickets).hasSize(2);
        for (JsonNode ticket : xhTickets) {
            assertThat(ticket.path("ticketNo").asText()).startsWith("XH-");
        }
    }

    private String loginAndGetToken(String tenantCode, String identifier, String password) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "tenantCode", tenantCode,
                                "identifier", identifier,
                                "password", password
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("OK"))
                .andReturn();

        JsonNode root = objectMapper.readTree(result.getResponse().getContentAsString());
        return root.path("data").path("accessToken").asText();
    }
}
