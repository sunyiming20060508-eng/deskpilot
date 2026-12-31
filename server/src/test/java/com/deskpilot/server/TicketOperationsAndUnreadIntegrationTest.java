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
class TicketOperationsAndUnreadIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private TenantBootstrapService bootstrapService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void d04d05_onlineAutoDispatchBatchTransferUnreadAndPendingReplyFilters() throws Exception {
        String tenantCode = "opsflow_" + (System.currentTimeMillis() % 100000);
        Long tenantId = null;
        try {
            var boot = bootstrapService.bootstrapTenant(new TenantBootstrapService.BootstrapCommand(
                    tenantCode, "协作流测试租户", "SaaS", "D04/D05 集成验收", "OPS",
                    "admin_ops", "admin@" + tenantCode + ".com", "管理员", "AdminPass123!"
            ));
            tenantId = boot.tenantId();
            Long defaultGroupId = boot.defaultSkillGroupId();
            String adminToken = login(tenantCode, "admin_ops", "AdminPass123!");

            long customerId = createUser(adminToken, "cust_ops", "cust@" + tenantCode + ".com", "客户", "CUSTOMER", "CustPass123!", 0);
            long agentAId = createUser(adminToken, "agent_a", "agenta@" + tenantCode + ".com", "坐席A", "AGENT", "AgentPass123!", 2);
            long agentBId = createUser(adminToken, "agent_b", "agentb@" + tenantCode + ".com", "坐席B", "AGENT", "AgentPass123!", 4);
            long supId = createUser(adminToken, "sup_ops", "sup@" + tenantCode + ".com", "主管", "SUPERVISOR", "SupPass123!", 4);
            assertThat(customerId).isPositive();
            assertThat(supId).isPositive();

            addMember(adminToken, defaultGroupId, agentAId, 10);
            addMember(adminToken, defaultGroupId, agentBId, 10);
            mockMvc.perform(put("/api/v1/admin/service-categories")
                            .header("Authorization", "Bearer " + adminToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "categoryCode", "GENERAL", "name", "综合咨询", "sortOrder", 10, "active", true
                            ))))
                    .andExpect(status().isOk());

            String custToken = login(tenantCode, "cust_ops", "CustPass123!");
            String agentAToken = login(tenantCode, "agent_a", "AgentPass123!");
            String supToken = login(tenantCode, "sup_ops", "SupPass123!");

            // 将初始化管理员置为 OFFLINE，模拟全组无在线坐席
            mockMvc.perform(patch("/api/v1/agent/status")
                            .header("Authorization", "Bearer " + adminToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of("status", "OFFLINE"))))
                    .andExpect(status().isOk());

            jdbcTemplate.update("UPDATE sys_user SET agent_status='ONLINE', agent_seen_at=NOW()-interval '91 seconds' WHERE id=?", agentAId);
            mockMvc.perform(post("/api/v1/agent/heartbeat").header("Authorization", "Bearer " + adminToken))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.agentStatus").value("OFFLINE"));

            // D04: 坐席均为 OFFLINE，建 3 单（P2、P0、P1）全部进入 QUEUED
            JsonNode tLow = createTicket(custToken, "普通咨询", "P2", "GENERAL");
            JsonNode tUrgent = createTicket(custToken, "生产故障", "P0", "GENERAL");
            JsonNode tHigh = createTicket(custToken, "核心异常", "P1", "GENERAL");
            assertThat(tLow.path("status").asText()).isEqualTo("QUEUED");
            assertThat(tUrgent.path("status").asText()).isEqualTo("QUEUED");
            assertThat(tHigh.path("status").asText()).isEqualTo("QUEUED");

            // D05: GROUP_UNASSIGNED 应返回 3 条组内待接工单
            mockMvc.perform(get("/api/v1/agent/tickets?tab=GROUP_UNASSIGNED")
                            .header("Authorization", "Bearer " + agentAToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.total").value(3));

            for (String manual : List.of("BUSY", "AWAY")) {
                mockMvc.perform(patch("/api/v1/agent/status").header("Authorization", "Bearer " + adminToken)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(Map.of("status", manual))))
                        .andExpect(status().isOk());
                jdbcTemplate.update("UPDATE sys_user SET agent_seen_at=NULL WHERE tenant_id=? AND role='ADMIN'", tenantId);
                mockMvc.perform(post("/api/v1/agent/heartbeat").header("Authorization", "Bearer " + adminToken))
                        .andExpect(status().isOk()).andExpect(jsonPath("$.data.agentStatus").value(manual))
                        .andExpect(jsonPath("$.data.dispatched").value(0));
            }

            // D04: 恢复心跳只补派一次，另一标签页续期不重复处理。
            for (int expected : new int[]{2, 0}) {
                mockMvc.perform(post("/api/v1/agent/heartbeat").header("Authorization", "Bearer " + agentAToken))
                        .andExpect(status().isOk()).andExpect(jsonPath("$.data.dispatched").value(expected));
            }

            // D04: 坐席A（容量=2）切为 ONLINE -> 应优先自动补派 P0 和 P1，P2 继续留在 QUEUED
            mockMvc.perform(patch("/api/v1/agent/status")
                            .header("Authorization", "Bearer " + agentAToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of("status", "ONLINE"))))
                    .andExpect(status().isOk());

            long urgentId = tUrgent.path("id").asLong();
            long highId = tHigh.path("id").asLong();
            long lowId = tLow.path("id").asLong();

            mockMvc.perform(get("/api/v1/agent/tickets/" + urgentId)
                            .header("Authorization", "Bearer " + agentAToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.ticket.status").value("IN_PROGRESS"))
                    .andExpect(jsonPath("$.data.ticket.assigneeId").value(agentAId));

            mockMvc.perform(get("/api/v1/agent/tickets/" + highId)
                            .header("Authorization", "Bearer " + agentAToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.ticket.status").value("IN_PROGRESS"))
                    .andExpect(jsonPath("$.data.ticket.assigneeId").value(agentAId));

            mockMvc.perform(get("/api/v1/agent/tickets/" + lowId)
                            .header("Authorization", "Bearer " + agentAToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.ticket.status").value("QUEUED"));

            // D05: 客户发追问，坐席A在 PENDING_REPLY 中能看到，且有未读计数；回复公开消息后不再处于待回复；内部备注不增加客户未读
            mockMvc.perform(post("/api/v1/portal/tickets/" + urgentId + "/messages")
                            .header("Authorization", "Bearer " + custToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of("content", "请问有进展吗？"))))
                    .andExpect(status().isOk());

            mockMvc.perform(get("/api/v1/agent/tickets?tab=PENDING_REPLY")
                            .header("Authorization", "Bearer " + agentAToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.total").value(2));

            mockMvc.perform(get("/api/v1/agent/tickets/unread-counts?ticketIds=" + urgentId)
                            .header("Authorization", "Bearer " + agentAToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data['" + urgentId + "']").value(2));

            // A delayed acknowledgement must not consume the later customer follow-up.
            mockMvc.perform(post("/api/v1/agent/tickets/" + urgentId + "/read")
                            .header("Authorization", "Bearer " + agentAToken)
                            .contentType(MediaType.APPLICATION_JSON).content("{\"lastReadMessageSeq\":1}"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.lastReadMessageSeq").value(1));
            mockMvc.perform(get("/api/v1/agent/tickets/unread-counts?ticketIds=" + urgentId)
                            .header("Authorization", "Bearer " + agentAToken))
                    .andExpect(jsonPath("$.data['" + urgentId + "']").value(1));

            jdbcTemplate.update("UPDATE tkt_ticket SET ttr_warned=true, resolve_due_at=NOW()+interval '5 minutes' WHERE id=?", urgentId);
            jdbcTemplate.update("UPDATE tkt_ticket SET ttr_warned=true, ttr_breached=true WHERE id=?", highId);
            mockMvc.perform(get("/api/v1/agent/tickets?tab=DUE_SOON")
                            .header("Authorization", "Bearer " + agentAToken))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(1))
                    .andExpect(jsonPath("$.data.items[0].id").value(urgentId));

            // Even an oversized cursor cannot consume a future reply.
            mockMvc.perform(post("/api/v1/portal/tickets/" + urgentId + "/read")
                            .header("Authorization", "Bearer " + custToken)
                            .contentType(MediaType.APPLICATION_JSON).content("{\"lastReadMessageSeq\":99999}"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.lastReadMessageSeq").value(2));

            // 坐席标记已读 -> 未读归 0
            mockMvc.perform(post("/api/v1/agent/tickets/" + urgentId + "/read")
                            .header("Authorization", "Bearer " + agentAToken))
                    .andExpect(status().isOk());
            mockMvc.perform(get("/api/v1/agent/tickets/unread-counts?ticketIds=" + urgentId)
                            .header("Authorization", "Bearer " + agentAToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data['" + urgentId + "']").value(0));

            String agentBToken = login(tenantCode, "agent_b", "AgentPass123!");
            mockMvc.perform(get("/api/v1/agent/tickets/unread-counts?ticketIds=" + urgentId)
                            .header("Authorization", "Bearer " + agentBToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data['" + urgentId + "']").value(2));

            // 坐席发 1 条内部备注 + 1 条公开回复 -> 客户未读应为 1（内部备注绝不计入）
            mockMvc.perform(post("/api/v1/agent/tickets/" + urgentId + "/messages")
                            .header("Authorization", "Bearer " + agentAToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "visibility", "INTERNAL_NOTE", "content", "仅内部排查记录"
                            ))))
                    .andExpect(status().isOk());
            mockMvc.perform(post("/api/v1/agent/tickets/" + urgentId + "/messages")
                            .header("Authorization", "Bearer " + agentAToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "visibility", "PUBLIC", "content", "正在为您加急处理"
                            ))))
                    .andExpect(status().isOk());

            mockMvc.perform(get("/api/v1/portal/tickets/unread-counts?ticketIds=" + urgentId)
                            .header("Authorization", "Bearer " + custToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data['" + urgentId + "']").value(1));

            // 回复后 urgentId 离开 PENDING_REPLY，仅剩 highId
            mockMvc.perform(get("/api/v1/agent/tickets?tab=PENDING_REPLY")
                            .header("Authorization", "Bearer " + agentAToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.total").value(1));

            // D04: 先将 highId 解决并关闭，再由主管批量交接 [urgentId, highId] 给 agentB 并写内部交接备注
            mockMvc.perform(post("/api/v1/agent/tickets/" + highId + "/resolve")
                            .header("Authorization", "Bearer " + supToken))
                    .andExpect(status().isOk());
            mockMvc.perform(post("/api/v1/agent/tickets/" + highId + "/close")
                            .header("Authorization", "Bearer " + supToken))
                    .andExpect(status().isOk());

            // 普通坐席无权批量交接
            mockMvc.perform(post("/api/v1/agent/tickets/batch-transfer")
                            .header("Authorization", "Bearer " + agentAToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "ticketIds", List.of(urgentId), "targetAssigneeId", agentBId
                            ))))
                    .andExpect(status().isForbidden());

            String handover = "/api/v1/agent/tickets?tab=HANDOVER&handoverFrom=" + agentAId;
            mockMvc.perform(get(handover).header("Authorization", "Bearer " + agentAToken))
                    .andExpect(status().isForbidden());
            mockMvc.perform(get(handover).header("Authorization", "Bearer " + adminToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.items[*].id").value(org.hamcrest.Matchers.hasItem((int) urgentId)))
                    .andExpect(jsonPath("$.data.items[*].id").value(org.hamcrest.Matchers.not(org.hamcrest.Matchers.hasItem((int) highId))));

            // 主管批量交接：urgentId 成功，已关闭的 highId 跳过不中断整体
            mockMvc.perform(post("/api/v1/agent/tickets/batch-transfer")
                            .header("Authorization", "Bearer " + supToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "ticketIds", List.of(urgentId, highId), "expectedAssigneeId", agentAId,
                                    "targetAssigneeId", agentBId,
                                    "reason", "班次交接",
                                    "handoverNote", "内部交接：已定位为数据库连接池问题"
                            ))))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.succeededCount").value(1))
                    .andExpect(jsonPath("$.data.failedCount").value(1));

            mockMvc.perform(post("/api/v1/agent/tickets/batch-transfer")
                            .header("Authorization", "Bearer " + adminToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "ticketIds", List.of(urgentId), "expectedAssigneeId", agentAId,
                                    "targetAssigneeId", agentAId))))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.failedCount").value(1))
                    .andExpect(jsonPath("$.data.results[0].error").isNotEmpty());
            assertThat(jdbcTemplate.queryForObject("""
                    SELECT payload_json->>'previousAssigneeId' FROM tkt_event_log
                    WHERE tenant_id = ? AND ticket_id = ? AND event_type = 'TICKET_TRANSFERRED'
                    """, String.class, tenantId, urgentId)).isEqualTo(String.valueOf(agentAId));

            // 确认 urgentId 已转给 agentB，且内部交接备注对客户不可见
            mockMvc.perform(get("/api/v1/agent/tickets/" + urgentId)
                            .header("Authorization", "Bearer " + supToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.ticket.assigneeId").value(agentBId));

            MvcResult agentMsgs = mockMvc.perform(get("/api/v1/agent/tickets/" + urgentId + "/messages")
                            .header("Authorization", "Bearer " + agentBToken))
                    .andExpect(status().isOk()).andReturn();
            assertThat(objectMapper.readTree(agentMsgs.getResponse().getContentAsByteArray()).toString())
                    .contains("内部交接：已定位为数据库连接池问题");

            MvcResult custMsgs = mockMvc.perform(get("/api/v1/portal/tickets/" + urgentId + "/messages")
                            .header("Authorization", "Bearer " + custToken))
                    .andExpect(status().isOk())
                    .andReturn();
            assertThat(objectMapper.readTree(custMsgs.getResponse().getContentAsByteArray()).toString()).doesNotContain("内部交接");
        } finally {
            if (tenantId != null) {
                jdbcTemplate.update("DELETE FROM tkt_user_read_state WHERE tenant_id = ?", tenantId);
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
    void r04_transferEnforcesGroupMembershipAndCapacityAndAutoDispatchesOnSlotRelease() throws Exception {
        String tenantCode = "r04_" + (System.currentTimeMillis() % 100000);
        Long tenantId = null;
        try {
            var boot = bootstrapService.bootstrapTenant(new TenantBootstrapService.BootstrapCommand(
                    tenantCode, "R04 容量与补派租户", "SaaS", "R04 回归测试", "R04",
                    "admin_r04", "admin@" + tenantCode + ".com", "管理员", "AdminPass123!"
            ));
            tenantId = boot.tenantId();
            Long group1Id = boot.defaultSkillGroupId();
            String adminToken = login(tenantCode, "admin_r04", "AdminPass123!");

            // 管理员置离线避免干扰
            mockMvc.perform(patch("/api/v1/agent/status")
                            .header("Authorization", "Bearer " + adminToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of("status", "OFFLINE"))))
                    .andExpect(status().isOk());

            long custId = createUser(adminToken, "cust_r04", "cust@" + tenantCode + ".com", "客户", "CUSTOMER", "CustPass123!", 0);
            long agentCap1Id = createUser(adminToken, "agent_cap1", "cap1@" + tenantCode + ".com", "单名额坐席", "AGENT", "AgentPass123!", 1);
            long agentPeerId = createUser(adminToken, "agent_peer", "peer@" + tenantCode + ".com", "同组同伴", "AGENT", "AgentPass123!", 2);
            assertThat(custId).isPositive();

            // 创建组2（维修组），仅把 agentCap1 加入组2；agentPeer 加入组1和组2
            MvcResult grpRes = mockMvc.perform(post("/api/v1/admin/skill-groups")
                            .header("Authorization", "Bearer " + adminToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "groupCode", "GRP_REPAIR", "name", "维修组2", "tier", 1
                            ))))
                    .andExpect(status().isOk())
                    .andReturn();
            long group2Id = objectMapper.readTree(grpRes.getResponse().getContentAsString()).path("data").path("id").asLong();

            addMember(adminToken, group2Id, agentCap1Id, 10);
            addMember(adminToken, group1Id, agentPeerId, 10);
            addMember(adminToken, group2Id, agentPeerId, 10);

            // 配置分类与路由
            mockMvc.perform(put("/api/v1/admin/service-categories")
                            .header("Authorization", "Bearer " + adminToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "categoryCode", "GENERAL", "name", "综合咨询", "sortOrder", 10, "active", true
                            ))))
                    .andExpect(status().isOk());
            mockMvc.perform(put("/api/v1/admin/service-categories")
                            .header("Authorization", "Bearer " + adminToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "categoryCode", "REPAIR", "name", "设备报修", "sortOrder", 20, "active", true
                            ))))
                    .andExpect(status().isOk());
            mockMvc.perform(post("/api/v1/admin/routing-rules")
                            .header("Authorization", "Bearer " + adminToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "name", "维修路由", "category", "REPAIR", "keywords", List.of("维修"),
                                    "targetSkillGroupId", group2Id, "defaultPriority", "P2",
                                    "autoAiEnabled", false, "ruleOrder", 10
                            ))))
                    .andExpect(status().isOk());

            String custToken = login(tenantCode, "cust_r04", "CustPass123!");
            String agentCap1Token = login(tenantCode, "agent_cap1", "AgentPass123!");

            // 离线时创建组1工单 t1，以及组2维修单 t4、t5
            JsonNode t1 = createTicket(custToken, "组1普通单", "P2", "GENERAL");
            JsonNode t4 = createTicket(custToken, "维修单4", "P1", "REPAIR");
            JsonNode t5 = createTicket(custToken, "维修单5", "P2", "REPAIR");
            long t1Id = t1.path("id").asLong();
            long t4Id = t4.path("id").asLong();
            long t5Id = t5.path("id").asLong();
            assertThat(t4.path("status").asText()).isEqualTo("QUEUED");
            assertThat(t5.path("status").asText()).isEqualTo("QUEUED");

            // 1. 非组员但有空位：agentCap1 不属于组1 -> 转派 t1 给 (group1Id, agentCap1Id) 必须 400 失败且保留原状态
            mockMvc.perform(post("/api/v1/agent/tickets/" + t1Id + "/transfer")
                            .header("Authorization", "Bearer " + adminToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "targetSkillGroupId", group1Id,
                                    "targetAssigneeId", agentCap1Id,
                                    "reason", "测试非组员转派"
                            ))))
                    .andExpect(status().isBadRequest());

            // agentCap1 上线 -> t4 自动派出，t5 排队
            mockMvc.perform(patch("/api/v1/agent/status")
                            .header("Authorization", "Bearer " + agentCap1Token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of("status", "ONLINE"))))
                    .andExpect(status().isOk());

            mockMvc.perform(get("/api/v1/agent/tickets/" + t4Id).header("Authorization", "Bearer " + adminToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.ticket.status").value("IN_PROGRESS"))
                    .andExpect(jsonPath("$.data.ticket.assigneeId").value(agentCap1Id));
            mockMvc.perform(get("/api/v1/agent/tickets/" + t5Id).header("Authorization", "Bearer " + adminToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.ticket.status").value("QUEUED"));

            // R06b: bootstrap exposes the same full capacity and group membership as the write path.
            var preview = mockMvc.perform(get("/api/v1/agent/workspace/bootstrap")
                            .header("Authorization", "Bearer " + adminToken))
                    .andExpect(status().isOk()).andReturn();
            var members = objectMapper.readTree(preview.getResponse().getContentAsByteArray())
                    .at("/data/staffMembers").findValues("id");
            assertThat(members.stream().map(JsonNode::asLong).toList())
                    .doesNotHaveDuplicates().contains(agentCap1Id, agentPeerId).doesNotContain(custId);
            var staff = objectMapper.readTree(preview.getResponse().getContentAsByteArray()).at("/data/staffMembers");
            for (JsonNode member : staff) {
                if (member.path("id").asLong() == agentCap1Id) {
                    assertThat(member.required("skillGroupIds").toString()).isEqualTo("[" + group2Id + "]");
                    assertThat(member.required("availableCapacity").asInt()).isZero();
                    assertThat(member.required("maxConcurrentTickets").asInt()).isOne();
                } else if (member.path("id").asLong() == agentPeerId) {
                    assertThat(member.required("skillGroupIds").toString()).isEqualTo("[" + group1Id + "," + group2Id + "]");
                }
            }

            // 2. 组员已满载（1/1）：将 t5 指定转派给 (group2Id, agentCap1Id) 必须 409 失败且保留 QUEUED
            mockMvc.perform(post("/api/v1/agent/tickets/" + t5Id + "/transfer")
                            .header("Authorization", "Bearer " + adminToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "targetSkillGroupId", group2Id,
                                    "targetAssigneeId", agentCap1Id,
                                    "reason", "测试满载转派"
                            ))))
                    .andExpect(status().isConflict());

            // 3. 解决 t4 释放名额后，无需重新上线，t5 自动补派给 agentCap1
            mockMvc.perform(post("/api/v1/agent/tickets/" + t4Id + "/resolve")
                            .header("Authorization", "Bearer " + agentCap1Token))
                    .andExpect(status().isOk());

            mockMvc.perform(get("/api/v1/agent/tickets/" + t5Id).header("Authorization", "Bearer " + adminToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.ticket.status").value("IN_PROGRESS"))
                    .andExpect(jsonPath("$.data.ticket.assigneeId").value(agentCap1Id));

            // 4. 再建一张维修单 t6（排队），把 t5 转给空闲组员 agentPeer -> 释放 agentCap1 名额 -> t6 自动补派给 agentCap1
            JsonNode t6 = createTicket(custToken, "维修单6", "P0", "REPAIR");
            long t6Id = t6.path("id").asLong();
            assertThat(t6.path("status").asText()).isEqualTo("QUEUED");

            mockMvc.perform(post("/api/v1/agent/tickets/" + t5Id + "/transfer")
                            .header("Authorization", "Bearer " + adminToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "targetSkillGroupId", group2Id,
                                    "targetAssigneeId", agentPeerId,
                                    "reason", "转给空闲同组坐席"
                            ))))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.assigneeId").value(agentPeerId));

            mockMvc.perform(get("/api/v1/agent/tickets/" + t6Id).header("Authorization", "Bearer " + adminToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.ticket.status").value("IN_PROGRESS"))
                    .andExpect(jsonPath("$.data.ticket.assigneeId").value(agentCap1Id));

            // 5. 批量交接两张单给仅剩 1 个名额的 agentPeer（已在办 t5，总容量 2）-> 仅成功 1 单，另 1 单因容量满失败不超配
            JsonNode t7 = createTicket(custToken, "组1单7", "P2", "GENERAL");
            long t7Id = t7.path("id").asLong();
            mockMvc.perform(post("/api/v1/agent/tickets/batch-transfer")
                            .header("Authorization", "Bearer " + adminToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "ticketIds", List.of(t1Id, t7Id),
                                    "targetSkillGroupId", group1Id,
                                    "targetAssigneeId", agentPeerId,
                                    "reason", "批量容量上限测试"
                            ))))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.succeededCount").value(1))
                    .andExpect(jsonPath("$.data.failedCount").value(1));
        } finally {
            if (tenantId != null) {
                jdbcTemplate.update("DELETE FROM tkt_user_read_state WHERE tenant_id = ?", tenantId);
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

    private void addMember(String token, long groupId, long userId, int weight) throws Exception {
        mockMvc.perform(put("/api/v1/admin/skill-groups/" + groupId + "/members/" + userId)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("priorityWeight", weight))))
                .andExpect(status().isOk());
    }

    private JsonNode createTicket(String customerToken, String title, String priority, String category) throws Exception {
        MvcResult r = mockMvc.perform(post("/api/v1/portal/tickets")
                        .header("Authorization", "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "title", title, "description", title + " 详细描述",
                                "category", category, "priority", priority, "requestHuman", true
                        ))))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(r.getResponse().getContentAsString()).path("data");
    }
}
