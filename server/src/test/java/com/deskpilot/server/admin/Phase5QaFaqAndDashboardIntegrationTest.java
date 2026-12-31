package com.deskpilot.server.admin;

import com.deskpilot.server.security.InternalHmacAuthFilter;
import com.deskpilot.server.security.InternalHmacSigner;
import com.deskpilot.server.security.JwtTokenProvider;
import com.deskpilot.server.security.Role;
import com.deskpilot.server.security.TenantContext;
import com.deskpilot.server.security.TenantPrincipal;
import com.deskpilot.server.sla.SlaEngineService;
import com.deskpilot.server.ticket.domain.Ticket;
import com.deskpilot.server.ticket.service.TicketService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
class Phase5QaFaqAndDashboardIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private InternalHmacSigner hmacSigner;

    @Autowired
    private JwtTokenProvider jwtTokenProvider;

    @Autowired
    private TicketService ticketService;

    @Autowired
    private SlaEngineService slaEngineService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private final List<Long> createdTicketIds = new ArrayList<>();
    private final List<Long> createdDraftIds = new ArrayList<>();
    private final List<Long> createdDocIds = new ArrayList<>();

    private Long modifiedSlaId;
    private Integer origFrt;
    private Integer origTtr;
    private BigDecimal origWarnRatio;
    private Boolean origSlaActive;

    private Long modifiedRuleId;
    private String origRulePriority;
    private Boolean origRuleAutoAi;
    private Boolean origRuleActive;

    @AfterEach
    void cleanup() {
        TenantContext.clear();
        if (modifiedSlaId != null) {
            jdbcTemplate.update(
                    "UPDATE sla_policy SET first_response_minutes = ?, resolve_minutes = ?, warn_ratio = ?, active = ? WHERE id = ?",
                    origFrt, origTtr, origWarnRatio, origSlaActive, modifiedSlaId
            );
            modifiedSlaId = null;
        }
        if (modifiedRuleId != null) {
            jdbcTemplate.update(
                    "UPDATE routing_rule SET default_priority = ?, auto_ai_enabled = ?, active = ? WHERE id = ?",
                    origRulePriority, origRuleAutoAi, origRuleActive, modifiedRuleId
            );
            modifiedRuleId = null;
        }
        for (Long draftId : createdDraftIds) {
            jdbcTemplate.update("DELETE FROM kb_faq_draft WHERE id = ?", draftId);
        }
        createdDraftIds.clear();
        for (Long docId : createdDocIds) {
            jdbcTemplate.update("DELETE FROM ai_kb_chunks WHERE doc_id = ?", docId);
            jdbcTemplate.update("DELETE FROM kb_document WHERE id = ?", docId);
        }
        createdDocIds.clear();
        for (Long ticketId : createdTicketIds) {
            slaEngineService.clearAll(1L, ticketId);
            jdbcTemplate.update("DELETE FROM ai_qa_audit WHERE ticket_id = ?", ticketId);
            jdbcTemplate.update("DELETE FROM outbox_event WHERE aggregate_type = 'TICKET' AND aggregate_id = ?", ticketId);
            jdbcTemplate.update("DELETE FROM tkt_ticket WHERE id = ?", ticketId);
        }
        createdTicketIds.clear();
    }

    private String tokenFor(Long tenantId, String tenantCode, Long userId, String username, Role role) {
        return jwtTokenProvider.createToken(new TenantPrincipal(userId, tenantId, tenantCode, username, username, role));
    }

    private Ticket createYunfanTicket(String title) {
        TenantContext.set(new TenantPrincipal(101L, 1L, "yunfan", "lin_zhiyuan", "林致远", Role.CUSTOMER));
        try {
            Ticket t = ticketService.createPortalTicket(title, "Phase 5 自动化测试工单", "API_INTEGRATION", "P2", false);
            createdTicketIds.add(t.getId());
            return t;
        } finally {
            TenantContext.clear();
        }
    }

    @Test
    void faqDraftHmacApproveRbacAndCrossTenantIsolationShouldHold() throws Exception {
        Ticket ticket = createYunfanTicket("Phase5 FAQ 审批测试工单");
        String yunfanAdmin = tokenFor(1L, "yunfan", 107L, "admin_yunfan", Role.ADMIN);
        String yunfanAgent = tokenFor(1L, "yunfan", 103L, "agent_chen", Role.AGENT);
        String yunfanCustomer = tokenFor(1L, "yunfan", 101L, "lin_zhiyuan", Role.CUSTOMER);
        String xingheAdmin = tokenFor(2L, "xinghe", 204L, "admin_xinghe", Role.ADMIN);

        String path = "/api/v1/internal/kb/faq-drafts";
        String body = objectMapper.writeValueAsString(Map.of(
                "sourceTicketId", ticket.getId(),
                "title", "ERR_YUNFAN_PHASE5_TEST 排查指南",
                "category", "API_INTEGRATION",
                "question", "出现 ERR_YUNFAN_PHASE5_TEST 报错如何处理？",
                "answer", "请检查网关证书有效期并在控制台重新同步路由配置。",
                "similarityScore", 0.3215,
                "status", "PENDING_REVIEW"
        ));

        // 1. Missing HMAC -> 401
        mockMvc.perform(post(path)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isUnauthorized());

        // 2. Valid HMAC -> creates PENDING_REVIEW draft
        long ts = Instant.now().getEpochSecond();
        String nonce = "p5-faq-" + System.nanoTime();
        String sig = hmacSigner.sign(ts, "POST", path, "1", nonce, body);
        MvcResult draftRes = mockMvc.perform(post(path)
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(InternalHmacAuthFilter.HEADER_TENANT_ID, "1")
                        .header(InternalHmacAuthFilter.HEADER_TIMESTAMP, String.valueOf(ts))
                        .header(InternalHmacAuthFilter.HEADER_NONCE, nonce)
                        .header(InternalHmacAuthFilter.HEADER_SIGNATURE, sig)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PENDING_REVIEW"))
                .andExpect(jsonPath("$.data.sourceTicketId").value(ticket.getId()))
                .andReturn();

        JsonNode draftJson = objectMapper.readTree(draftRes.getResponse().getContentAsString()).path("data");
        Long draftId = draftJson.path("id").asLong();
        createdDraftIds.add(draftId);

        // Insert a QA audit row for Yunfan ticket to verify cross-tenant isolation on /admin/qa/audits
        jdbcTemplate.update(
                """
                INSERT INTO ai_qa_audit (
                    tenant_id, ticket_id, accuracy_score, politeness_score, compliance_score,
                    resolution_score, overall_score, red_flag, summary, suggestions_json
                ) VALUES (1, ?, 90, 92, 95, 88, 91.40, FALSE, '质检通过', '["保持"]')
                """,
                ticket.getId()
        );

        // 3. AGENT / CUSTOMER blocked with 403 across all /api/v1/admin/** endpoints
        for (String forbiddenToken : List.of(yunfanAgent, yunfanCustomer)) {
            mockMvc.perform(get("/api/v1/admin/kb/faq-drafts").header("Authorization", "Bearer " + forbiddenToken))
                    .andExpect(status().isForbidden());
            mockMvc.perform(post("/api/v1/admin/kb/faq-drafts/" + draftId + "/approve")
                            .header("Authorization", "Bearer " + forbiddenToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{}"))
                    .andExpect(status().isForbidden());
            mockMvc.perform(get("/api/v1/admin/qa/audits").header("Authorization", "Bearer " + forbiddenToken))
                    .andExpect(status().isForbidden());
            mockMvc.perform(get("/api/v1/admin/analytics/dashboard").header("Authorization", "Bearer " + forbiddenToken))
                    .andExpect(status().isForbidden());
        }

        // 4. Cross-tenant isolation: Xinghe ADMIN cannot see or approve Yunfan draft or QA audit
        mockMvc.perform(get("/api/v1/admin/kb/faq-drafts").header("Authorization", "Bearer " + xingheAdmin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.id == " + draftId + ")]").isEmpty());

        mockMvc.perform(post("/api/v1/admin/kb/faq-drafts/" + draftId + "/approve")
                        .header("Authorization", "Bearer " + xingheAdmin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isNotFound());

        mockMvc.perform(get("/api/v1/admin/qa/audits").header("Authorization", "Bearer " + xingheAdmin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[?(@.ticketId == " + ticket.getId() + ")]").isEmpty());

        // 5. Yunfan ADMIN approves draft -> kb_document(FAQ_MINED, PUBLISHED) created & draft APPROVED
        MvcResult approveRes = mockMvc.perform(post("/api/v1/admin/kb/faq-drafts/" + draftId + "/approve")
                        .header("Authorization", "Bearer " + yunfanAdmin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "title", "ERR_YUNFAN_PHASE5_TEST 官方排查指南"
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.draft.status").value("APPROVED"))
                .andExpect(jsonPath("$.data.publishedDoc.sourceType").value("FAQ_MINED"))
                .andExpect(jsonPath("$.data.publishedDoc.status").value("PUBLISHED"))
                .andReturn();

        JsonNode approveData = objectMapper.readTree(approveRes.getResponse().getContentAsString()).path("data");
        Long publishedDocId = approveData.path("publishedDoc").path("id").asLong();
        createdDocIds.add(publishedDocId);

        assertThat(approveData.path("draft").path("publishedDocId").asLong()).isEqualTo(publishedDocId);
        assertThat(approveData.path("publishedDoc").path("docCode").asText()).startsWith("YF-FAQ-");
    }

    @Test
    void dashboardAnalyticsAndSlaRoutingEditingShouldPersist() throws Exception {
        String yunfanAdmin = tokenFor(1L, "yunfan", 107L, "admin_yunfan", Role.ADMIN);

        // 1. Real SQL aggregated dashboard
        mockMvc.perform(get("/api/v1/admin/analytics/dashboard")
                        .header("Authorization", "Bearer " + yunfanAdmin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.kpis.totalTickets").isNumber())
                .andExpect(jsonPath("$.data.kpis.slaComplianceRate").isNumber())
                .andExpect(jsonPath("$.data.ticketsByCategory").isArray())
                .andExpect(jsonPath("$.data.ticketsByStatus").isArray())
                .andExpect(jsonPath("$.data.ticketsByPriority").isArray())
                .andExpect(jsonPath("$.data.qaDimensionAverages.overall").isNumber())
                .andExpect(jsonPath("$.data.agentLeaderboard").isArray())
                .andExpect(jsonPath("$.data.kbSourceStats").isArray());

        // 2. Edit SLA policy & verify persisted
        Map<String, Object> slaRow = jdbcTemplate.queryForMap(
                "SELECT id, first_response_minutes, resolve_minutes, warn_ratio, active FROM sla_policy WHERE tenant_id = 1 ORDER BY id ASC LIMIT 1"
        );
        modifiedSlaId = ((Number) slaRow.get("id")).longValue();
        origFrt = ((Number) slaRow.get("first_response_minutes")).intValue();
        origTtr = ((Number) slaRow.get("resolve_minutes")).intValue();
        origWarnRatio = (BigDecimal) slaRow.get("warn_ratio");
        origSlaActive = (Boolean) slaRow.get("active");

        mockMvc.perform(put("/api/v1/admin/sla-policies/" + modifiedSlaId)
                        .header("Authorization", "Bearer " + yunfanAdmin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "firstResponseMinutes", origFrt + 5,
                                "resolveMinutes", origTtr + 30,
                                "warnRatio", 0.75,
                                "active", true
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.firstResponseMinutes").value(origFrt + 5))
                .andExpect(jsonPath("$.data.resolveMinutes").value(origTtr + 30));

        // 3. Edit Routing rule & verify persisted
        Map<String, Object> ruleRow = jdbcTemplate.queryForMap(
                "SELECT id, default_priority, auto_ai_enabled, active FROM routing_rule WHERE tenant_id = 1 ORDER BY id ASC LIMIT 1"
        );
        modifiedRuleId = ((Number) ruleRow.get("id")).longValue();
        origRulePriority = String.valueOf(ruleRow.get("default_priority"));
        origRuleAutoAi = (Boolean) ruleRow.get("auto_ai_enabled");
        origRuleActive = (Boolean) ruleRow.get("active");

        mockMvc.perform(patch("/api/v1/admin/routing-rules/" + modifiedRuleId)
                        .header("Authorization", "Bearer " + yunfanAdmin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "defaultPriority", "P1",
                                "autoAiEnabled", !origRuleAutoAi,
                                "active", origRuleActive
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.defaultPriority").value("P1"))
                .andExpect(jsonPath("$.data.autoAiEnabled").value(!origRuleAutoAi));
    }

    @Test
    void evalRunsEndpointShouldEnforceAdminRbacAndReturnList() throws Exception {
        String yunfanAdmin = tokenFor(1L, "yunfan", 107L, "admin_yunfan", Role.ADMIN);
        String yunfanAgent = tokenFor(1L, "yunfan", 103L, "agent_chen", Role.AGENT);
        String yunfanCustomer = tokenFor(1L, "yunfan", 101L, "customer_lin", Role.CUSTOMER);

        mockMvc.perform(get("/api/v1/admin/eval/runs?limit=5")
                        .header("Authorization", "Bearer " + yunfanAgent))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/v1/admin/eval/runs?limit=5")
                        .header("Authorization", "Bearer " + yunfanCustomer))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/v1/admin/eval/runs?limit=5")
                        .header("Authorization", "Bearer " + yunfanAdmin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isArray());
    }
}
