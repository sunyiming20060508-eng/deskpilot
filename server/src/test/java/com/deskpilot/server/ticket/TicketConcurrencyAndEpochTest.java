package com.deskpilot.server.ticket;

import com.deskpilot.server.common.exception.BusinessException;
import com.deskpilot.server.common.exception.ErrorCode;
import com.deskpilot.server.security.Role;
import com.deskpilot.server.security.TenantContext;
import com.deskpilot.server.security.TenantPrincipal;
import com.deskpilot.server.sla.SlaEngineService;
import com.deskpilot.server.ticket.domain.Ticket;
import com.deskpilot.server.ticket.domain.TicketMessage;
import com.deskpilot.server.ticket.mapper.TicketMapper;
import com.deskpilot.server.ticket.service.TicketMessageService;
import com.deskpilot.server.ticket.service.TicketService;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
class TicketConcurrencyAndEpochTest {

    @Autowired
    private TicketService ticketService;

    @Autowired
    private TicketMessageService ticketMessageService;

    @Autowired
    private TicketMapper ticketMapper;

    @Autowired
    private SlaEngineService slaEngineService;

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
    void concurrentClaimWithSameVersionShouldAllowExactlyOneWinner() throws Exception {
        // Create a QUEUED unassigned ticket
        TenantContext.set(new TenantPrincipal(101L, 1L, "yunfan", "customer_lin", "林致远", Role.CUSTOMER));
        Ticket created = ticketService.createPortalTicket(
                "并发抢单压测验证工单",
                "模拟 8 个坐席线程同时抢同一张 QUEUED 工单",
                "API_INTEGRATION",
                "P1",
                false
        );
        createdTicketIds.add(created.getId());
        // Force status=QUEUED, assignee=NULL for clean claim contention test
        jdbcTemplate.update(
                "UPDATE tkt_ticket SET status = 'QUEUED', assignee_id = NULL, owner_mode = 'HUMAN' WHERE id = ?",
                created.getId()
        );
        Ticket target = ticketMapper.findByTenantAndId(1L, created.getId());
        long expectedVersion = target.getVersion();
        long initialEpoch = target.getAssignmentEpoch();
        TenantContext.clear();

        int threads = 8;
        long[] agentIds = {103L, 104L, 105L, 106L};
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger successCount = new AtomicInteger(0);
        AtomicInteger conflictCount = new AtomicInteger(0);
        List<Future<?>> futures = new ArrayList<>();

        for (int i = 0; i < threads; i++) {
            long agentId = agentIds[i % agentIds.length];
            futures.add(pool.submit(() -> {
                TenantContext.set(new TenantPrincipal(agentId, 1L, "yunfan", "agent_" + agentId, "坐席" + agentId, Role.AGENT));
                try {
                    ready.countDown();
                    start.await();
                    ticketService.claimTicket(created.getId(), expectedVersion);
                    successCount.incrementAndGet();
                } catch (BusinessException ex) {
                    if (ex.getErrorCode() == ErrorCode.CONFLICT) {
                        conflictCount.incrementAndGet();
                    } else {
                        throw ex;
                    }
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                } finally {
                    TenantContext.clear();
                }
            }));
        }

        ready.await();
        start.countDown();
        for (Future<?> f : futures) {
            f.get();
        }
        pool.shutdown();

        assertThat(successCount.get()).isEqualTo(1);
        assertThat(conflictCount.get()).isEqualTo(threads - 1);

        Ticket after = ticketMapper.findByTenantAndId(1L, created.getId());
        assertThat(after.getAssigneeId()).isNotNull();
        assertThat(after.getStatus()).isEqualTo("IN_PROGRESS");
        assertThat(after.getOwnerMode()).isEqualTo("HUMAN");
        assertThat(after.getAssignmentEpoch()).isEqualTo(initialEpoch + 1);
        assertThat(after.getVersion()).isEqualTo(expectedVersion + 1);
    }

