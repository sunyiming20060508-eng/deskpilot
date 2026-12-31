package com.deskpilot.server.outbox.service;

import com.deskpilot.server.outbox.domain.OutboxEvent;
import com.deskpilot.server.outbox.mapper.OutboxEventMapper;
import com.deskpilot.server.ticket.domain.Ticket;
import com.deskpilot.server.ticket.mapper.TicketMapper;
import com.deskpilot.server.ticket.service.TicketStateMachine;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.stream.PendingMessage;
import org.springframework.data.redis.connection.stream.PendingMessages;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamInfo;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class OutboxRelayService {

    public static final String STREAM_KEY = "deskpilot:events:ticket";
    public static final int DEFAULT_OUTBOX_RETENTION_DAYS = 14;
    private static final int MAX_RETRIES = 5;
    private static final Duration DEFAULT_STREAM_RETENTION_WINDOW = Duration.ofHours(24);
    private static final Logger log = LoggerFactory.getLogger(OutboxRelayService.class);

    private final OutboxEventMapper outboxEventMapper;
    private final TicketMapper ticketMapper;
    private final StringRedisTemplate redisTemplate;
    private final TransactionTemplate transactionTemplate;
    private final Counter publishedCounter;
    private final Counter failedCounter;

    public OutboxRelayService(
            OutboxEventMapper outboxEventMapper,
            TicketMapper ticketMapper,
            StringRedisTemplate redisTemplate,
            TransactionTemplate transactionTemplate,
            MeterRegistry meterRegistry
    ) {
        this.outboxEventMapper = outboxEventMapper;
        this.ticketMapper = ticketMapper;
        this.redisTemplate = redisTemplate;
        this.transactionTemplate = transactionTemplate;
        this.publishedCounter = Counter.builder("deskpilot_outbox_published_total")
                .description("Total outbox events published to Redis Stream")
                .register(meterRegistry);
        this.failedCounter = Counter.builder("deskpilot_outbox_failed_total")
                .description("Total outbox events permanently failed after max retries")
                .register(meterRegistry);
    }

    @Scheduled(fixedDelay = 2000)
    public void scheduledRelay() {
        try {
            relayPendingBatch();
        } catch (Exception ex) {
            log.warn("Outbox relay tick failed: {}", ex.getMessage());
        }
    }

    /**
     * 仅负责发布 Outbox 事件至 Redis Stream，绝不在写入路径按固定长度裁剪未读事件。
     */
    public int relayPendingBatch() {
        int published = 0;
        for (int i = 0; i < 20; i++) {
            try {
                Integer result = transactionTemplate.execute(status -> {
                    List<OutboxEvent> batch = outboxEventMapper.lockPendingBatch(1);
                    if (batch.isEmpty()) return 0;
                    OutboxEvent event = batch.get(0);
                    String streamMessageId;
                    try {
                        streamMessageId = publishToStream(STREAM_KEY, event);
                    } catch (Exception ex) {
                        int retry = (event.getRetryCount() == null ? 0 : event.getRetryCount()) + 1;
                        boolean exhausted = retry > MAX_RETRIES;
                        long backoff = (long) Math.pow(2, Math.min(retry, 6)) * 5L;
                        outboxEventMapper.markRetryOrFailed(event.getId(), exhausted ? "FAILED" : "PENDING", retry,
                                exhausted ? null : OffsetDateTime.now().plusSeconds(backoff), ex.getMessage());
                        if (exhausted) failedCounter.increment();
                        log.warn("Outbox event {} relay failed (retry={}): {}", event.getEventId(), retry, ex.getMessage());
                        return 1;
                    }
                    try {
                        outboxEventMapper.markPublished(event.getId(), streamMessageId);
                    } catch (Exception ex) {
                        status.setRollbackOnly();
                        log.warn("Outbox event {} published to stream but database update failed", event.getEventId(), ex);
                        return -1;
                    }
                    return 2;
                });
                if (result == null || result <= 0) break;
                if (result == 2) {
                    publishedCounter.increment();
                    published++;
                }
            } catch (Exception ex) {
                log.warn("Outbox relay transaction failed", ex);
                break;
            }
        }
        return published;
    }

    /**
     * 安全清理已消费的 Stream 历史记录：
     * - 无消费组或消费组进度未知（0-0）时跳过清理，保留未确认数据；
     * - 取所有消费组最小已投递位置、最早未确认 pending ID 与保留窗口边界中的最旧值作为 MINID 裁剪边界。
     */
    @Scheduled(fixedDelay = 300000)
    public void scheduledSafeStreamTrim() {
        try {
            trimConsumedStreamEntries(STREAM_KEY, DEFAULT_STREAM_RETENTION_WINDOW);
        } catch (Exception ex) {
            log.warn("Safe stream trim failed: {}", ex.getMessage());
        }
    }

    public long trimConsumedStreamEntries(String streamKey, Duration retentionWindow) {
        Boolean exists = redisTemplate.hasKey(streamKey);
        if (!Boolean.TRUE.equals(exists)) {
            return 0L;
        }
        StreamInfo.XInfoGroups groups;
        try {
            groups = redisTemplate.opsForStream().groups(streamKey);
        } catch (Exception ex) {
            return 0L;
        }
        if (groups == null || groups.isEmpty()) {
            return 0L;
        }

        String safeBoundaryId = null;
        for (StreamInfo.XInfoGroup group : groups) {
            String lastDelivered = group.lastDeliveredId();
            if (lastDelivered == null || lastDelivered.isBlank() || "0-0".equals(lastDelivered)) {
                // Consumer group progress unknown -> preserve all unread messages
                return 0L;
            }
            String groupBoundary = lastDelivered;
            if (group.pendingCount() != null && group.pendingCount() > 0) {
                PendingMessages pending = redisTemplate.opsForStream().pending(
                        streamKey, group.groupName(), Range.unbounded(), 1
                );
                if (pending == null || pending.isEmpty()) {
                    return 0L;
                }
                PendingMessage oldestPending = pending.get(0);
                String oldestPendingId = oldestPending.getIdAsString();
                if (compareStreamIds(oldestPendingId, groupBoundary) < 0) {
                    groupBoundary = oldestPendingId;
                }
            }
            if (safeBoundaryId == null || compareStreamIds(groupBoundary, safeBoundaryId) < 0) {
                safeBoundaryId = groupBoundary;
            }
        }

        if (safeBoundaryId == null) {
            return 0L;
        }

        if (retentionWindow != null && !retentionWindow.isZero() && !retentionWindow.isNegative()) {
            long cutoffMs = Instant.now().minus(retentionWindow).toEpochMilli();
            String retentionId = cutoffMs + "-0";
            if (compareStreamIds(retentionId, safeBoundaryId) < 0) {
                safeBoundaryId = retentionId;
            }
        }

        final String minId = safeBoundaryId;
        Long trimmed = redisTemplate.execute((RedisCallback<Long>) connection -> {
            Object raw = connection.execute(
                    "XTRIM",
                    streamKey.getBytes(StandardCharsets.UTF_8),
                    "MINID".getBytes(StandardCharsets.UTF_8),
                    minId.getBytes(StandardCharsets.UTF_8)
            );
            return raw instanceof Number n ? n.longValue() : 0L;
        });
        return trimmed != null ? trimmed : 0L;
    }

    public List<OutboxEvent> previewReplay(
            List<String> eventIds,
            OffsetDateTime fromTime,
            OffsetDateTime toTime,
            int limit
    ) {
        int safeLimit = Math.min(Math.max(1, limit), 500);
        return outboxEventMapper.findForReplay(eventIds, fromTime, toTime, safeLimit);
    }

    public ReplayResult replayEvents(
            List<String> eventIds,
            OffsetDateTime fromTime,
            OffsetDateTime toTime,
            int limit
    ) {
        return replayEventsToStream(STREAM_KEY, eventIds, fromTime, toTime, limit);
    }

    public ReplayResult replayEventsToStream(
            String streamKey,
            List<String> eventIds,
            OffsetDateTime fromTime,
            OffsetDateTime toTime,
            int limit
    ) {
        List<OutboxEvent> candidates = previewReplay(eventIds, fromTime, toTime, limit);
        int replayed = 0;
        int skippedCompleted = 0;

        for (OutboxEvent event : candidates) {
            try {
                if (isBusinessAlreadyCompleted(event)) {
                    skippedCompleted++;
                    continue;
                }
                String streamMessageId = publishToStream(streamKey, event);
                outboxEventMapper.markPublished(event.getId(), streamMessageId);
                replayed++;
            } catch (Exception ex) {
                log.warn("Outbox event {} replay failed", event.getEventId(), ex);
            }
        }
        return new ReplayResult(candidates.size(), replayed, skippedCompleted);
    }

    private boolean isBusinessAlreadyCompleted(OutboxEvent event) {
        if (!"TICKET".equals(event.getAggregateType()) || event.getAggregateId() == null) {
            return false;
        }
        if ("TICKET_CREATED".equals(event.getEventType()) || "MESSAGE_CREATED".equals(event.getEventType())) {
            Ticket ticket = ticketMapper.findByTenantAndId(event.getTenantId(), event.getAggregateId());
            if (ticket == null) {
                return true;
            }
            return TicketStateMachine.CLOSED.equals(ticket.getStatus())
                    || TicketStateMachine.RESOLVED.equals(ticket.getStatus())
                    || !"AI_AUTO".equals(ticket.getOwnerMode());
        }
        return false;
    }

    private String publishToStream(String streamKey, OutboxEvent event) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("event_id", event.getEventId());
        fields.put("tenant_id", String.valueOf(event.getTenantId()));
        fields.put("aggregate_type", event.getAggregateType());
        fields.put("aggregate_id", String.valueOf(event.getAggregateId()));
        fields.put("event_type", event.getEventType());
        fields.put("payload_json", event.getPayloadJson() == null ? "{}" : event.getPayloadJson());

        RecordId recordId = redisTemplate.opsForStream()
                .add(StreamRecords.string(fields).withStreamKey(streamKey));
        return recordId != null ? recordId.getValue() : "";
    }

    static int compareStreamIds(String a, String b) {
        long[] pa = parseStreamId(a);
        long[] pb = parseStreamId(b);
        int cmp = Long.compare(pa[0], pb[0]);
        return cmp != 0 ? cmp : Long.compare(pa[1], pb[1]);
    }

    private static long[] parseStreamId(String id) {
        String[] parts = id.split("-", 2);
        long ms = Long.parseLong(parts[0]);
        long seq = parts.length > 1 ? Long.parseLong(parts[1]) : 0L;
        return new long[]{ms, seq};
    }

    @Scheduled(cron = "0 15 3 * * *")
    public void scheduledStorageRetentionCleanup() {
        try {
            transactionTemplate.executeWithoutResult(status -> {
                if (outboxEventMapper.checkpointTablesExist()) {
                    outboxEventMapper.deleteExpiredCheckpoints();
                }
            });
        } catch (Exception ex) {
            log.warn("Checkpoint retention cleanup failed: {}", ex.getMessage());
        }
        try {
            transactionTemplate.executeWithoutResult(status -> {
                int outboxDeleted = outboxEventMapper.deletePublishedOlderThanDays(DEFAULT_OUTBOX_RETENTION_DAYS);
                int traceDeleted = outboxEventMapper.deleteTraceSpansOlderThan30Days();
                if (outboxDeleted > 0 || traceDeleted > 0) {
                    log.info("Storage retention cleanup removed {} outbox events and {} trace spans", outboxDeleted, traceDeleted);
                }
            });
        } catch (Exception ex) {
            log.warn("Storage retention cleanup failed: {}", ex.getMessage());
        }
    }

    public record ReplayResult(int matched, int replayed, int skippedCompleted) {
    }
}
