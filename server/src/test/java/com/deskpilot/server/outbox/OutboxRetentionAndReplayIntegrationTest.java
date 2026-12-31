package com.deskpilot.server.outbox;

import com.deskpilot.server.outbox.service.OutboxRelayService;
import com.deskpilot.server.outbox.service.OutboxService;
import com.deskpilot.server.security.Role;
import com.deskpilot.server.security.TenantContext;
import com.deskpilot.server.security.TenantPrincipal;
import com.deskpilot.server.sla.SlaEngineService;
import com.deskpilot.server.ticket.domain.Ticket;
import com.deskpilot.server.ticket.service.TicketService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
class OutboxRetentionAndReplayIntegrationTest {

    @Autowired
    private OutboxRelayService outboxRelayService;

    @Autowired
    private OutboxService outboxService;

    @Autowired
    private TicketService ticketService;

    @Autowired
    private SlaEngineService slaEngineService;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private final List<String> tempStreamKeys = new ArrayList<>();
    private final List<Long> createdTicketIds = new ArrayList<>();
    private final List<String> createdEventIds = new ArrayList<>();

    @AfterEach
    void cleanup() {
        TenantContext.clear();
        for (String key : tempStreamKeys) {
            redisTemplate.delete(key);
        }
        tempStreamKeys.clear();
        for (String eid : createdEventIds) {
            jdbcTemplate.update("DELETE FROM outbox_event WHERE event_id = ?", eid);
        }
        createdEventIds.clear();
        for (Long tid : createdTicketIds) {
            slaEngineService.clearAll(1L, tid);
            jdbcTemplate.update("DELETE FROM outbox_event WHERE aggregate_type = 'TICKET' AND aggregate_id = ?", tid);
            jdbcTemplate.update("DELETE FROM tkt_ticket WHERE id = ?", tid);
        }
        createdTicketIds.clear();
    }

    @Test
    void twelveThousandUnreadEventsShouldBePreservedAndOnlyConsumedHistoryTrimmed() {
        String testStream = "deskpilot:test:b01:" + UUID.randomUUID().toString().substring(0, 8);
        String group = "b01-test-group";
        tempStreamKeys.add(testStream);

        int totalEvents = 12_000;
        // Write 12,000 events via Redis pipeline (no consumer group yet)
        redisTemplate.executePipelined((RedisCallback<Object>) connection -> {
            byte[] keyBytes = testStream.getBytes(StandardCharsets.UTF_8);
            byte[] fieldKey = "event_id".getBytes(StandardCharsets.UTF_8);
            for (int i = 0; i < totalEvents; i++) {
                connection.streamCommands().xAdd(
                        StreamRecords.rawBytes(Map.of(fieldKey, ("ev-" + i).getBytes(StandardCharsets.UTF_8)))
                                .withStreamKey(keyBytes)
                );
            }
            return null;
        });

        // 1. Without consumer group, trim MUST preserve all 12,000 events
        long trimmedNoGroup = outboxRelayService.trimConsumedStreamEntries(testStream, Duration.ZERO);
        assertThat(trimmedNoGroup).isEqualTo(0L);
        assertThat(redisTemplate.opsForStream().size(testStream)).isEqualTo(totalEvents);

        // 2. Create consumer group at 0-0 -> progress unknown -> trim MUST still preserve all 12,000
        redisTemplate.opsForStream().createGroup(testStream, ReadOffset.from("0-0"), group);
        assertThat(outboxRelayService.trimConsumedStreamEntries(testStream, Duration.ZERO)).isEqualTo(0L);

        // 3. Consume all 12,000 events, verify every single event_id, ACK first 11,990 and leave last 10 pending
        Set<String> seenEventIds = new HashSet<>(totalEvents);
        int acked = 0;
        while (seenEventIds.size() < totalEvents) {
            List<MapRecord<String, Object, Object>> records = redisTemplate.opsForStream().read(
                    Consumer.from(group, "c1"),
                    StreamReadOptions.empty().count(1000),
                    StreamOffset.create(testStream, ReadOffset.lastConsumed())
            );
            if (records == null || records.isEmpty()) {
                break;
            }
            List<org.springframework.data.redis.connection.stream.RecordId> toAck = new ArrayList<>();
            for (var rec : records) {
                seenEventIds.add(String.valueOf(rec.getValue().get("event_id")));
                if (acked < totalEvents - 10) {
                    toAck.add(rec.getId());
                    acked++;
                }
            }
            if (!toAck.isEmpty()) {
                redisTemplate.opsForStream().acknowledge(
                        testStream, group, toAck.toArray(new org.springframework.data.redis.connection.stream.RecordId[0])
                );
            }
        }
        assertThat(seenEventIds).hasSize(totalEvents);

        // 4. Trim with 0 retention window -> must remove consumed history while keeping >= 10 pending entries
        long trimmedConsumed = outboxRelayService.trimConsumedStreamEntries(testStream, Duration.ZERO);
        assertThat(trimmedConsumed).isGreaterThanOrEqualTo(totalEvents - 10);
        Long remaining = redisTemplate.opsForStream().size(testStream);
        assertThat(remaining).isNotNull().isEqualTo(10L);
    }

    @Test
    void outboxReplayShouldPreserveEventIdAndSkipCompletedTickets() {
        String testStream = "deskpilot:test:b01:replay:" + UUID.randomUUID().toString().substring(0, 8);
        tempStreamKeys.add(testStream);

        TenantContext.set(new TenantPrincipal(101L, 1L, "yunfan", "customer_lin", "林致远", Role.CUSTOMER));
        Ticket activeAiTicket = ticketService.createPortalTicket("B01 活跃AI单", "desc", "API_INTEGRATION", "P2", false);
        Ticket resolvedTicket = ticketService.createPortalTicket("B01 已解决单", "desc", "API_INTEGRATION", "P2", false);
        createdTicketIds.add(activeAiTicket.getId());
        createdTicketIds.add(resolvedTicket.getId());

        TenantContext.set(new TenantPrincipal(103L, 1L, "yunfan", "agent_chen", "陈思源", Role.AGENT));
        ticketService.resolveTicket(resolvedTicket.getId(), "已解决");
        TenantContext.clear();

        String evActive = outboxService.appendEvent(1L, "TICKET", activeAiTicket.getId(), "TICKET_CREATED", Map.of("k", "v1"));
        String evResolved = outboxService.appendEvent(1L, "TICKET", resolvedTicket.getId(), "TICKET_CREATED", Map.of("k", "v2"));
        createdEventIds.add(evActive);
        createdEventIds.add(evResolved);

        var preview = outboxRelayService.previewReplay(List.of(evActive, evResolved), null, null, 20);
        assertThat(preview).hasSize(2);

        OutboxRelayService.ReplayResult result = outboxRelayService.replayEventsToStream(
                testStream, List.of(evActive, evResolved), null, null, 20
        );
        assertThat(result.matched()).isEqualTo(2);
        assertThat(result.replayed()).isEqualTo(1);
        assertThat(result.skippedCompleted()).isEqualTo(1);
        assertThat(redisTemplate.opsForStream().size(testStream)).isEqualTo(1L);
    }
}
