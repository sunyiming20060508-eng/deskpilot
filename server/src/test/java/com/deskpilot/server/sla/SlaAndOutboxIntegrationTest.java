package com.deskpilot.server.sla;

import com.deskpilot.server.outbox.domain.OutboxEvent;
import com.deskpilot.server.outbox.mapper.OutboxEventMapper;
import com.deskpilot.server.outbox.service.OutboxRelayService;
import com.deskpilot.server.outbox.service.OutboxService;
import com.deskpilot.server.security.Role;
import com.deskpilot.server.security.TenantContext;
import com.deskpilot.server.security.TenantPrincipal;
import com.deskpilot.server.ticket.domain.Ticket;
import com.deskpilot.server.ticket.mapper.TicketMapper;
import com.deskpilot.server.ticket.service.TicketService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
class SlaAndOutboxIntegrationTest {

    @Autowired
    private TicketService ticketService;

    @Autowired
    private TicketMapper ticketMapper;

    @Autowired
    private SlaEngineService slaEngineService;

    @Autowired
    private OutboxService outboxService;

    @Autowired
    private OutboxRelayService outboxRelayService;

    @Autowired
    private OutboxEventMapper outboxEventMapper;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private final List<Long> createdTicketIds = new ArrayList<>();
    private final List<String> createdEventIds = new ArrayList<>();

    @AfterEach
    void cleanup() {
        TenantContext.clear();
        for (Long ticketId : createdTicketIds) {
            slaEngineService.clearAll(1L, ticketId);
            jdbcTemplate.update("DELETE FROM outbox_event WHERE aggregate_type = 'TICKET' AND aggregate_id = ?", ticketId);
            jdbcTemplate.update("DELETE FROM tkt_ticket WHERE id = ?", ticketId);
        }
        for (String eventId : createdEventIds) {
            jdbcTemplate.update("DELETE FROM outbox_event WHERE event_id = ?", eventId);
        }
        createdTicketIds.clear();
        createdEventIds.clear();
    }

    @Test
    void slaZSetWarnAndBreachShouldEscalateToTier2AndDbReconcileShouldCatchMissed() {
        TenantContext.set(new TenantPrincipal(101L, 1L, "yunfan", "customer_lin", "林致远", Role.CUSTOMER));
        Ticket ticket1 = ticketService.createPortalTicket(
                "SLA ZSet 预警与超时升级测试",
                "验证 Redis ZSet 触发 sla_warned 与 sla_breached 自动升级至二线组",
                "ACCOUNT_AUTH",
                "P2",
                false
        );
        createdTicketIds.add(ticket1.getId());

        // Trigger warn & breach via Redis ZSet with past timestamps (and align DB due timestamp per A06 check)
        jdbcTemplate.update(
                "UPDATE tkt_ticket SET created_at = NOW() - INTERVAL '65 minutes', first_response_due_at = NOW() - INTERVAL '30 seconds' WHERE id = ?",
                ticket1.getId()
        );
        long pastScore = Instant.now().minusSeconds(30).getEpochSecond();
        String frtMember = SlaEngineService.buildMember(1L, ticket1.getId(), "FRT");
        redisTemplate.opsForZSet().add(SlaEngineService.WARN_ZSET_KEY, frtMember, pastScore);
        redisTemplate.opsForZSet().add(SlaEngineService.BREACH_ZSET_KEY, frtMember, pastScore);

        int processed = slaEngineService.scanDueSlaEvents();
        assertThat(processed).isGreaterThanOrEqualTo(1);

        Ticket afterZSet = ticketMapper.findByTenantAndId(1L, ticket1.getId());
        assertThat(afterZSet.getSlaWarned()).isTrue();
        assertThat(afterZSet.getSlaBreached()).isTrue();
        assertThat(afterZSet.getSlaEscalated()).isTrue();
        assertThat(afterZSet.getSkillGroupId()).isEqualTo(204L); // YF_SEC_L2
        assertThat(afterZSet.getStatus()).isEqualTo("QUEUED");
        assertThat(afterZSet.getOwnerMode()).isEqualTo("HUMAN");

        // Second ticket: clear Redis ZSet to simulate Redis restart, then verify DB reconcile catches it
        Ticket ticket2 = ticketService.createPortalTicket(
                "SLA DB 补偿扫表兜底升级测试",
                "验证清空 Redis ZSet 后由 reconcileSlaFromDatabase 兜底升级",
                "BILLING_REFUND",
                "P2",
                false
        );
        createdTicketIds.add(ticket2.getId());
        slaEngineService.clearAll(1L, ticket2.getId());
        jdbcTemplate.update(
                "UPDATE tkt_ticket SET resolve_due_at = NOW() - INTERVAL '5 minutes' WHERE id = ?",
                ticket2.getId()
        );

        int reconciled = slaEngineService.reconcileSlaFromDatabase();
        assertThat(reconciled).isGreaterThanOrEqualTo(1);

        Ticket afterReconcile = ticketMapper.findByTenantAndId(1L, ticket2.getId());
        assertThat(afterReconcile.getSlaBreached()).isTrue();
        assertThat(afterReconcile.getSlaEscalated()).isTrue();
        assertThat(afterReconcile.getSkillGroupId()).isEqualTo(204L);
    }

    @Test
    void outboxRelayShouldPublishToRedisStreamAndMarkPublished() throws InterruptedException {
        String eventId = outboxService.appendEvent(
                1L, "TICKET", 1001L, "TICKET_CREATED",
                Map.of("ticketNo", "YF-TKT-20260420-001", "source", "phase2_integration_test")
        );
        createdEventIds.add(eventId);

        outboxRelayService.relayPendingBatch();

        long deadline = System.nanoTime() + java.time.Duration.ofSeconds(5).toNanos();
        OutboxEvent updated;
        do {
            updated = outboxEventMapper.findByEventId(eventId);
            if (updated != null && "PUBLISHED".equals(updated.getStatus())
                    && updated.getStreamMessageId() != null && !updated.getStreamMessageId().isBlank()) {
                break;
            }
            Thread.sleep(50);
        } while (System.nanoTime() < deadline);
        assertThat(updated).isNotNull();
        assertThat(updated.getStatus()).isEqualTo("PUBLISHED");
        assertThat(updated.getPublishedAt()).isNotNull();
        assertThat(updated.getStreamMessageId()).isNotBlank();

        Long streamLen = redisTemplate.opsForStream().size(OutboxRelayService.STREAM_KEY);
        assertThat(streamLen).isNotNull().isGreaterThanOrEqualTo(1L);
        var records = redisTemplate.opsForStream().range(OutboxRelayService.STREAM_KEY,
                org.springframework.data.domain.Range.closed(updated.getStreamMessageId(), updated.getStreamMessageId()));
        assertThat(records).isNotNull().hasSize(1);
        assertThat(records.get(0).getValue()).containsEntry("event_id", eventId);
    }
}
