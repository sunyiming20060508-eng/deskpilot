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

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class AdminApprovalQaAndReportIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private TenantBootstrapService bootstrapService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void d06d07_approvalQueuePagingUnauditedQaAndAuditableMetricsReport() throws Exception {
        String tenantCode = "rptflow_" + (System.currentTimeMillis() % 100000);
        Long tenantId = null;
        try {
            var boot = bootstrapService.bootstrapTenant(new TenantBootstrapService.BootstrapCommand(
                    tenantCode, "治理报表测试租户", "SaaS", "D06/D07 验收", "RPT",
                    "admin_rpt", "admin@" + tenantCode + ".com", "管理员", "AdminPass123!"
            ));
            tenantId = boot.tenantId();
            Long defaultGroupId = boot.defaultSkillGroupId();
            String adminToken = login(tenantCode, "admin_rpt", "AdminPass123!");

            long custId = createUser(adminToken, "cust_rpt", "cust@" + tenantCode + ".com", "客户", "CUSTOMER", "CustPass123!", 0);
            assertThat(custId).isPositive();
            mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/v1/admin/service-categories")
                            .header("Authorization", "Bearer " + adminToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "categoryCode", "GENERAL", "name", "综合咨询", "sortOrder", 10, "active", true
                            ))))
                    .andExpect(status().isOk());
            // The admin handles these tickets from an active agent workspace.
            mockMvc.perform(post("/api/v1/agent/heartbeat").header("Authorization", "Bearer " + adminToken))
                    .andExpect(status().isOk());
            String custToken = login(tenantCode, "cust_rpt", "CustPass123!");

            // D07 空租户报表：空分母必须返回 null，不虚高成 100%
            mockMvc.perform(get("/api/v1/admin/analytics/report")
                            .header("Authorization", "Bearer " + adminToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.asOf").isNotEmpty())
                    .andExpect(jsonPath("$.data.totalCreated").value(0))
                    .andExpect(jsonPath("$.data.frt.eligibleCount").value(0))
                    .andExpect(jsonPath("$.data.frt.rate").doesNotExist())
                    .andExpect(jsonPath("$.data.ttr.rate").doesNotExist())
                    .andExpect(jsonPath("$.data.csat.sampleCount").value(0))
                    .andExpect(jsonPath("$.data.csat.averageScore").doesNotExist());

            mockMvc.perform(get("/api/v1/admin/analytics/dashboard").header("Authorization", "Bearer " + adminToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.kpis.slaComplianceRate").doesNotExist())
                    .andExpect(jsonPath("$.data.kpis.aiAutoResolutionRate").doesNotExist());

            // 创建 3 条固定样本工单
            // T1: 纯人工解决 + 首响/解决达标 + CSAT=5 + 关闭（未质检）
            JsonNode t1 = createTicket(custToken, "样本1-纯人工达标", "P2");
            long t1Id = t1.path("id").asLong();
            mockMvc.perform(post("/api/v1/agent/tickets/" + t1Id + "/messages")
                            .header("Authorization", "Bearer " + adminToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of("visibility", "PUBLIC", "content", "人工已处理"))))
                    .andExpect(status().isOk());
            mockMvc.perform(post("/api/v1/agent/tickets/" + t1Id + "/resolve")
                            .header("Authorization", "Bearer " + adminToken))
                    .andExpect(status().isOk());
            mockMvc.perform(post("/api/v1/agent/tickets/" + t1Id + "/close")
                            .header("Authorization", "Bearer " + adminToken))
                    .andExpect(status().isOk());
            mockMvc.perform(post("/api/v1/portal/tickets/" + t1Id + "/csat")
                            .header("Authorization", "Bearer " + custToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of("score", 5, "comment", "非常满意"))))
                    .andExpect(status().isOk());

            // T2: AI 辅助解决（有 AI 消息 + 人工消息）+ 重开过一次 + 违约 TTR + CSAT=3 + 关闭
            JsonNode t2 = createTicket(custToken, "样本2-AI辅助重开", "P1");
            long t2Id = t2.path("id").asLong();
            jdbcTemplate.update("""
                    INSERT INTO tkt_message (tenant_id, ticket_id, msg_seq, sender_type, sender_id, visibility, content, created_at)
                    VALUES (?, ?, 2, 'AI', NULL, 'PUBLIC', 'AI 初步建议', NOW())
                    """, tenantId, t2Id);
            mockMvc.perform(post("/api/v1/agent/tickets/" + t2Id + "/messages")
                            .header("Authorization", "Bearer " + adminToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of("visibility", "PUBLIC", "content", "人工补充处理"))))
                    .andExpect(status().isOk());
            mockMvc.perform(post("/api/v1/agent/tickets/" + t2Id + "/resolve")
                            .header("Authorization", "Bearer " + adminToken))
                    .andExpect(status().isOk());
            mockMvc.perform(post("/api/v1/portal/tickets/" + t2Id + "/reopen")
                            .header("Authorization", "Bearer " + custToken))
                    .andExpect(status().isOk());
            jdbcTemplate.update("UPDATE tkt_ticket SET ttr_breached = TRUE, sla_breached = TRUE WHERE tenant_id = ? AND id = ?", tenantId, t2Id);
            mockMvc.perform(post("/api/v1/agent/tickets/" + t2Id + "/resolve")
                            .header("Authorization", "Bearer " + adminToken))
                    .andExpect(status().isOk());
            mockMvc.perform(post("/api/v1/agent/tickets/" + t2Id + "/close")
                            .header("Authorization", "Bearer " + adminToken))
                    .andExpect(status().isOk());
            mockMvc.perform(post("/api/v1/portal/tickets/" + t2Id + "/csat")
                            .header("Authorization", "Bearer " + custToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of("score", 3, "comment", "一般"))))
                    .andExpect(status().isOk());

            // T3: 仍在途（积压=1），挂 2 条审批（1 PENDING + 1 REJECTED）
            JsonNode t3 = createTicket(custToken, "样本3-在途审批", "P2");
            long t3Id = t3.path("id").asLong();
            jdbcTemplate.update("""
                    INSERT INTO tool_approval_request (tenant_id, ticket_id, thread_id, tool_name, args_json, risk_level, status, idempotency_key, requested_by, created_at)
                    VALUES (?, ?, 'th-1', 'issue_refund', '{"amount":50}'::jsonb, 'HIGH', 'PENDING', 'idem-1-' || ?, 'AI', NOW()),
                           (?, ?, 'th-2', 'upgrade_qps', '{"qps":200}'::jsonb, 'MEDIUM', 'REJECTED', 'idem-2-' || ?, 'AI', NOW())
                    """, tenantId, t3Id, tenantId, tenantId, t3Id, tenantId);

            // D06: 审批分页队列筛选验证
            mockMvc.perform(get("/api/v1/agent/approvals/page?status=PENDING&page=1&size=10")
                            .header("Authorization", "Bearer " + adminToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.total").value(1))
                    .andExpect(jsonPath("$.data.pendingCount").value(1))
                    .andExpect(jsonPath("$.data.items[0].toolName").value("issue_refund"));

            mockMvc.perform(get("/api/v1/agent/approvals/page?page=1&size=1")
                            .header("Authorization", "Bearer " + adminToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.total").value(2))
                    .andExpect(jsonPath("$.data.items.length()").value(1));

            jdbcTemplate.update("""
                    INSERT INTO tool_approval_request (tenant_id, ticket_id, thread_id, tool_name, args_json, risk_level, status, idempotency_key, requested_by, created_at)
                    SELECT ?, ?, 'older-' || n, 'upgrade_qps', '{}'::jsonb, 'MEDIUM', 'PENDING',
                           'older-' || ? || '-' || n, 'AI', NOW() - n * INTERVAL '1 minute'
                    FROM generate_series(1, 10) n
                    """, tenantId, t3Id, tenantId);
            var pendingIds = jdbcTemplate.queryForList("""
                    SELECT id FROM tool_approval_request WHERE tenant_id = ? AND status = 'PENDING'
                    ORDER BY created_at ASC, id ASC
                    """, Long.class, tenantId);
            mockMvc.perform(get("/api/v1/agent/approvals/page?status=PENDING&page=1&size=10")
                            .header("Authorization", "Bearer " + adminToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.pendingCount").value(11))
                    .andExpect(jsonPath("$.data.items.length()").value(10))
                    .andExpect(jsonPath("$.data.items[0].id").value(pendingIds.get(0)))
                    .andExpect(jsonPath("$.data.items[9].id").value(pendingIds.get(9)));
            mockMvc.perform(get("/api/v1/agent/approvals/page?status=PENDING&page=2&size=10")
                            .header("Authorization", "Bearer " + adminToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.items.length()").value(1))
                    .andExpect(jsonPath("$.data.items[0].id").value(pendingIds.get(10)));

            // D06: 未质检已关闭工单列表应包含 T1、T2（共 2 条）
            mockMvc.perform(get("/api/v1/admin/qa/unaudited?page=1&size=10")
                            .header("Authorization", "Bearer " + adminToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.total").value(2))
                    .andExpect(jsonPath("$.data.items[0].ticketId").value(t2Id))
                    .andExpect(jsonPath("$.data.items[1].ticketId").value(t1Id));

            // D06: AI 引擎不可用时触发补跑质检，应明确返回 triggered=false 而非假成功
            mockMvc.perform(post("/api/v1/admin/qa/tickets/" + t1Id + "/trigger")
                            .header("Authorization", "Bearer " + adminToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.triggered").value(false));

            mockMvc.perform(get("/api/v1/admin/qa/unaudited")
                            .header("Authorization", "Bearer " + adminToken))
                    .andExpect(jsonPath("$.data.items[0].qaStatus").value("NOT_RUN"))
                    .andExpect(jsonPath("$.data.items[1].qaStatus").value("FAILED"))
                    .andExpect(jsonPath("$.data.items[1].attemptCount").value(1));
            mockMvc.perform(get("/api/v1/agent/approvals/page?status=NOTIFY_PENDING")
                            .header("Authorization", "Bearer " + adminToken))
                    .andExpect(jsonPath("$.data.total").value(1));
            mockMvc.perform(get("/api/v1/agent/approvals/page?status=COMPLETED")
                            .header("Authorization", "Bearer " + adminToken))
                    .andExpect(jsonPath("$.data.total").value(0));

            // D07: 核对精确分子分母
            // totalCreated=3, backlogCount=1, completedCount=2
            // frt: T1/T2 均已首响且达标 -> met=2, eligible=2, rate=100.0
            // ttr: T1 达标, T2 违约 -> met=1, eligible=2, rate=50.0
            // resolutionBreakdown: pureHuman=1 (T1), aiAssisted=1 (T2), pureAi=0, unknown=0
            // reopen: reopenedCount=1, completedCount=2, rate=50.0
            // csat: sampleCount=2, averageScore=4.0
            mockMvc.perform(get("/api/v1/admin/analytics/report?skillGroupId=" + defaultGroupId)
                            .header("Authorization", "Bearer " + adminToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.totalCreated").value(3))
                    .andExpect(jsonPath("$.data.backlogCount").value(1))
                    .andExpect(jsonPath("$.data.completedCount").value(2))
                    .andExpect(jsonPath("$.data.frt.metCount").value(2))
                    .andExpect(jsonPath("$.data.frt.eligibleCount").value(2))
                    .andExpect(jsonPath("$.data.frt.rate").value(100.0))
                    .andExpect(jsonPath("$.data.ttr.metCount").value(1))
                    .andExpect(jsonPath("$.data.ttr.eligibleCount").value(2))
                    .andExpect(jsonPath("$.data.ttr.rate").value(50.0))
                    .andExpect(jsonPath("$.data.resolutionBreakdown.pureHumanCount").value(1))
                    .andExpect(jsonPath("$.data.resolutionBreakdown.aiAssistedCount").value(1))
                    .andExpect(jsonPath("$.data.resolutionBreakdown.pureAiCount").value(0))
                    .andExpect(jsonPath("$.data.reopen.reopenedCount").value(1))
                    .andExpect(jsonPath("$.data.reopen.everResolvedCount").value(2))
                    .andExpect(jsonPath("$.data.reopen.rate").value(50.0))
                    .andExpect(jsonPath("$.data.csat.sampleCount").value(2))
                    .andExpect(jsonPath("$.data.csat.averageScore").value(4.0))
                    .andExpect(jsonPath("$.data.frt.pendingCount").value(1))
                    .andExpect(jsonPath("$.data.ttr.pendingCount").value(1))
                    .andExpect(jsonPath("$.data.pendingReplyCount").value(1));

            verifyDurations(tenantId, adminToken, defaultGroupId, t1Id, t2Id, t3Id);
        } finally {
            if (tenantId != null) {
                jdbcTemplate.update("DELETE FROM tool_approval_request WHERE tenant_id = ?", tenantId);
                jdbcTemplate.update("DELETE FROM outbox_event WHERE tenant_id = ?", tenantId);
                jdbcTemplate.update("DELETE FROM tkt_event_log WHERE tenant_id = ?", tenantId);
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
    void r07_reopenRateUsesEverResolvedDenominatorAndDeduplicatesMultipleReopensOnSameTicket() throws Exception {
        String tenantCode = "r07_" + (System.currentTimeMillis() % 100000);
        Long tenantId = null;
        try {
            var boot = bootstrapService.bootstrapTenant(new TenantBootstrapService.BootstrapCommand(
                    tenantCode, "R07 重开率口径租户", "SaaS", "R07 回归", "R07",
                    "admin_r07", "admin@" + tenantCode + ".com", "管理员", "AdminPass123!"
            ));
            tenantId = boot.tenantId();
            String adminToken = login(tenantCode, "admin_r07", "AdminPass123!");
            createUser(adminToken, "cust_r07", "cust@" + tenantCode + ".com", "客户", "CUSTOMER", "CustPass123!", 0);
            mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/v1/admin/service-categories")
                            .header("Authorization", "Bearer " + adminToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "categoryCode", "GENERAL", "name", "综合咨询", "sortOrder", 10, "active", true
                            ))))
                    .andExpect(status().isOk());
            // The admin handles these tickets from an active agent workspace.
            mockMvc.perform(post("/api/v1/agent/heartbeat").header("Authorization", "Bearer " + adminToken))
                    .andExpect(status().isOk());
            String custToken = login(tenantCode, "cust_r07", "CustPass123!");

            // 工单 3：解决并关闭
            long t3 = createTicket(custToken, "R07-工单3", "P2").path("id").asLong();
            mockMvc.perform(post("/api/v1/agent/tickets/" + t3 + "/resolve").header("Authorization", "Bearer " + adminToken))
                    .andExpect(status().isOk());
            mockMvc.perform(post("/api/v1/agent/tickets/" + t3 + "/close").header("Authorization", "Bearer " + adminToken))
                    .andExpect(status().isOk());

            // 工单 1：解决后重开两次（同单多次重开只计 1 次，且目前处于在办状态）
            long t1 = createTicket(custToken, "R07-工单1", "P2").path("id").asLong();
            mockMvc.perform(post("/api/v1/agent/tickets/" + t1 + "/resolve").header("Authorization", "Bearer " + adminToken))
                    .andExpect(status().isOk());
            mockMvc.perform(post("/api/v1/portal/tickets/" + t1 + "/reopen").header("Authorization", "Bearer " + custToken))
                    .andExpect(status().isOk());
            mockMvc.perform(post("/api/v1/agent/tickets/" + t1 + "/resolve").header("Authorization", "Bearer " + adminToken))
                    .andExpect(status().isOk());
            mockMvc.perform(post("/api/v1/portal/tickets/" + t1 + "/reopen").header("Authorization", "Bearer " + custToken))
                    .andExpect(status().isOk());

            // 工单 2：解决后重开一次（目前处于在办状态）
            long t2 = createTicket(custToken, "R07-工单2", "P2").path("id").asLong();
            mockMvc.perform(post("/api/v1/agent/tickets/" + t2 + "/resolve").header("Authorization", "Bearer " + adminToken))
                    .andExpect(status().isOk());
            mockMvc.perform(post("/api/v1/portal/tickets/" + t2 + "/reopen").header("Authorization", "Bearer " + custToken))
                    .andExpect(status().isOk());

            // 曾解决 3 单，其中 2 单发生过重开，当前完成仅 1 单 -> 重开率必须是 2/3 = 66.67%，绝不是 200%
            mockMvc.perform(get("/api/v1/admin/analytics/report")
                            .header("Authorization", "Bearer " + adminToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.totalCreated").value(3))
                    .andExpect(jsonPath("$.data.completedCount").value(1))
                    .andExpect(jsonPath("$.data.reopen.reopenedCount").value(2))
                    .andExpect(jsonPath("$.data.reopen.everResolvedCount").value(3))
                    .andExpect(jsonPath("$.data.reopen.rate").value(66.67))
                    .andExpect(jsonPath("$.data.firstResolution.sampleCount").value(3))
                    .andExpect(jsonPath("$.data.finalResolution.sampleCount").value(1));

            // February: one new ticket, two solved (both created in January), one valid reopen.
            jdbcTemplate.update("""
                    UPDATE tkt_ticket SET created_at = CASE WHEN id = ? THEN '2025-02-01 00:00Z'::timestamptz
                        ELSE '2025-01-20 00:00Z'::timestamptz END WHERE tenant_id = ?
                    """, t3, tenantId);
            jdbcTemplate.update("DELETE FROM tkt_event_log WHERE tenant_id = ?", tenantId);
            jdbcTemplate.update("""
                    INSERT INTO tkt_event_log(tenant_id,ticket_id,event_type,actor_type,created_at) VALUES
                    (?,?,'TICKET_RESOLVED','AGENT','2025-02-01 00:00Z'),
                    (?,?,'TICKET_REOPENED','CUSTOMER','2025-02-05 00:00Z'),
                    (?,?,'TICKET_RESOLVED','AGENT','2025-02-06 00:00Z'),
                    (?,?,'TICKET_REOPENED','CUSTOMER','2025-02-02 00:00Z'),
                    (?,?,'TICKET_RESOLVED','AGENT','2025-02-10 00:00Z'),
                    (?,?,'TICKET_REOPENED','CUSTOMER','2025-03-01 00:00Z'),
                    (?,?,'TICKET_RESOLVED','AGENT','2025-03-01 00:00Z')
                    """, tenantId,t1, tenantId,t1, tenantId,t1, tenantId,t2, tenantId,t2, tenantId,t2, tenantId,t3);
            String start = "2025-02-01T00:00:00Z", end = "2025-03-01T00:00:00Z";
            mockMvc.perform(get("/api/v1/admin/analytics/report").param("from", start).param("to", end)
                            .param("detail", "reopened").header("Authorization", "Bearer " + adminToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.totalCreated").value(1))
                    .andExpect(jsonPath("$.data.reopen.everResolvedCount").value(2))
                    .andExpect(jsonPath("$.data.reopen.rate").value(50.0))
                    .andExpect(jsonPath("$.data.details.items.length()").value(1))
                    .andExpect(jsonPath("$.data.details.items[0].id").value(t1))
                    .andExpect(jsonPath("$.data.details.items[0].reopenedAt").isNotEmpty());
            mockMvc.perform(get("/api/v1/admin/analytics/report").param("from", start).param("to", end)
                            .param("detail", "created").header("Authorization", "Bearer " + adminToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.details.items[0].id").value(t3));
            mockMvc.perform(get("/api/v1/admin/analytics/report").param("from", end).param("to", start)
                            .header("Authorization", "Bearer " + adminToken))
                    .andExpect(status().isBadRequest());
        } finally {
            if (tenantId != null) {
                jdbcTemplate.update("DELETE FROM tool_approval_request WHERE tenant_id = ?", tenantId);
                jdbcTemplate.update("DELETE FROM outbox_event WHERE tenant_id = ?", tenantId);
                jdbcTemplate.update("DELETE FROM tkt_event_log WHERE tenant_id = ?", tenantId);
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

    private void verifyDurations(long tenant, String token, long group, long one, long two, long open) throws Exception {
        // Two completed tickets: first 10/20 min, final 10/50 min. Third has no public answer.
        jdbcTemplate.update("DELETE FROM tkt_event_log WHERE tenant_id=?", tenant);
        jdbcTemplate.update("DELETE FROM tkt_message WHERE tenant_id=?", tenant);
        jdbcTemplate.update("""
                UPDATE tkt_ticket SET created_at='2025-02-01 00:00Z', first_responded_at=NULL,
                  first_response_due_at='2025-02-01 00:04Z', resolve_due_at='2025-02-01 00:40Z',
                  assignee_id=(SELECT id FROM sys_user WHERE tenant_id=? AND username='admin_rpt')
                WHERE tenant_id=?
                """, tenant, tenant);
        jdbcTemplate.update("""
                INSERT INTO tkt_event_log(tenant_id,ticket_id,event_type,actor_type,created_at)
                VALUES (?,?,'TICKET_RESOLVED','AI','2025-02-01 00:10Z'),
                       (?,?,'TICKET_RESOLVED','AGENT','2025-02-01 00:20Z'),
                       (?,?,'TICKET_REOPENED','CUSTOMER','2025-02-01 00:30Z'),
                       (?,?,'TICKET_RESOLVED','AGENT','2025-02-01 00:50Z')
                """, tenant,one, tenant,two, tenant,two, tenant,two);
        jdbcTemplate.update("""
                INSERT INTO tkt_message(tenant_id,ticket_id,msg_seq,sender_type,visibility,content,created_at)
                VALUES (?, ?, 1,'AI','PUBLIC','答复','2025-02-01 00:02Z'),
                       (?, ?, 1,'AGENT','INTERNAL','备注','2025-02-01 00:01Z'),
                       (?, ?, 2,'AGENT','PUBLIC','答复','2025-02-01 00:06Z'),
                       (?, ?, 3,'AI','PUBLIC','补充','2025-02-01 00:07Z'),
                       (?, ?, 1,'CUSTOMER','PUBLIC','问题','2025-02-01 00:01Z'),
                       (?, ?, 2,'CUSTOMER','PUBLIC','追问','2025-02-01 00:09Z'),
                       (?, ?, 3,'SYSTEM','PUBLIC','提示','2025-02-01 00:10Z')
                """, tenant,one, tenant,two, tenant,two, tenant,two, tenant,open, tenant,open, tenant,open);
        Long agent = jdbcTemplate.queryForObject("SELECT assignee_id FROM tkt_ticket WHERE id=?", Long.class, one);
        String path = "/api/v1/admin/analytics/report?skillGroupId=" + group + "&assigneeId=" + agent;
        mockMvc.perform(get(path + "&detail=finalResolution").header("Authorization", "Bearer " + token)
                        .param("from", "2025-02-01T09:00:00+09:00").param("to", "2025-02-02T09:00:00+09:00"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.firstResponse.averageSeconds").value(240.0))
                .andExpect(jsonPath("$.data.aiFirstCount").value(1))
                .andExpect(jsonPath("$.data.humanFirstCount").value(1))
                .andExpect(jsonPath("$.data.firstResolution.averageSeconds").value(900.0))
                .andExpect(jsonPath("$.data.finalResolution.averageSeconds").value(1800.0))
                .andExpect(jsonPath("$.data.finalResolution.sampleCount").value(2))
                .andExpect(jsonPath("$.data.frt.eligibleCount").value(3))
                .andExpect(jsonPath("$.data.frt.metCount").value(1))
                .andExpect(jsonPath("$.data.ttr.eligibleCount").value(3))
                .andExpect(jsonPath("$.data.ttr.metCount").value(1))
                .andExpect(jsonPath("$.data.resolutionBreakdown.pureAiCount").value(1))
                .andExpect(jsonPath("$.data.resolutionBreakdown.aiAssistedCount").value(1))
                .andExpect(jsonPath("$.data.details.items.length()").value(2))
                .andExpect(jsonPath("$.data.details.items[0].finalResolutionSeconds").value(3000.0))
                .andExpect(jsonPath("$.data.details.items[1].finalResolutionSeconds").value(600.0));
        mockMvc.perform(get("/api/v1/admin/analytics/dashboard").header("Authorization", "Bearer " + token))
                .andExpect(jsonPath("$.data.kpis.slaMetCount").value(2))
                .andExpect(jsonPath("$.data.kpis.slaEligibleCount").value(6))
                .andExpect(jsonPath("$.data.kpis.slaComplianceRate").value(33.33))
                .andExpect(jsonPath("$.data.kpis.aiAutoResolutionRate").value(50.0));
        mockMvc.perform(get(path + "&detail=pending").header("Authorization", "Bearer " + token))
                .andExpect(jsonPath("$.data.details.items.length()").value(1))
                .andExpect(jsonPath("$.data.details.items[0].id").value(open))
                .andExpect(jsonPath("$.data.details.items[0].waitingSince").isNotEmpty());
        // Historical data: final timestamp available, no evidence of first solve or AI-only resolution.
        jdbcTemplate.update("DELETE FROM tkt_event_log WHERE ticket_id=?", one);
        jdbcTemplate.update("UPDATE tkt_ticket SET resolved_at='2025-02-01 00:10Z' WHERE id=?", one);
        mockMvc.perform(get(path + "&detail=firstResolution").header("Authorization", "Bearer " + token))
                .andExpect(jsonPath("$.data.firstResolution.sampleCount").value(1))
                .andExpect(jsonPath("$.data.finalResolution.sampleCount").value(2))
                .andExpect(jsonPath("$.data.resolutionBreakdown.unknownCount").value(1))
                .andExpect(jsonPath("$.data.details.items[0].id").value(two));
        mockMvc.perform(get(path.replace("assigneeId=" + agent, "assigneeId=0")).header("Authorization", "Bearer " + token))
                .andExpect(jsonPath("$.data.totalCreated").value(0))
                .andExpect(jsonPath("$.data.finalResolution.averageSeconds").doesNotExist());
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

    private JsonNode createTicket(String customerToken, String title, String priority) throws Exception {
        MvcResult r = mockMvc.perform(post("/api/v1/portal/tickets")
                        .header("Authorization", "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "title", title, "description", title + " 描述",
                                "category", "GENERAL", "priority", priority, "requestHuman", true
                        ))))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(r.getResponse().getContentAsString()).path("data");
    }
}
