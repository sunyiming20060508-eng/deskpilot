package com.deskpilot.server.ticket;

import com.deskpilot.server.sla.SlaEngineService;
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

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
class TicketLifecycleAndVisibilityIntegrationTest {

    private static final String DEV_PASSWORD = "DeskPilot@2026";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private SlaEngineService slaEngineService;

    private final List<Long> createdTicketIds = new ArrayList<>();

    private java.sql.Timestamp originalPresence;
    private boolean originalPresenceCaptured;

    @AfterEach
    void cleanup() {
        for (Long ticketId : createdTicketIds) {
            slaEngineService.clearAll(1L, ticketId);
            jdbcTemplate.update("DELETE FROM outbox_event WHERE aggregate_type = 'TICKET' AND aggregate_id = ?", ticketId);
            jdbcTemplate.update("DELETE FROM tkt_ticket WHERE id = ?", ticketId);
        }
        createdTicketIds.clear();
        if (originalPresenceCaptured) {
            jdbcTemplate.update("UPDATE sys_user SET agent_seen_at=? WHERE tenant_id=1 AND id=104", originalPresence);
        }
    }

    @Test
    void fullLifecycleVisibilityAfterSeqAndCrossTenantIsolationShouldWork() throws Exception {
        String customerToken = login("yunfan", "customer_lin");
        String agentToken = login("yunfan", "agent_wu");
        String xingheAgentToken = login("xinghe", "agent_lu");

        originalPresence = jdbcTemplate.queryForObject(
                "SELECT agent_seen_at FROM sys_user WHERE tenant_id=1 AND id=104", java.sql.Timestamp.class);
        originalPresenceCaptured = true;
        // Bring the API group member online independently of other tests.
        mockMvc.perform(post("/api/v1/agent/heartbeat").header("Authorization", "Bearer " + agentToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.agentStatus").value("ONLINE"));

        // 1. Customer creates ticket (matches API_INTEGRATION + Webhook keyword -> YF_API_TECH / P1)
        MvcResult createRes = mockMvc.perform(post("/api/v1/portal/tickets")
                        .header("Authorization", "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "title", "Webhook 回调超时排查请求",
                                "description", "生产环境回调一直返回 502 超时，请帮忙查看",
                                "category", "API_INTEGRATION",
                                "requestHuman", true
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.priority").value("P1"))
                .andExpect(jsonPath("$.data.ownerMode").value("HUMAN"))
                .andExpect(jsonPath("$.data.firstResponseDueAt").isNotEmpty())
                .andExpect(jsonPath("$.data.resolveDueAt").isNotEmpty())
                .andReturn();

        JsonNode ticketNode = objectMapper.readTree(createRes.getResponse().getContentAsString()).path("data");
        long ticketId = ticketNode.path("id").asLong();
        createdTicketIds.add(ticketId);
        assertThat(ticketNode.path("ticketNo").asText()).startsWith("YF-TKT-");

        // 2. Customer sends follow-up PUBLIC message (seq=2)
        mockMvc.perform(post("/api/v1/portal/tickets/" + ticketId + "/messages")
                        .header("Authorization", "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("content", "补充 TraceId: trace-9981"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.msgSeq").value(2))
                .andExpect(jsonPath("$.data.visibility").value("PUBLIC"));

        // 3. Agent sends INTERNAL_NOTE (seq=3) and PUBLIC reply (seq=4)
        mockMvc.perform(post("/api/v1/agent/tickets/" + ticketId + "/messages")
                        .header("Authorization", "Bearer " + agentToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "visibility", "INTERNAL_NOTE",
                                "content", "内部排查备注：怀疑客户出口代理配置问题"
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.msgSeq").value(3))
                .andExpect(jsonPath("$.data.visibility").value("INTERNAL_NOTE"));

        mockMvc.perform(post("/api/v1/agent/tickets/" + ticketId + "/messages")
                        .header("Authorization", "Bearer " + agentToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "visibility", "PUBLIC",
                                "content", "您好，已定位到网关上游超时，请按 YF-API-005 调整连接池。",
                                "waitCustomer", true
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.msgSeq").value(4))
                .andExpect(jsonPath("$.data.visibility").value("PUBLIC"));

        // 4. Customer fetches messages -> MUST NOT contain INTERNAL_NOTE
        MvcResult custMsgsRes = mockMvc.perform(get("/api/v1/portal/tickets/" + ticketId + "/messages?afterSeq=0")
                        .header("Authorization", "Bearer " + customerToken))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode custMsgs = objectMapper.readTree(custMsgsRes.getResponse().getContentAsString()).path("data");
        assertThat(custMsgs).hasSize(3); // seq 1, 2, 4
        for (JsonNode m : custMsgs) {
            assertThat(m.path("visibility").asText()).isEqualTo("PUBLIC");
        }

        // 5. Agent reconnect incremental pull with afterSeq=2 -> gets seq 3 and 4
        MvcResult agentDeltaRes = mockMvc.perform(get("/api/v1/agent/tickets/" + ticketId + "/messages?afterSeq=2")
                        .header("Authorization", "Bearer " + agentToken))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode agentDelta = objectMapper.readTree(agentDeltaRes.getResponse().getContentAsString()).path("data");
        assertThat(agentDelta).hasSize(2);
        assertThat(agentDelta.get(0).path("msgSeq").asLong()).isEqualTo(3L);
        assertThat(agentDelta.get(1).path("msgSeq").asLong()).isEqualTo(4L);

        // 6. Cross-tenant access by Xinghe agent -> 404
        mockMvc.perform(get("/api/v1/agent/tickets/" + ticketId)
                        .header("Authorization", "Bearer " + xingheAgentToken))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/v1/agent/tickets/" + ticketId + "/claim")
                        .header("Authorization", "Bearer " + xingheAgentToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("version", 0))))
                .andExpect(status().isNotFound());

        // 7. Resolve -> Customer Reopen -> Agent Resolve -> Customer Close -> CSAT
        mockMvc.perform(post("/api/v1/agent/tickets/" + ticketId + "/resolve")
                        .header("Authorization", "Bearer " + agentToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("resolutionNote", "已给出修复指引"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("RESOLVED"));

        mockMvc.perform(post("/api/v1/portal/tickets/" + ticketId + "/reopen")
                        .header("Authorization", "Bearer " + customerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("IN_PROGRESS"));

        mockMvc.perform(post("/api/v1/agent/tickets/" + ticketId + "/resolve")
                        .header("Authorization", "Bearer " + agentToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("RESOLVED"));

        mockMvc.perform(post("/api/v1/portal/tickets/" + ticketId + "/close")
                        .header("Authorization", "Bearer " + customerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("CLOSED"));

        mockMvc.perform(post("/api/v1/portal/tickets/" + ticketId + "/csat")
                        .header("Authorization", "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("score", 5, "comment", "响应非常专业"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.csatScore").value(5));

        // 8. Closed ticket rejects any new messages with 409 CONFLICT
        mockMvc.perform(post("/api/v1/portal/tickets/" + ticketId + "/messages")
                        .header("Authorization", "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("content", "关单后尝试发消息"))))
                .andExpect(status().isConflict());
    }

    @Test
    void resolvedAiTicketShouldReopenCleanlyOnCustomerMessageWithoutOrphanInProgress() throws Exception {
        String customerToken = login("yunfan", "customer_lin");
        String agentToken = login("yunfan", "agent_chen");

        // 1. Create AI_AUTO ticket (assigneeId == null)
        MvcResult createRes = mockMvc.perform(post("/api/v1/portal/tickets")
                        .header("Authorization", "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "title", "AI 闭环后追问重开测试",
                                "description", "测试 RESOLVED 状态客户发消息自动唤醒",
                                "category", "API_INTEGRATION",
                                "priority", "P2",
                                "requestHuman", false
                        ))))
                .andExpect(status().isOk())
                .andReturn();
        long ticketId = objectMapper.readTree(createRes.getResponse().getContentAsString())
                .path("data").path("id").asLong();
        createdTicketIds.add(ticketId);

        // 2. Resolve without assigning human (simulating AI resolution)
        mockMvc.perform(post("/api/v1/agent/tickets/" + ticketId + "/resolve")
                        .header("Authorization", "Bearer " + agentToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("RESOLVED"));

        // 3. Customer sends a follow-up message on RESOLVED ticket -> auto reopens cleanly
        mockMvc.perform(post("/api/v1/portal/tickets/" + ticketId + "/messages")
                        .header("Authorization", "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("content", "补充一下，线上回调仍然报错"))))
                .andExpect(status().isOk());

        MvcResult detailRes = mockMvc.perform(get("/api/v1/agent/tickets/" + ticketId)
                        .header("Authorization", "Bearer " + agentToken))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode ticketNode = objectMapper.readTree(detailRes.getResponse().getContentAsString())
                .path("data").path("ticket");
        String status = ticketNode.path("status").asText();
        boolean hasAssignee = !ticketNode.path("assigneeId").isNull();
        assertThat(status).isIn("IN_PROGRESS", "QUEUED");
        if ("IN_PROGRESS".equals(status)) {
            assertThat(hasAssignee).isTrue();
        }
        assertThat(ticketNode.path("ownerMode").asText()).isEqualTo("HUMAN");
        assertThat(ticketNode.path("assignmentEpoch").asLong()).isGreaterThanOrEqualTo(2L);
        assertThat(ticketNode.path("resolvedAt").isNull()).isFalse();
    }

    @Test
    void agentDirectPublicReplyShouldTakeoverAiWhileInternalNoteDoesNotAndReopenOnlyAllowsResolved() throws Exception {
        String customerToken = login("yunfan", "customer_lin");
        String agentChenToken = login("yunfan", "agent_chen");
        String agentZhaoToken = login("yunfan", "supervisor_xu");

        // 1. Create AI_AUTO ticket
        MvcResult createRes = mockMvc.perform(post("/api/v1/portal/tickets")
                        .header("Authorization", "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "title", "A02 接管与重开边界测试",
                                "description", "验证内部备注不接管、公开回复自动接管、非法状态重开拒绝",
                                "category", "API_INTEGRATION",
                                "priority", "P2",
                                "requestHuman", false
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.ownerMode").value("AI_AUTO"))
                .andExpect(jsonPath("$.data.status").value("AI_HANDLING"))
                .andReturn();
        long ticketId = objectMapper.readTree(createRes.getResponse().getContentAsString())
                .path("data").path("id").asLong();
        createdTicketIds.add(ticketId);

        // 2. Customer tries to reopen while AI_HANDLING -> 409 CONFLICT
        mockMvc.perform(post("/api/v1/portal/tickets/" + ticketId + "/reopen")
                        .header("Authorization", "Bearer " + customerToken))
                .andExpect(status().isConflict());

        // 3. Agent sends INTERNAL_NOTE -> must NOT takeover
        mockMvc.perform(post("/api/v1/agent/tickets/" + ticketId + "/messages")
                        .header("Authorization", "Bearer " + agentChenToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "visibility", "INTERNAL_NOTE",
                                "content", "仅内部观察，不接管"
                        ))))
                .andExpect(status().isOk());

        MvcResult afterNote = mockMvc.perform(get("/api/v1/agent/tickets/" + ticketId)
                        .header("Authorization", "Bearer " + agentChenToken))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode afterNoteTicket = objectMapper.readTree(afterNote.getResponse().getContentAsString()).path("data").path("ticket");
        assertThat(afterNoteTicket.path("ownerMode").asText()).isEqualTo("AI_AUTO");
        assertThat(afterNoteTicket.path("assigneeId").isNull()).isTrue();
        assertThat(afterNoteTicket.path("assignmentEpoch").asLong()).isEqualTo(1L);

        // 4. Agent sends PUBLIC reply -> auto takeover in same transaction
        mockMvc.perform(post("/api/v1/agent/tickets/" + ticketId + "/messages")
                        .header("Authorization", "Bearer " + agentChenToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "visibility", "PUBLIC",
                                "content", "您好，我来为您人工跟进此问题",
                                "waitCustomer", false
                        ))))
                .andExpect(status().isOk());

        MvcResult afterPublic = mockMvc.perform(get("/api/v1/agent/tickets/" + ticketId)
                        .header("Authorization", "Bearer " + agentChenToken))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode afterPublicData = objectMapper.readTree(afterPublic.getResponse().getContentAsString()).path("data");
        JsonNode afterPublicTicket = afterPublicData.path("ticket");
        assertThat(afterPublicTicket.path("ownerMode").asText()).isEqualTo("HUMAN");
        assertThat(afterPublicTicket.path("status").asText()).isEqualTo("IN_PROGRESS");
        long originalAssigneeId = afterPublicTicket.path("assigneeId").asLong();
        assertThat(originalAssigneeId).isPositive();
        assertThat(afterPublicTicket.path("assignmentEpoch").asLong()).isEqualTo(2L);

        long takeoverEventCount = 0;
        for (JsonNode ev : afterPublicData.path("events")) {
            if ("HUMAN_TAKEOVER".equals(ev.path("eventType").asText())) {
                takeoverEventCount++;
            }
        }
        assertThat(takeoverEventCount).isEqualTo(1L);

        // 5. Duplicate explicit takeover -> 409 CONFLICT
        mockMvc.perform(post("/api/v1/agent/tickets/" + ticketId + "/takeover")
                        .header("Authorization", "Bearer " + agentZhaoToken))
                .andExpect(status().isConflict());

        // 6. Another staff sends PUBLIC reply -> keeps original assignee
        mockMvc.perform(post("/api/v1/agent/tickets/" + ticketId + "/messages")
                        .header("Authorization", "Bearer " + agentZhaoToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "visibility", "PUBLIC",
                                "content", "主管补充说明",
                                "waitCustomer", true
                        ))))
                .andExpect(status().isOk());
        MvcResult afterSecondStaff = mockMvc.perform(get("/api/v1/agent/tickets/" + ticketId)
                        .header("Authorization", "Bearer " + agentChenToken))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode secondStaffTicket = objectMapper.readTree(afterSecondStaff.getResponse().getContentAsString()).path("data").path("ticket");
        assertThat(secondStaffTicket.path("assigneeId").asLong()).isEqualTo(originalAssigneeId);
        assertThat(secondStaffTicket.path("status").asText()).isEqualTo("WAITING_CUSTOMER");

        // 7. Reopen while WAITING_CUSTOMER -> 409 CONFLICT; resolve -> close -> reopen -> 409 CONFLICT
        mockMvc.perform(post("/api/v1/portal/tickets/" + ticketId + "/reopen")
                        .header("Authorization", "Bearer " + customerToken))
                .andExpect(status().isConflict());

        mockMvc.perform(post("/api/v1/agent/tickets/" + ticketId + "/resolve")
                        .header("Authorization", "Bearer " + agentChenToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("RESOLVED"));

        mockMvc.perform(post("/api/v1/portal/tickets/" + ticketId + "/close")
                        .header("Authorization", "Bearer " + customerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("CLOSED"));

        mockMvc.perform(post("/api/v1/portal/tickets/" + ticketId + "/reopen")
                        .header("Authorization", "Bearer " + customerToken))
                .andExpect(status().isConflict());
    }

    private String login(String tenantCode, String identifier) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "tenantCode", tenantCode,
                                "identifier", identifier,
                                "password", DEV_PASSWORD
                        ))))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString())
                .path("data").path("accessToken").asText();
    }
}
