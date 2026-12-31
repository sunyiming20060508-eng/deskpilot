package com.deskpilot.server.common.idempotency;

import com.deskpilot.server.common.tx.AfterCommitExecutor;
import com.deskpilot.server.sla.SlaEngineService;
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
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
class ClientRequestIdempotencyIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private AfterCommitExecutor afterCommitExecutor;

    @Autowired
    private SlaEngineService slaEngineService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private final List<Long> createdTicketIds = new ArrayList<>();
    private final List<String> createdReqIds = new ArrayList<>();

    @AfterEach
    void cleanup() {
        for (String reqId : createdReqIds) {
            jdbcTemplate.update("DELETE FROM sys_idempotency_key WHERE client_request_id = ?", reqId);
        }
        createdReqIds.clear();
        for (Long ticketId : createdTicketIds) {
            slaEngineService.clearAll(1L, ticketId);
            jdbcTemplate.update("DELETE FROM outbox_event WHERE aggregate_type = 'TICKET' AND aggregate_id = ?", ticketId);
            jdbcTemplate.update("DELETE FROM tkt_ticket WHERE id = ?", ticketId);
        }
        createdTicketIds.clear();
    }

    @Test
    void createTicketAndSendMessageShouldDeduplicateSameRequestIdRejectConflictAndAllowDistinctUsers() throws Exception {
        String customerLinToken = login("yunfan", "customer_lin");
        String customerZhouToken = login("yunfan", "customer_zhou");
        String sharedReqId = "b05-req-" + UUID.randomUUID().toString().substring(0, 12);
        createdReqIds.add(sharedReqId);

        String bodyA = objectMapper.writeValueAsString(Map.of(
                "title", "B05 幂等建单测试",
                "description", "网络抖动重试不应重复建单",
                "category", "API_INTEGRATION",
                "priority", "P2",
                "requestHuman", false
        ));

        // 1. First create -> 200 OK
        MvcResult firstRes = mockMvc.perform(post("/api/v1/portal/tickets")
                        .header("Authorization", "Bearer " + customerLinToken)
                        .header("X-Client-Request-Id", sharedReqId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(bodyA))
                .andExpect(status().isOk())
                .andReturn();
        long ticketId1 = objectMapper.readTree(firstRes.getResponse().getContentAsString())
                .path("data").path("id").asLong();
        createdTicketIds.add(ticketId1);

        // 2. Retry same request with same ID -> returns SAME ticket ID, outbox event only once
        MvcResult retryRes = mockMvc.perform(post("/api/v1/portal/tickets")
                        .header("Authorization", "Bearer " + customerLinToken)
                        .header("X-Client-Request-Id", sharedReqId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(bodyA))
                .andExpect(status().isOk())
                .andReturn();
        long ticketId2 = objectMapper.readTree(retryRes.getResponse().getContentAsString())
                .path("data").path("id").asLong();
        assertThat(ticketId2).isEqualTo(ticketId1);

        Integer outboxCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM outbox_event WHERE aggregate_type = 'TICKET' AND aggregate_id = ? AND event_type = 'TICKET_CREATED'",
                Integer.class, ticketId1
        );
        assertThat(outboxCount).isEqualTo(1);

        // 3. Same user + same ID + DIFFERENT payload -> 409 CONFLICT
        String differentBody = objectMapper.writeValueAsString(Map.of(
                "title", "完全不同的标题",
                "description", "不同描述",
                "category", "API_INTEGRATION",
                "priority", "P2",
                "requestHuman", false
        ));
        mockMvc.perform(post("/api/v1/portal/tickets")
                        .header("Authorization", "Bearer " + customerLinToken)
                        .header("X-Client-Request-Id", sharedReqId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(differentBody))
                .andExpect(status().isConflict());

        // 4. Different user using the SAME request ID -> allowed & creates independent ticket
        MvcResult otherUserRes = mockMvc.perform(post("/api/v1/portal/tickets")
                        .header("Authorization", "Bearer " + customerZhouToken)
                        .header("X-Client-Request-Id", sharedReqId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(bodyA))
                .andExpect(status().isOk())
                .andReturn();
        long otherTicketId = objectMapper.readTree(otherUserRes.getResponse().getContentAsString())
                .path("data").path("id").asLong();
        createdTicketIds.add(otherTicketId);
        assertThat(otherTicketId).isNotEqualTo(ticketId1);

        // 5. Message idempotency + active second send with new ID
        String msgReqId1 = "b05-msg1-" + UUID.randomUUID().toString().substring(0, 10);
        String msgReqId2 = "b05-msg2-" + UUID.randomUUID().toString().substring(0, 10);
        createdReqIds.add(msgReqId1);
        createdReqIds.add(msgReqId2);

        String msgBody = objectMapper.writeValueAsString(Map.of("content", "重复发送验证消息"));
        MvcResult m1 = mockMvc.perform(post("/api/v1/portal/tickets/" + ticketId1 + "/messages")
                        .header("Authorization", "Bearer " + customerLinToken)
                        .header("X-Client-Request-Id", msgReqId1)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(msgBody))
                .andExpect(status().isOk())
                .andReturn();
        long msgId1 = objectMapper.readTree(m1.getResponse().getContentAsString()).path("data").path("id").asLong();

        MvcResult m1Retry = mockMvc.perform(post("/api/v1/portal/tickets/" + ticketId1 + "/messages")
                        .header("Authorization", "Bearer " + customerLinToken)
                        .header("X-Client-Request-Id", msgReqId1)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(msgBody))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(objectMapper.readTree(m1Retry.getResponse().getContentAsString()).path("data").path("id").asLong())
                .isEqualTo(msgId1);

        // Active second send of same text with new request ID succeeds with a new message ID
        MvcResult m2 = mockMvc.perform(post("/api/v1/portal/tickets/" + ticketId1 + "/messages")
                        .header("Authorization", "Bearer " + customerLinToken)
                        .header("X-Client-Request-Id", msgReqId2)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(msgBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content").value("重复发送验证消息"))
                .andReturn();
        assertThat(objectMapper.readTree(m2.getResponse().getContentAsString()).path("data").path("id").asLong())
                .isNotEqualTo(msgId1);

        // 6. AfterCommitExecutor isolates non-fatal post-commit exceptions (Redis/WS failure)
        assertThatCode(() -> afterCommitExecutor.run(() -> {
            throw new RuntimeException("Simulated Redis/WS failure after commit");
        })).doesNotThrowAnyException();
    }

    private String login(String tenantCode, String identifier) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "tenantCode", tenantCode,
                                "identifier", identifier,
                                "password", "DeskPilot@2026"
                        ))))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString())
                .path("data").path("accessToken").asText();
    }
}
