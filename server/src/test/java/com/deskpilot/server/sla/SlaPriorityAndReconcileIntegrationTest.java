package com.deskpilot.server.sla;

import com.deskpilot.server.security.Role;
import com.deskpilot.server.security.TenantContext;
import com.deskpilot.server.security.TenantPrincipal;
import com.deskpilot.server.ticket.domain.Ticket;
import com.deskpilot.server.ticket.mapper.TicketMapper;
import com.deskpilot.server.ticket.service.TicketMessageService;
import com.deskpilot.server.ticket.service.TicketService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
class SlaPriorityAndReconcileIntegrationTest {

    @Autowired
    private TicketService ticketService;

    @Autowired
    private TicketMessageService ticketMessageService;

    @Autowired
    private SlaEngineService slaEngineService;

    @Autowired
    private TicketMapper ticketMapper;

    @Autowired
    private StringRedisTemplate redisTemplate;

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
    void priorityChangeShouldRecalculateSlaAndGuardAgainstStaleRedisBreach() {
        TenantContext.set(new TenantPrincipal(101L, 1L, "yunfan", "customer_lin", "林致远", Role.CUSTOMER));
        Ticket created = ticketService.createPortalTicket(
                "A06 优先级联动 SLA 测试",
                "验证 P2 -> P0 -> P2 与首响后改级",
                "API_INTEGRATION",
                "P2",
                true
        );
        createdTicketIds.add(created.getId());
        OffsetDateTime p2FrtDue = created.getFirstResponseDueAt();
        OffsetDateTime p2TtrDue = created.getResolveDueAt();

        // 1. Tag-only update must NOT change SLA due timestamps
        TenantContext.set(new TenantPrincipal(103L, 1L, "yunfan", "agent_chen", "陈思源", Role.AGENT));
        Ticket afterTagOnly = ticketService.updateTicketMeta(created.getId(), null, List.of("vip"));
        assertThat(afterTagOnly.getFirstResponseDueAt().toInstant()).isEqualTo(p2FrtDue.toInstant());
        assertThat(afterTagOnly.getResolveDueAt().toInstant()).isEqualTo(p2TtrDue.toInstant());

        // 2. P2 -> P0 shortens both FRT and TTR based on created_at
        Ticket afterP0 = ticketService.updateTicketMeta(created.getId(), "P0", null);
        assertThat(afterP0.getPriority()).isEqualTo("P0");
        assertThat(afterP0.getFirstResponseDueAt()).isBefore(p2FrtDue);
        assertThat(afterP0.getResolveDueAt()).isBefore(p2TtrDue);
        OffsetDateTime p0FrtDue = afterP0.getFirstResponseDueAt();

        // 3. P0 -> P2 restores longer due time; stale Redis score at old P0 due must NOT breach/escalate
        Ticket backToP2 = ticketService.updateTicketMeta(created.getId(), "P2", null);
        assertThat(backToP2.getPriority()).isEqualTo("P2");
        assertThat(backToP2.getFirstResponseDueAt()).isAfter(p0FrtDue);

        String frtMember = SlaEngineService.buildMember(1L, created.getId(), "FRT");
        redisTemplate.opsForZSet().add(SlaEngineService.BREACH_ZSET_KEY, frtMember, p0FrtDue.toEpochSecond());
        slaEngineService.scanDueSlaEvents(p0FrtDue.toInstant().plusSeconds(10));

        Ticket afterStaleScan = ticketMapper.findByTenantAndId(1L, created.getId());
        assertThat(afterStaleScan.getSlaBreached()).isFalse();
        assertThat(afterStaleScan.getSlaEscalated()).isFalse();

        // 4. First response completed -> priority change must keep firstResponseDueAt untouched and only recalculate resolveDueAt
        ticketMessageService.sendAgentMessage(created.getId(), "PUBLIC", "已响应客户问题", false);
        Ticket afterFirstReply = ticketMapper.findByTenantAndId(1L, created.getId());
        OffsetDateTime frtDueBeforeChange = afterFirstReply.getFirstResponseDueAt();
        OffsetDateTime ttrDueBeforeChange = afterFirstReply.getResolveDueAt();

        Ticket afterP0PostFrt = ticketService.updateTicketMeta(created.getId(), "P0", null);
        assertThat(afterP0PostFrt.getFirstResponseDueAt().toInstant()).isEqualTo(frtDueBeforeChange.toInstant());
        assertThat(afterP0PostFrt.getResolveDueAt()).isBefore(ttrDueBeforeChange);
    }