    @Test
    void lateAiReplyAfterHumanTakeoverShouldDowngradeToCopilotDraftAndIncrementCounter() {
        TenantContext.set(new TenantPrincipal(101L, 1L, "yunfan", "customer_lin", "林致远", Role.CUSTOMER));
        Ticket created = ticketService.createPortalTicket(
                "AI 与人工接管 Epoch 竞态防撞车验证",
                "测试 AI 推理期间被人工接管后的降级守卫",
                "API_INTEGRATION",
                "P2",
                false
        );
        createdTicketIds.add(created.getId());
        assertThat(created.getOwnerMode()).isEqualTo("AI_AUTO");
        assertThat(created.getAssignmentEpoch()).isEqualTo(1L);

        // Agent takes over the AI ticket -> epoch becomes 2, owner_mode becomes HUMAN
        TenantContext.set(new TenantPrincipal(103L, 1L, "yunfan", "agent_chen", "陈思源", Role.AGENT));
        Ticket takenOver = ticketService.takeoverTicket(created.getId());
        assertThat(takenOver.getOwnerMode()).isEqualTo("HUMAN");
        assertThat(takenOver.getAssignmentEpoch()).isEqualTo(2L);
        TenantContext.clear();

        double beforeCount = meterRegistry.counter("deskpilot_ai_race_dropped_total").count();

        // Late AI callback arrives with stale expectedEpoch = 1
        TicketMessage saved = ticketMessageService.appendAiReplyWithEpochGuard(
                1L, created.getId(), 1L, 1L, "这是一条迟到的 AI 自动回复草稿", "[{\"docCode\":\"YF-API-001\"}]"
        );

        assertThat(saved.getVisibility()).isEqualTo("COPILOT_DRAFT");
        assertThat(saved.getSenderType()).isEqualTo("AI");
        double afterCount = meterRegistry.counter("deskpilot_ai_race_dropped_total").count();
        assertThat(afterCount).isEqualTo(beforeCount + 1.0);

        // Customer MUST NOT see the downgraded COPILOT_DRAFT
        TenantContext.set(new TenantPrincipal(101L, 1L, "yunfan", "customer_lin", "林致远", Role.CUSTOMER));
        List<TicketMessage> publicMsgs = ticketMessageService.listCustomerMessages(created.getId(), 0);
        assertThat(publicMsgs).noneMatch(m -> "COPILOT_DRAFT".equals(m.getVisibility()));
    }

    @Test
    void concurrentTicketCreationShouldNeverExceedRemainingAgentCapacity() throws Exception {
        // Prepare isolated group members for skill_group 203 (YF_API_TECH):
        // Save original status/capacity and restore in finally
        List<java.util.Map<String, Object>> originalAgents = jdbcTemplate.queryForList("""
                SELECT u.id, u.agent_status, u.agent_seen_at, u.max_concurrent_tickets
                FROM sys_user u
                JOIN sys_group_member gm ON gm.user_id = u.id AND gm.tenant_id = u.tenant_id
                WHERE gm.tenant_id = 1 AND gm.skill_group_id = 203
                ORDER BY u.id ASC
                """);
        assertThat(originalAgents).isNotEmpty();

        Long soleOnlineAgentId = ((Number) originalAgents.get(0).get("id")).longValue();
        int currentActive = ticketMapper.countActiveWorkloadForAgent(1L, soleOnlineAgentId);

        try {
            // Set all group 203 agents to BUSY except soleOnlineAgentId with exactly 1 remaining slot
            for (var row : originalAgents) {
                long uid = ((Number) row.get("id")).longValue();
                if (uid == soleOnlineAgentId) {
                    jdbcTemplate.update(
                            "UPDATE sys_user SET agent_status = 'ONLINE', agent_seen_at = NOW(), max_concurrent_tickets = ? WHERE id = ?",
                            currentActive + 1, uid
                    );
                } else {
                    jdbcTemplate.update("UPDATE sys_user SET agent_status = 'BUSY' WHERE id = ?", uid);
                }
            }

            int threads = 8;
            ExecutorService pool = Executors.newFixedThreadPool(threads);
            CountDownLatch ready = new CountDownLatch(threads);
            CountDownLatch start = new CountDownLatch(1);
            List<Future<Ticket>> futures = new ArrayList<>();

            for (int i = 0; i < threads; i++) {
                final int idx = i;
                futures.add(pool.submit(() -> {
                    TenantContext.set(new TenantPrincipal(101L, 1L, "yunfan", "customer_lin", "林致远", Role.CUSTOMER));
                    try {
                        ready.countDown();
                        start.await();
                        return ticketService.createPortalTicket(
                                "A04 并发容量测试-" + idx,
                                "验证 Webhook 并发分配不超容量 #" + idx,
                                "API_INTEGRATION",
                                "P1",
                                true
                        );
                    } finally {
                        TenantContext.clear();
                    }
                }));
            }

            ready.await();
            start.countDown();

            int assigned = 0;
            int queued = 0;
            for (Future<Ticket> f : futures) {
                Ticket t = f.get();
                createdTicketIds.add(t.getId());
                if (t.getAssigneeId() != null) {
                    assertThat(t.getAssigneeId()).isEqualTo(soleOnlineAgentId);
                    assertThat(t.getStatus()).isEqualTo("IN_PROGRESS");
                    assigned++;
                } else {
                    assertThat(t.getStatus()).isEqualTo("QUEUED");
                    queued++;
                }
            }
            pool.shutdown();

            assertThat(assigned).isEqualTo(1);
            assertThat(queued).isEqualTo(threads - 1);
            assertThat(ticketMapper.countActiveWorkloadForAgent(1L, soleOnlineAgentId))
                    .isEqualTo(currentActive + 1);
        } finally {
            for (var row : originalAgents) {
                jdbcTemplate.update(
                        "UPDATE sys_user SET agent_status = ?, agent_seen_at = ?, max_concurrent_tickets = ? WHERE id = ?",
                        row.get("agent_status"), row.get("agent_seen_at"),
                        row.get("max_concurrent_tickets"),
                        ((Number) row.get("id")).longValue()
                );
            }
        }
    }
}
