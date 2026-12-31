package com.deskpilot.server.tool;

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

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
class Phase4ToolGatewayAndCopilotIntegrationTest {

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
    private final List<Long> createdApprovalIds = new ArrayList<>();
    private Long origOrder1001RefundCents;
    private String origOrder1001Status;

    @AfterEach
    void cleanup() {
        TenantContext.clear();
        if (origOrder1001RefundCents != null && origOrder1001Status != null) {
            jdbcTemplate.update(
                    "UPDATE biz_mock_order SET refund_amount_cents = ?, status = ? WHERE id = 1001",
                    origOrder1001RefundCents, origOrder1001Status
            );
            origOrder1001RefundCents = null;
            origOrder1001Status = null;
        }
        for (Long appId : createdApprovalIds) {
            jdbcTemplate.update("DELETE FROM tool_approval_request WHERE id = ?", appId);
        }
        createdApprovalIds.clear();
        for (Long ticketId : createdTicketIds) {
            slaEngineService.clearAll(1L, ticketId);
            jdbcTemplate.update("DELETE FROM outbox_event WHERE aggregate_type = 'TICKET' AND aggregate_id = ?", ticketId);
            jdbcTemplate.update("DELETE FROM tkt_ticket WHERE id = ?", ticketId);
        }
        createdTicketIds.clear();
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder signedInternalPost(
            String path,
            String tenantId,
            String body
    ) {
        long ts = Instant.now().getEpochSecond();
        String nonce = UUID.randomUUID().toString();
        String sig = hmacSigner.sign(ts, "POST", path, tenantId, nonce, body);
        return post(path)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .header(InternalHmacAuthFilter.HEADER_TENANT_ID, tenantId)
                .header(InternalHmacAuthFilter.HEADER_TIMESTAMP, String.valueOf(ts))
                .header(InternalHmacAuthFilter.HEADER_NONCE, nonce)
                .header(InternalHmacAuthFilter.HEADER_SIGNATURE, sig);
    }

    @Test
    void toolGatewaySecurityMatrixShouldBlockUnauthorizedAndInvalidCalls() throws Exception {
        Ticket ticket = createYunfanCustomerLinTicket("Tool Gateway 安全矩阵测试");
        String execPath = "/api/v1/internal/tools/execute";

        // 1. Unknown tool name -> 400 BAD_REQUEST
        String badToolBody = objectMapper.writeValueAsString(Map.of(
                "ticketId", ticket.getId(),
                "toolName", "drop_database",
                "args", Map.of()
        ));
        mockMvc.perform(signedInternalPost(execPath, "1", badToolBody))
                .andExpect(status().isBadRequest());

        // 2. L1 query_order for own order -> 200 OK
        String ownOrderBody = objectMapper.writeValueAsString(Map.of(
                "ticketId", ticket.getId(),
                "toolName", "query_order",
                "args", Map.of("orderNo", "YF-ORD-20260401-001")
        ));
        mockMvc.perform(signedInternalPost(execPath, "1", ownOrderBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.executed").value(true))
                .andExpect(jsonPath("$.data.result.order.orderNo").value("YF-ORD-20260401-001"));

        // 3. Cross-customer order query (1003 belongs to customer 102, ticket belongs to 101) -> 403 FORBIDDEN
        String otherCustOrderBody = objectMapper.writeValueAsString(Map.of(
                "ticketId", ticket.getId(),
                "toolName", "query_order",
                "args", Map.of("orderNo", "YF-ORD-20260318-003")
        ));
        mockMvc.perform(signedInternalPost(execPath, "1", otherCustOrderBody))
                .andExpect(status().isForbidden());

        // 4. Cross-tenant order query (XH-ORD-20260405-001 belongs to tenant 2) -> 403 FORBIDDEN
        String otherTenantOrderBody = objectMapper.writeValueAsString(Map.of(
                "ticketId", ticket.getId(),
                "toolName", "query_order",
                "args", Map.of("orderNo", "XH-ORD-20260405-001")
        ));
        mockMvc.perform(signedInternalPost(execPath, "1", otherTenantOrderBody))
                .andExpect(status().isForbidden());

        // 5. Over-refund approval creation -> 400 BAD_REQUEST (order 1001 amount is 2880000)
        String approvalPath = "/api/v1/internal/approvals";
        String overRefundBody = objectMapper.writeValueAsString(Map.of(
                "ticketId", ticket.getId(),
                "threadId", "th-over-" + UUID.randomUUID().toString().substring(0, 8),
                "toolName", "refund_order",
                "args", Map.of("orderNo", "YF-ORD-20260401-001", "amountCents", 99999999, "reason", "超额退款"),
                "idempotencyKey", "idem-over-" + UUID.randomUUID().toString().substring(0, 8),
                "summary", "超额退款测试"
        ));
        mockMvc.perform(signedInternalPost(approvalPath, "1", overRefundBody))
                .andExpect(status().isBadRequest());

        // 6. Direct L2 execution without approval token -> 403 FORBIDDEN
        String directL2Body = objectMapper.writeValueAsString(Map.of(
                "ticketId", ticket.getId(),
                "toolName", "refund_order",
                "args", Map.of("orderNo", "YF-ORD-20260401-001", "amountCents", 1000, "reason", "绕过审批")
        ));
        mockMvc.perform(signedInternalPost(execPath, "1", directL2Body))
                .andExpect(status().isForbidden());
    }

    @Test
    void approvalRbacAndStrictIdempotentRefundExecutionShouldWorkExactlyOnce() throws Exception {
        Map<String, Object> beforeOrder = jdbcTemplate.queryForMap(
                "SELECT refund_amount_cents, status FROM biz_mock_order WHERE id = 1001"
        );
        origOrder1001RefundCents = ((Number) beforeOrder.get("refund_amount_cents")).longValue();
        origOrder1001Status = (String) beforeOrder.get("status");

        Ticket ticket = createYunfanCustomerLinTicket("L2 退款审批与严格幂等测试");
        String approvalPath = "/api/v1/internal/approvals";
        String execPath = "/api/v1/internal/tools/execute";
        String idemKey = "idem-p4-refund-" + UUID.randomUUID().toString().substring(0, 10);
        String threadId = "hitl-" + idemKey;
        long ts = Instant.now().getEpochSecond();

        // 1. Create PENDING approval request
        String createBody = objectMapper.writeValueAsString(Map.of(
                "ticketId", ticket.getId(),
                "threadId", threadId,
                "toolName", "refund_order",
                "args", Map.of("orderNo", "YF-ORD-20260401-001", "amountCents", 50000, "reason", "集成测试退款"),
                "idempotencyKey", idemKey,
                "summary", "退款 50000 分"
        ));
        MvcResult createRes = mockMvc.perform(signedInternalPost(approvalPath, "1", createBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PENDING"))
                .andReturn();

        JsonNode createdNode = objectMapper.readTree(createRes.getResponse().getContentAsString()).path("data");
        long approvalId = createdNode.path("id").asLong();
        createdApprovalIds.add(approvalId);

        // 2. AGENT & CUSTOMER calling /approve -> 403 FORBIDDEN
        String customerToken = jwtTokenProvider.createToken(
                new TenantPrincipal(101L, 1L, "yunfan", "customer_lin", "林致远", Role.CUSTOMER)
        );
        String agentToken = jwtTokenProvider.createToken(
                new TenantPrincipal(103L, 1L, "yunfan", "agent_chen", "陈思源", Role.AGENT)
        );
        String supervisorToken = jwtTokenProvider.createToken(
                new TenantPrincipal(106L, 1L, "yunfan", "supervisor_xu", "许嘉宁", Role.SUPERVISOR)
        );

        mockMvc.perform(post("/api/v1/agent/approvals/" + approvalId + "/approve")
                        .header("Authorization", "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"comment\":\"越权\"}"))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/v1/agent/approvals/" + approvalId + "/approve")
                        .header("Authorization", "Bearer " + agentToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"comment\":\"越权\"}"))
                .andExpect(status().isForbidden());

        // AGENT can read approval list -> 200 OK
        mockMvc.perform(get("/api/v1/agent/approvals")
                        .param("ticketId", String.valueOf(ticket.getId()))
                        .header("Authorization", "Bearer " + agentToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].id").value(approvalId));

        // 3. Forged token before approval -> 409 CONFLICT (still PENDING)
        String forgedBody = objectMapper.writeValueAsString(Map.of(
                "ticketId", ticket.getId(),
                "toolName", "refund_order",
                "args", Map.of(),
                "approvalRequestId", approvalId,
                "approvalToken", "forged-token",
                "idempotencyKey", idemKey
        ));
        mockMvc.perform(signedInternalPost(execPath, "1", forgedBody))
                .andExpect(status().isConflict());

        // 4. SUPERVISOR approves -> status APPROVED + approval_token generated
        mockMvc.perform(post("/api/v1/agent/approvals/" + approvalId + "/approve")
                        .header("Authorization", "Bearer " + supervisorToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"comment\":\"核实无误，批准退款\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.approval.status").value("APPROVED"));

        String realToken = jdbcTemplate.queryForObject(
                "SELECT approval_token FROM tool_approval_request WHERE id = ?",
                String.class,
                approvalId
        );
        assertThat(realToken).isNotBlank();

        // 5. Forged token after approval -> 403 FORBIDDEN
        mockMvc.perform(signedInternalPost(execPath, "1", forgedBody))
                .andExpect(status().isForbidden());

        // 6. Execute L2 refund_order with valid approvalToken -> executed=true, idempotentHit=false
        String validExecBody = objectMapper.writeValueAsString(Map.of(
                "ticketId", ticket.getId(),
                "toolName", "refund_order",
                "args", Map.of("orderNo", "YF-ORD-20260401-001", "amountCents", 50000, "reason", "集成测试退款"),
                "approvalRequestId", approvalId,
                "approvalToken", realToken,
                "idempotencyKey", idemKey
        ));
        String execNonce1 = UUID.randomUUID().toString();
        String validExecSig1 = hmacSigner.sign(ts, "POST", execPath, "1", execNonce1, validExecBody);

        mockMvc.perform(post(execPath)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validExecBody)
                        .header(InternalHmacAuthFilter.HEADER_TENANT_ID, "1")
                        .header(InternalHmacAuthFilter.HEADER_TIMESTAMP, String.valueOf(ts))
                        .header(InternalHmacAuthFilter.HEADER_NONCE, execNonce1)
                        .header(InternalHmacAuthFilter.HEADER_SIGNATURE, validExecSig1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.executed").value(true))
                .andExpect(jsonPath("$.data.idempotentHit").value(false))
                .andExpect(jsonPath("$.data.result.refundedThisTimeCents").value(50000));

        // 6b. Exact network replay with SAME nonce -> 401 UNAUTHORIZED
        mockMvc.perform(post(execPath)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validExecBody)
                        .header(InternalHmacAuthFilter.HEADER_TENANT_ID, "1")
                        .header(InternalHmacAuthFilter.HEADER_TIMESTAMP, String.valueOf(ts))
                        .header(InternalHmacAuthFilter.HEADER_NONCE, execNonce1)
                        .header(InternalHmacAuthFilter.HEADER_SIGNATURE, validExecSig1))
                .andExpect(status().isUnauthorized());

        Long refundedAfterFirst = jdbcTemplate.queryForObject(
                "SELECT refund_amount_cents FROM biz_mock_order WHERE id = 1001",
                Long.class
        );
        assertThat(refundedAfterFirst).isEqualTo(origOrder1001RefundCents + 50000L);

        // 7. Business retry (fresh nonce, SAME idempotencyKey) -> idempotentHit=true AND refund_amount_cents unchanged!
        mockMvc.perform(signedInternalPost(execPath, "1", validExecBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.executed").value(true))
                .andExpect(jsonPath("$.data.idempotentHit").value(true))
                .andExpect(jsonPath("$.data.result.refundedThisTimeCents").value(50000));

        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM tkt_message WHERE tenant_id=1 AND visibility='PUBLIC'
                AND metadata_json->>'approvalRequestId'=? AND metadata_json->>'approvalDecision'='EXECUTED'
                AND content LIKE '%500.00%'
                """, Long.class, Long.toString(approvalId))).isEqualTo(1L);

        Long refundedAfterReplay = jdbcTemplate.queryForObject(
                "SELECT refund_amount_cents FROM biz_mock_order WHERE id = 1001",
                Long.class
        );
        assertThat(refundedAfterReplay).isEqualTo(origOrder1001RefundCents + 50000L);
    }

    @Test
    void copilotStreamEndpointShouldEnforceRoleAndTenantIsolation() throws Exception {
        String customerToken = jwtTokenProvider.createToken(
                new TenantPrincipal(101L, 1L, "yunfan", "customer_lin", "林致远", Role.CUSTOMER)
        );
        String tenant2AgentToken = jwtTokenProvider.createToken(
                new TenantPrincipal(202L, 2L, "xinghe", "agent_lu", "陆文博", Role.AGENT)
        );

        // 1. CUSTOMER calling copilot SSE endpoint -> 403 FORBIDDEN
        mockMvc.perform(post("/api/v1/agent/tickets/1001/copilot/draft/stream")
                        .header("Authorization", "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"agentHint\":\"测试\"}"))
                .andExpect(status().isForbidden());

        // 2. Tenant 2 AGENT accessing Tenant 1 ticket (1001) -> 404 NOT_FOUND
        mockMvc.perform(post("/api/v1/agent/tickets/1001/copilot/draft/stream")
                        .header("Authorization", "Bearer " + tenant2AgentToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"agentHint\":\"跨租户越权\"}"))
                .andExpect(status().isNotFound());
    }

    @Test
    void approvalRejectShouldWriteSingleStandardCustomerMessageEvenWhenAiUnavailable() throws Exception {
        Map<String, Object> beforeOrder = jdbcTemplate.queryForMap(
                "SELECT refund_amount_cents, status FROM biz_mock_order WHERE id = 1001"
        );
        origOrder1001RefundCents = ((Number) beforeOrder.get("refund_amount_cents")).longValue();
        origOrder1001Status = (String) beforeOrder.get("status");

        Ticket ticket = createYunfanCustomerLinTicket("A07 审批驳回客户消息一致性测试");
        String idemKey = "idem-a07-rej-" + UUID.randomUUID().toString().substring(0, 10);
        String createBody = objectMapper.writeValueAsString(Map.of(
                "ticketId", ticket.getId(),
                "threadId", "hitl-" + idemKey,
                "toolName", "refund_order",
                "args", Map.of("orderNo", "YF-ORD-20260401-001", "amountCents", 30000, "reason", "测试驳回"),
                "idempotencyKey", idemKey,
                "summary", "退款 30000 分"
        ));
        MvcResult createRes = mockMvc.perform(signedInternalPost("/api/v1/internal/approvals", "1", createBody))
                .andExpect(status().isOk())
                .andReturn();
        long approvalId = objectMapper.readTree(createRes.getResponse().getContentAsString())
                .path("data").path("id").asLong();
        createdApprovalIds.add(approvalId);

        String supervisorToken = jwtTokenProvider.createToken(
                new TenantPrincipal(106L, 1L, "yunfan", "supervisor_xu", "许嘉宁", Role.SUPERVISOR)
        );
        String customerToken = jwtTokenProvider.createToken(
                new TenantPrincipal(101L, 1L, "yunfan", "customer_lin", "林致远", Role.CUSTOMER)
        );

        String internalSecretComment = "内部风控复核：疑似重复报销，暂不放款";
        mockMvc.perform(post("/api/v1/agent/approvals/" + approvalId + "/reject")
                        .header("Authorization", "Bearer " + supervisorToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("comment", internalSecretComment))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.approval.status").value("REJECTED"))
                .andExpect(jsonPath("$.data.decisionStatus").value("REJECTED"))
                .andExpect(jsonPath("$.data.customerMessageWritten").value(true));

        // Duplicate reject must return 409 CONFLICT
        mockMvc.perform(post("/api/v1/agent/approvals/" + approvalId + "/reject")
                        .header("Authorization", "Bearer " + supervisorToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"comment\":\"重复驳回\"}"))
                .andExpect(status().isConflict());

        // Order must NOT be modified
        Long refundedAfter = jdbcTemplate.queryForObject(
                "SELECT refund_amount_cents FROM biz_mock_order WHERE id = 1001",
                Long.class
        );
        assertThat(refundedAfter).isEqualTo(origOrder1001RefundCents);

        // Portal timeline must contain exactly 1 rejection notice, and MUST NOT leak internal review comment
        MvcResult msgsRes = mockMvc.perform(get("/api/v1/portal/tickets/" + ticket.getId() + "/messages?afterSeq=0")
                        .header("Authorization", "Bearer " + customerToken))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode msgs = objectMapper.readTree(msgsRes.getResponse().getContentAsString()).path("data");
        int rejectNoticeCount = 0;
        for (JsonNode m : msgs) {
            String content = m.path("content").asText();
            assertThat(content).doesNotContain(internalSecretComment);
            if (content.contains("未通过审批")) {
                rejectNoticeCount++;
            }
        }
        assertThat(rejectNoticeCount).isEqualTo(1);
    }

    private Ticket createYunfanCustomerLinTicket(String title) {
        TenantContext.set(new TenantPrincipal(101L, 1L, "yunfan", "customer_lin", "林致远", Role.CUSTOMER));
        try {
            Ticket ticket = ticketService.createPortalTicket(
                    title,
                    "测试订单 YF-ORD-20260401-001 退款审批流程",
                    "BILLING_REFUND",
                    "P2",
                    false
            );
            createdTicketIds.add(ticket.getId());
            return ticket;
        } finally {
            TenantContext.clear();
        }
    }
}