    @Test
    void cursorReconcileShouldWarnTicket201EvenWhenFirst200AreNotDueAndOnlyOnce() {
        OffsetDateTime now = OffsetDateTime.now();
        OffsetDateTime farFuture = now.plusDays(7);

        // Insert 200 active tickets whose SLA is far in the future
        for (int i = 0; i < 200; i++) {
            Long id = jdbcTemplate.queryForObject("""
                    INSERT INTO tkt_ticket (
                        tenant_id, ticket_no, title, description, category, status, priority,
                        owner_mode, assignment_epoch, version, customer_id, tags_json,
                        first_response_due_at, resolve_due_at,
                        sla_warned, sla_breached, sla_escalated,
                        frt_warned, frt_breached, ttr_warned, ttr_breached,
                        last_message_at, created_at, updated_at
                    ) VALUES (
                        1, ?, 'A06 未到期占位单', 'desc', 'API_INTEGRATION', 'IN_PROGRESS', 'P2',
                        'HUMAN', 1, 0, 101, '[]'::jsonb,
                        ?, ?,
                        FALSE, FALSE, FALSE,
                        FALSE, FALSE, FALSE, FALSE,
                        NOW(), NOW(), NOW()
                    ) RETURNING id
                    """, Long.class, "A06-PAD-" + System.nanoTime() + "-" + i, farFuture, farFuture);
            createdTicketIds.add(id);
        }

        // Insert ticket #201 whose FRT is in warn window (created 55 min ago, due in 5 min -> >80% elapsed)
        OffsetDateTime created55mAgo = now.minusMinutes(55);
        OffsetDateTime dueIn5m = now.plusMinutes(5);
        Long ticket201Id = jdbcTemplate.queryForObject("""
                INSERT INTO tkt_ticket (
                    tenant_id, ticket_no, title, description, category, status, priority,
                    owner_mode, assignment_epoch, version, customer_id, tags_json,
                    first_response_due_at, resolve_due_at,
                    sla_warned, sla_breached, sla_escalated,
                    frt_warned, frt_breached, ttr_warned, ttr_breached,
                    last_message_at, created_at, updated_at
                ) VALUES (
                    1, ?, 'A06 第201单到期预警', 'desc', 'API_INTEGRATION', 'IN_PROGRESS', 'P2',
                    'HUMAN', 1, 0, 101, '[]'::jsonb,
                    ?, ?,
                    FALSE, FALSE, FALSE,
                    FALSE, FALSE, FALSE, FALSE,
                    NOW(), ?, NOW()
                ) RETURNING id
                """, Long.class, "A06-201-" + System.nanoTime(), dueIn5m, farFuture, created55mAgo);
        createdTicketIds.add(ticket201Id);

        // Redis has NO ZSet entries for ticket 201 (simulating Redis index loss)
        slaEngineService.clearAll(1L, ticket201Id);

        int firstPass = slaEngineService.reconcileSlaFromDatabase(now);
        assertThat(firstPass).isGreaterThanOrEqualTo(1);

        Ticket afterFirst = ticketMapper.findByTenantAndId(1L, ticket201Id);
        assertThat(afterFirst.getSlaWarned()).isTrue();
        assertThat(afterFirst.getFrtWarned()).isTrue();
        assertThat(afterFirst.getTtrWarned()).isFalse();

        Integer warnEventCount1 = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM tkt_event_log WHERE ticket_id = ? AND event_type = 'SLA_WARNED'",
                Integer.class, ticket201Id
        );
        assertThat(warnEventCount1).isEqualTo(1);

        // Second scan must be idempotent (no duplicate warn event)
        slaEngineService.reconcileSlaFromDatabase(now);
        Integer warnEventCount2 = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM tkt_event_log WHERE ticket_id = ? AND event_type = 'SLA_WARNED'",
                Integer.class, ticket201Id
        );
        assertThat(warnEventCount2).isEqualTo(1);
    }
}
