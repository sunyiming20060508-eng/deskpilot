package com.deskpilot.server.ai;

import com.deskpilot.server.ai.service.AiDegradeWatchdogService;
import com.deskpilot.server.security.InternalHmacAuthFilter;
import com.deskpilot.server.security.InternalHmacSigner;
import com.deskpilot.server.security.Role;
import com.deskpilot.server.security.TenantContext;
import com.deskpilot.server.security.TenantPrincipal;
import com.deskpilot.server.sla.SlaEngineService;
import com.deskpilot.server.ticket.domain.Ticket;
import com.deskpilot.server.ticket.mapper.TicketMapper;
import com.deskpilot.server.ticket.service.TicketService;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Duration;
import java.time.Instant;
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
class Phase3InternalHmacAndDegradeIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private InternalHmacSigner hmacSigner;

    @Autowired
    private TicketService ticketService;

    @Autowired
    private TicketMapper ticketMapper;

    @Autowired
    private SlaEngineService slaEngineService;

    @Autowired
    private AiDegradeWatchdogService degradeWatchdogService;

    @Autowired
    private MeterRegistry meterRegistry;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private final List<Long> createdTicketIds = new ArrayList<>();

    @AfterEach
    void cleanup() {
        TenantContext.clear();
        for (Long ticketId : createdTicketIds) {
            slaEngineService.clearAll(1L, ticketId);
            jdbcTemplate.update("DELETE FROM outbox_event WHERE aggregate_type = 'TICKET' AND aggregate_id = ?", ticketId);
            jdbcTemplate.update("DELETE FROM tkt_ticket WHERE id = ?", ticketId);
        }
        createdTicketIds.clear();
    }

    @Test
    void internalEndpointsShouldEnforceHmacAndSupportAiReplyEpochGuardAndHandoff() throws Exception {
        TenantContext.set(new TenantPrincipal(101L, 1L, "yunfan", "customer_lin", "林致远", Role.CUSTOMER));
        Ticket ticket = ticketService.createPortalTicket(
                "OpenAPI 签名 401 排查测试",
                "接口调用返回 ERR_SIG_INVALID 怎么排查",
                "API_INTEGRATION",
                "P1",
                false
        );
        createdTicketIds.add(ticket.getId());
        TenantContext.clear();

        String getPath = "/api/v1/internal/tickets/" + ticket.getId();
        String replyPath = "/api/v1/internal/tickets/" + ticket.getId() + "/ai-reply";

        // 1. Missing or invalid HMAC / missing Nonce -> 401
        mockMvc.perform(get(getPath)).andExpect(status().isUnauthorized());

        long ts = Instant.now().getEpochSecond();
        String basePrefix = "p3-" + System.nanoTime() + "-";
        mockMvc.perform(get(getPath)
                        .header(InternalHmacAuthFilter.HEADER_TENANT_ID, "1")
                        .header(InternalHmacAuthFilter.HEADER_TIMESTAMP, String.valueOf(ts))
                        .header(InternalHmacAuthFilter.HEADER_NONCE, basePrefix + "bad")
                        .header(InternalHmacAuthFilter.HEADER_SIGNATURE, "deadbeef"))
                .andExpect(status().isUnauthorized());

        // Missing X-Internal-Nonce header even with legacy blank-nonce signature -> 401
        mockMvc.perform(get(getPath)
                        .header(InternalHmacAuthFilter.HEADER_TENANT_ID, "1")
                        .header(InternalHmacAuthFilter.HEADER_TIMESTAMP, String.valueOf(ts))
                        .header(InternalHmacAuthFilter.HEADER_SIGNATURE, hmacSigner.sign(ts, "GET", getPath, "1", "")))
                .andExpect(status().isUnauthorized());

        // 2. Valid HMAC GET ticket context -> 200; exact replay -> 401; cross-tenant GET -> 404
        String getNonce = basePrefix + "get1";
        String validGetSig = hmacSigner.sign(ts, "GET", getPath, "1", getNonce, "");
        mockMvc.perform(get(getPath)
                        .header(InternalHmacAuthFilter.HEADER_TENANT_ID, "1")
                        .header(InternalHmacAuthFilter.HEADER_TIMESTAMP, String.valueOf(ts))
                        .header(InternalHmacAuthFilter.HEADER_NONCE, getNonce)
                        .header(InternalHmacAuthFilter.HEADER_SIGNATURE, validGetSig))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.ownerMode").value("AI_AUTO"))
                .andExpect(jsonPath("$.data.assignmentEpoch").value(1));

        // Replaying the SAME nonce + signature MUST be rejected with 401
        mockMvc.perform(get(getPath)
                        .header(InternalHmacAuthFilter.HEADER_TENANT_ID, "1")
                        .header(InternalHmacAuthFilter.HEADER_TIMESTAMP, String.valueOf(ts))
                        .header(InternalHmacAuthFilter.HEADER_NONCE, getNonce)
                        .header(InternalHmacAuthFilter.HEADER_SIGNATURE, validGetSig))
                .andExpect(status().isUnauthorized());

        // Swapping nonce header without re-signing MUST fail HMAC check with 401
        mockMvc.perform(get(getPath)
                        .header(InternalHmacAuthFilter.HEADER_TENANT_ID, "1")
                        .header(InternalHmacAuthFilter.HEADER_TIMESTAMP, String.valueOf(ts))
                        .header(InternalHmacAuthFilter.HEADER_NONCE, basePrefix + "tampered-nonce")
                        .header(InternalHmacAuthFilter.HEADER_SIGNATURE, validGetSig))
                .andExpect(status().isUnauthorized());

        String crossNonce = basePrefix + "cross";
        String crossTenantSig = hmacSigner.sign(ts, "GET", getPath, "2", crossNonce, "");
        mockMvc.perform(get(getPath)
                        .header(InternalHmacAuthFilter.HEADER_TENANT_ID, "2")
                        .header(InternalHmacAuthFilter.HEADER_TIMESTAMP, String.valueOf(ts))
                        .header(InternalHmacAuthFilter.HEADER_NONCE, crossNonce)
                        .header(InternalHmacAuthFilter.HEADER_SIGNATURE, crossTenantSig))
                .andExpect(status().isNotFound());

        String missingSeqBody = objectMapper.writeValueAsString(Map.of("expectedEpoch", 1, "content", "test"));
        String missingSeqNonce = basePrefix + "missing-seq";
        Long before = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM tkt_message WHERE ticket_id = ?", Long.class, ticket.getId());
        mockMvc.perform(post(replyPath).contentType(MediaType.APPLICATION_JSON).content(missingSeqBody)
                        .header(InternalHmacAuthFilter.HEADER_TENANT_ID, "1")
                        .header(InternalHmacAuthFilter.HEADER_TIMESTAMP, String.valueOf(ts))
                        .header(InternalHmacAuthFilter.HEADER_NONCE, missingSeqNonce)
                        .header(InternalHmacAuthFilter.HEADER_SIGNATURE, hmacSigner.sign(ts, "POST", replyPath, "1", missingSeqNonce, missingSeqBody)))
                .andExpect(status().isBadRequest());
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM tkt_message WHERE ticket_id = ?", Long.class, ticket.getId())).isEqualTo(before);

        // 3. Valid HMAC POST /ai-reply with matching epoch=1 -> PUBLIC deliveredToCustomer=true
        String replyBody = objectMapper.writeValueAsString(Map.of(
                "expectedEpoch", 1,
                "expectedMsgSeq", 1,
                "content", "请核对原始请求字节流 SHA-256 哈希 [C1]。",
                "citations", List.of(Map.of("label", "C1", "docCode", "YF-API-001", "docTitle", "OpenAPI 签名算法", "snippet", "原始字节流", "score", 0.92)),
                "traceId", "trace-p3-001"
        ));
        String replyNonce1 = basePrefix + "reply1";
        String replySig1 = hmacSigner.sign(ts, "POST", replyPath, "1", replyNonce1, replyBody);
        mockMvc.perform(post(replyPath)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(replyBody)
                        .header(InternalHmacAuthFilter.HEADER_TENANT_ID, "1")
                        .header(InternalHmacAuthFilter.HEADER_TIMESTAMP, String.valueOf(ts))
                        .header(InternalHmacAuthFilter.HEADER_NONCE, replyNonce1)
                        .header(InternalHmacAuthFilter.HEADER_SIGNATURE, replySig1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.deliveredToCustomer").value(true))
                .andExpect(jsonPath("$.data.visibility").value("PUBLIC"));

        // 4. Agent takes over -> epoch becomes 2; stale AI reply (fresh nonce, stale epoch=1) downgrades to COPILOT_DRAFT
        TenantContext.set(new TenantPrincipal(103L, 1L, "yunfan", "agent_chen", "陈思源", Role.AGENT));
        ticketService.takeoverTicket(ticket.getId());
        TenantContext.clear();

        String replyNonce2 = basePrefix + "reply2";
        String replySig2 = hmacSigner.sign(ts, "POST", replyPath, "1", replyNonce2, replyBody);
        double droppedBefore = meterRegistry.counter("deskpilot_ai_race_dropped_total").count();
        mockMvc.perform(post(replyPath)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(replyBody)
                        .header(InternalHmacAuthFilter.HEADER_TENANT_ID, "1")
                        .header(InternalHmacAuthFilter.HEADER_TIMESTAMP, String.valueOf(ts))
                        .header(InternalHmacAuthFilter.HEADER_NONCE, replyNonce2)
                        .header(InternalHmacAuthFilter.HEADER_SIGNATURE, replySig2))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.deliveredToCustomer").value(false))
                .andExpect(jsonPath("$.data.visibility").value("COPILOT_DRAFT"));
        assertThat(meterRegistry.counter("deskpilot_ai_race_dropped_total").count()).isEqualTo(droppedBefore + 1.0);

        // 5. Create another AI ticket and test /ai-handoff
        TenantContext.set(new TenantPrincipal(101L, 1L, "yunfan", "customer_lin", "林致远", Role.CUSTOMER));
        Ticket ticket2 = ticketService.createPortalTicket(
                "火星量子节点同步咨询",
                "请问如何配置火星量子节点同步？",
                "API_INTEGRATION",
                "P2",
                false
        );
        createdTicketIds.add(ticket2.getId());
        TenantContext.clear();

        String handoffPath = "/api/v1/internal/tickets/" + ticket2.getId() + "/ai-handoff";
        String handoffBody = objectMapper.writeValueAsString(Map.of(
                "expectedEpoch", 1,
                "reason", "NO_EVIDENCE",
                "intent", "API_INTEGRATION",
                "sentiment", "NEUTRAL",
                "retrievedSummary", "未命中高置信度知识库片段",
                "knowledgeGap", "缺少火星量子节点同步文档",
                "suggestedSkillGroupCode", "YF_API_TECH",
                "traceId", "trace-p3-002"
        ));
        String handoffNonce = basePrefix + "handoff";
        String handoffSig = hmacSigner.sign(ts, "POST", handoffPath, "1", handoffNonce, handoffBody);
        mockMvc.perform(post(handoffPath)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(handoffBody)
                        .header(InternalHmacAuthFilter.HEADER_TENANT_ID, "1")
                        .header(InternalHmacAuthFilter.HEADER_TIMESTAMP, String.valueOf(ts))
                        .header(InternalHmacAuthFilter.HEADER_NONCE, handoffNonce)
                        .header(InternalHmacAuthFilter.HEADER_SIGNATURE, handoffSig))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.alreadyHuman").value(false));

        Ticket afterHandoff = ticketMapper.findByTenantAndId(1L, ticket2.getId());
        assertThat(afterHandoff.getOwnerMode()).isEqualTo("HUMAN");
        assertThat(afterHandoff.getHandoffBriefJson()).contains("NO_EVIDENCE");
    }

    @Test
    void degradeWatchdogShouldFallbackTimedOutAiTicketsToHumanQueue() {
        TenantContext.set(new TenantPrincipal(101L, 1L, "yunfan", "customer_lin", "林致远", Role.CUSTOMER));
        Ticket ticket = ticketService.createPortalTicket(
                "AI 宕机超时降级验证工单",
                "模拟 Python AI 引擎停止后超时自动转人工",
                "ACCOUNT_AUTH",
                "P2",
                false
        );
        createdTicketIds.add(ticket.getId());
        TenantContext.clear();

        jdbcTemplate.update(
                "UPDATE tkt_ticket SET updated_at = NOW() - INTERVAL '2 minutes', ai_turn_started_at = NOW() - INTERVAL '2 minutes' WHERE id = ?",
                ticket.getId()
        );

        double before = meterRegistry.counter("deskpilot_ai_degrade_total").count();
        int degraded = degradeWatchdogService.degradeTimedOutAiTickets(Duration.ofSeconds(30));

        assertThat(degraded).isGreaterThanOrEqualTo(1);
        assertThat(meterRegistry.counter("deskpilot_ai_degrade_total").count()).isGreaterThanOrEqualTo(before + 1.0);

        Ticket after = ticketMapper.findByTenantAndId(1L, ticket.getId());
        assertThat(after.getOwnerMode()).isEqualTo("HUMAN");
        assertThat(after.getHandoffBriefJson()).contains("AI_ENGINE_UNAVAILABLE");
    }

    @Test
    void lateAiCallbackAfterDirectPublicReplyOrResolveShouldDowngradeToCopilotDraft() throws Exception {
        // Case 1: Agent directly sends PUBLIC reply on AI_AUTO ticket -> late AI callback downgrades
        TenantContext.set(new TenantPrincipal(101L, 1L, "yunfan", "customer_lin", "林致远", Role.CUSTOMER));
        Ticket ticket1 = ticketService.createPortalTicket(
                "A02 人工直复后迟到 AI 回调",
                "测试人工直接公开回复接管后旧 AI 回调不发送客户",
                "API_INTEGRATION",
                "P2",
                false
        );
        createdTicketIds.add(ticket1.getId());
        TenantContext.clear();

        // Agent sends PUBLIC reply via HTTP
        String agentLoginRes = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "tenantCode", "yunfan",
                                "identifier", "agent_chen",
                                "password", "DeskPilot@2026"
                        ))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String agentToken = objectMapper.readTree(agentLoginRes).path("data").path("accessToken").asText();

        mockMvc.perform(post("/api/v1/agent/tickets/" + ticket1.getId() + "/messages")
                        .header("Authorization", "Bearer " + agentToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "visibility", "PUBLIC",
                                "content", "人工坐席已直接回复客户"
                        ))))
                .andExpect(status().isOk());

        long ts = Instant.now().getEpochSecond();
        String prefix = "a02-" + System.nanoTime() + "-";
        String replyPath1 = "/api/v1/internal/tickets/" + ticket1.getId() + "/ai-reply";
        String body1 = objectMapper.writeValueAsString(Map.of(
                "expectedEpoch", 1,
                "expectedMsgSeq", 1,
                "content", "迟到的 AI 自动回复",
                "citations", List.of(),
                "traceId", "trace-a02-1"
        ));
        String nonce1 = prefix + "r1";
        mockMvc.perform(post(replyPath1)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body1)
                        .header(InternalHmacAuthFilter.HEADER_TENANT_ID, "1")
                        .header(InternalHmacAuthFilter.HEADER_TIMESTAMP, String.valueOf(ts))
                        .header(InternalHmacAuthFilter.HEADER_NONCE, nonce1)
                        .header(InternalHmacAuthFilter.HEADER_SIGNATURE, hmacSigner.sign(ts, "POST", replyPath1, "1", nonce1, body1)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.deliveredToCustomer").value(false))
                .andExpect(jsonPath("$.data.visibility").value("COPILOT_DRAFT"));

        // Case 2: AI_AUTO ticket resolved -> late AI callback with matching epoch MUST NOT write PUBLIC message
        TenantContext.set(new TenantPrincipal(101L, 1L, "yunfan", "customer_lin", "林致远", Role.CUSTOMER));
        Ticket ticket2 = ticketService.createPortalTicket(
                "A02 解决后迟到 AI 回调",
                "测试工单解决后同 epoch AI 回调不写公开消息",
                "API_INTEGRATION",
                "P2",
                false
        );
        createdTicketIds.add(ticket2.getId());
        TenantContext.clear();

        TenantContext.set(new TenantPrincipal(103L, 1L, "yunfan", "agent_chen", "陈思源", Role.AGENT));
        ticketService.resolveTicket(ticket2.getId(), "已解决");
        TenantContext.clear();

        String replyPath2 = "/api/v1/internal/tickets/" + ticket2.getId() + "/ai-reply";
        String body2 = objectMapper.writeValueAsString(Map.of(
                "expectedEpoch", 1,
                "expectedMsgSeq", 1,
                "content", "解决后迟到的 AI 回复",
                "citations", List.of(),
                "traceId", "trace-a02-2"
        ));
        String nonce2 = prefix + "r2";
        mockMvc.perform(post(replyPath2)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body2)
                        .header(InternalHmacAuthFilter.HEADER_TENANT_ID, "1")
                        .header(InternalHmacAuthFilter.HEADER_TIMESTAMP, String.valueOf(ts))
                        .header(InternalHmacAuthFilter.HEADER_NONCE, nonce2)
                        .header(InternalHmacAuthFilter.HEADER_SIGNATURE, hmacSigner.sign(ts, "POST", replyPath2, "1", nonce2, body2)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.deliveredToCustomer").value(false))
                .andExpect(jsonPath("$.data.visibility").value("COPILOT_DRAFT"));
    }

    @Test
    void aiTurnSequenceShouldPreventDuplicateAndOutOfOrderRepliesAndDegradeSecondTurnTimeout() throws Exception {
        TenantContext.set(new TenantPrincipal(101L, 1L, "yunfan", "customer_lin", "林致远", Role.CUSTOMER));
        Ticket ticket = ticketService.createPortalTicket(
                "B02 多轮追问与乱序防重测试",
                "第一轮提问",
                "API_INTEGRATION",
                "P2",
                false
        );
        createdTicketIds.add(ticket.getId());
        assertThat(ticket.getPendingCustomerMsgSeq()).isEqualTo(1L);
        TenantContext.clear();

        long ts = Instant.now().getEpochSecond();
        String prefix = "b02-" + System.nanoTime() + "-";
        String replyPath = "/api/v1/internal/tickets/" + ticket.getId() + "/ai-reply";

        // 1. First turn AI reply (expectedMsgSeq=1) -> PUBLIC & transitions to WAITING_CUSTOMER
        String bodyTurn1 = objectMapper.writeValueAsString(Map.of(
                "expectedEpoch", 1,
                "expectedMsgSeq", 1,
                "content", "第一轮 AI 答复",
                "citations", List.of(),
                "traceId", "trace-b02-1"
        ));
        String n1 = prefix + "1";
        mockMvc.perform(post(replyPath)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(bodyTurn1)
                        .header(InternalHmacAuthFilter.HEADER_TENANT_ID, "1")
                        .header(InternalHmacAuthFilter.HEADER_TIMESTAMP, String.valueOf(ts))
                        .header(InternalHmacAuthFilter.HEADER_NONCE, n1)
                        .header(InternalHmacAuthFilter.HEADER_SIGNATURE, hmacSigner.sign(ts, "POST", replyPath, "1", n1, bodyTurn1)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.deliveredToCustomer").value(true));

        Ticket afterTurn1 = ticketMapper.findByTenantAndId(1L, ticket.getId());
        assertThat(afterTurn1.getStatus()).isEqualTo("WAITING_CUSTOMER");
        assertThat(afterTurn1.getPendingCustomerMsgSeq()).isNull();
        assertThat(afterTurn1.getFirstRespondedAt()).isNotNull();

        // 2. Duplicate callback for same turn (expectedMsgSeq=1) -> downgraded to COPILOT_DRAFT
        String n2 = prefix + "2";
        mockMvc.perform(post(replyPath)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(bodyTurn1)
                        .header(InternalHmacAuthFilter.HEADER_TENANT_ID, "1")
                        .header(InternalHmacAuthFilter.HEADER_TIMESTAMP, String.valueOf(ts))
                        .header(InternalHmacAuthFilter.HEADER_NONCE, n2)
                        .header(InternalHmacAuthFilter.HEADER_SIGNATURE, hmacSigner.sign(ts, "POST", replyPath, "1", n2, bodyTurn1)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.deliveredToCustomer").value(false))
                .andExpect(jsonPath("$.data.visibility").value("COPILOT_DRAFT"));

        // 3. Customer sends follow-up (msgSeq=4 after seq1, seq2, seq3-draft) -> starts turn 2 (AI_HANDLING)
        String custLogin = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "tenantCode", "yunfan",
                                "identifier", "customer_lin",
                                "password", "DeskPilot@2026"
                        ))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String customerToken = objectMapper.readTree(custLogin).path("data").path("accessToken").asText();

        mockMvc.perform(post("/api/v1/portal/tickets/" + ticket.getId() + "/messages")
                        .header("Authorization", "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("content", "第二轮追问：还有报错"))))
                .andExpect(status().isOk());

        Ticket afterFollowUp = ticketMapper.findByTenantAndId(1L, ticket.getId());
        assertThat(afterFollowUp.getStatus()).isEqualTo("AI_HANDLING");
        assertThat(afterFollowUp.getPendingCustomerMsgSeq()).isGreaterThan(1L);

        // 4. Out-of-order stale reply (expectedMsgSeq=1) must NOT alter turn 2 status or pendingCustomerMsgSeq
        String n3 = prefix + "3";
        mockMvc.perform(post(replyPath)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(bodyTurn1)
                        .header(InternalHmacAuthFilter.HEADER_TENANT_ID, "1")
                        .header(InternalHmacAuthFilter.HEADER_TIMESTAMP, String.valueOf(ts))
                        .header(InternalHmacAuthFilter.HEADER_NONCE, n3)
                        .header(InternalHmacAuthFilter.HEADER_SIGNATURE, hmacSigner.sign(ts, "POST", replyPath, "1", n3, bodyTurn1)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.deliveredToCustomer").value(false));

        Ticket stillTurn2 = ticketMapper.findByTenantAndId(1L, ticket.getId());
        assertThat(stillTurn2.getStatus()).isEqualTo("AI_HANDLING");
        assertThat(stillTurn2.getPendingCustomerMsgSeq()).isEqualTo(afterFollowUp.getPendingCustomerMsgSeq());

        // 5. Second turn timeout (even though first_responded_at is ALREADY set!) -> watchdog degrades to HUMAN
        jdbcTemplate.update(
                "UPDATE tkt_ticket SET ai_turn_started_at = NOW() - INTERVAL '2 minutes' WHERE id = ?",
                ticket.getId()
        );
        int degraded = degradeWatchdogService.degradeTimedOutAiTickets(Duration.ofSeconds(30));
        assertThat(degraded).isGreaterThanOrEqualTo(1);
        Ticket afterDegrade = ticketMapper.findByTenantAndId(1L, ticket.getId());
        assertThat(afterDegrade.getOwnerMode()).isEqualTo("HUMAN");
    }
}
