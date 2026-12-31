package com.deskpilot.server.sla;

import com.deskpilot.server.common.tx.AfterCommitExecutor;
import com.deskpilot.server.outbox.service.OutboxService;
import com.deskpilot.server.realtime.TicketRealtimePublisher;
import com.deskpilot.server.tenant.domain.SlaPolicy;
import com.deskpilot.server.ticket.domain.Ticket;
import com.deskpilot.server.ticket.domain.TicketEventLog;
import com.deskpilot.server.ticket.mapper.TicketEventLogMapper;
import com.deskpilot.server.ticket.mapper.TicketMapper;
import com.deskpilot.server.ticket.service.TicketStateMachine;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
public class SlaEngineService {

    public static final String WARN_ZSET_KEY = "deskpilot:sla:warn";
    public static final String BREACH_ZSET_KEY = "deskpilot:sla:breach";
    private static final Logger log = LoggerFactory.getLogger(SlaEngineService.class);

    private final StringRedisTemplate redisTemplate;
    private final TicketMapper ticketMapper;
    private final TicketEventLogMapper eventLogMapper;
    private final OutboxService outboxService;
    private final TicketRealtimePublisher realtimePublisher;
    private final TicketStateMachine stateMachine;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;
    private final AfterCommitExecutor afterCommitExecutor;
    private final Counter breachedCounter;

    public SlaEngineService(
            StringRedisTemplate redisTemplate,
            TicketMapper ticketMapper,
            TicketEventLogMapper eventLogMapper,
            OutboxService outboxService,
            TicketRealtimePublisher realtimePublisher,
            TicketStateMachine stateMachine,
            ObjectMapper objectMapper,
            TransactionTemplate transactionTemplate,
            AfterCommitExecutor afterCommitExecutor,
            MeterRegistry meterRegistry
    ) {
        this.redisTemplate = redisTemplate;
        this.ticketMapper = ticketMapper;
        this.eventLogMapper = eventLogMapper;
        this.outboxService = outboxService;
        this.realtimePublisher = realtimePublisher;
        this.stateMachine = stateMachine;
        this.objectMapper = objectMapper;
        this.transactionTemplate = transactionTemplate;
        this.afterCommitExecutor = afterCommitExecutor;
        this.breachedCounter = Counter.builder("deskpilot_sla_breached_total")
                .description("Total SLA breached tickets processed")
                .register(meterRegistry);
    }

    public void registerTicketSla(Ticket ticket, SlaPolicy policy) {
        if (ticket == null || ticket.getId() == null) {
            return;
        }
        double warnRatio = (policy != null && policy.getWarnRatio() != null)
                ? policy.getWarnRatio().doubleValue()
                : 0.80d;
        Instant base = ticket.getCreatedAt() != null ? ticket.getCreatedAt().toInstant() : Instant.now();

        Long tenantId = ticket.getTenantId();
        Long ticketId = ticket.getId();
        boolean registerFrt = ticket.getFirstResponseDueAt() != null && ticket.getFirstRespondedAt() == null;
        Instant frtDue = registerFrt ? ticket.getFirstResponseDueAt().toInstant() : null;
        Instant frtWarnAt = registerFrt ? computeWarnInstant(base, frtDue, warnRatio) : null;

        boolean registerTtr = ticket.getResolveDueAt() != null;
        Instant ttrDue = registerTtr ? ticket.getResolveDueAt().toInstant() : null;
        Instant ttrWarnAt = registerTtr ? computeWarnInstant(base, ttrDue, warnRatio) : null;

        afterCommitExecutor.run(() -> {
            if (registerFrt && frtDue != null && frtWarnAt != null) {
                String member = buildMember(tenantId, ticketId, "FRT");
                redisTemplate.opsForZSet().add(WARN_ZSET_KEY, member, frtWarnAt.getEpochSecond());
                redisTemplate.opsForZSet().add(BREACH_ZSET_KEY, member, frtDue.getEpochSecond());
            }
            if (registerTtr && ttrDue != null && ttrWarnAt != null) {
                String member = buildMember(tenantId, ticketId, "TTR");
                redisTemplate.opsForZSet().add(WARN_ZSET_KEY, member, ttrWarnAt.getEpochSecond());
                redisTemplate.opsForZSet().add(BREACH_ZSET_KEY, member, ttrDue.getEpochSecond());
            }
        });
    }

    public void clearFrt(Long tenantId, Long ticketId) {
        String member = buildMember(tenantId, ticketId, "FRT");
        afterCommitExecutor.run(() -> {
            redisTemplate.opsForZSet().remove(WARN_ZSET_KEY, member);
            redisTemplate.opsForZSet().remove(BREACH_ZSET_KEY, member);
        });
    }

    public void clearAll(Long tenantId, Long ticketId) {
        String frtMember = buildMember(tenantId, ticketId, "FRT");
        String ttrMember = buildMember(tenantId, ticketId, "TTR");
        afterCommitExecutor.run(() -> {
            redisTemplate.opsForZSet().remove(WARN_ZSET_KEY, frtMember, ttrMember);
            redisTemplate.opsForZSet().remove(BREACH_ZSET_KEY, frtMember, ttrMember);
        });
    }

    @Scheduled(fixedDelay = 5000)
    public void scheduledScan() {
        try {
            scanDueSlaEvents();
        } catch (Exception ex) {
            log.warn("SLA scan tick failed: {}", ex.getMessage());
        }
    }

    @Scheduled(fixedDelay = 60000)
    public void scheduledReconcile() {
        try {
            reconcileSlaFromDatabase();
        } catch (Exception ex) {
            log.warn("SLA DB reconcile tick failed: {}", ex.getMessage());
        }
    }

    public int scanDueSlaEvents() {
        return scanDueSlaEvents(Instant.now());
    }

    public int scanDueSlaEvents(Instant now) {
        long nowSec = now.getEpochSecond();
        int processed = 0;

        Set<String> warnMembers = redisTemplate.opsForZSet().rangeByScore(WARN_ZSET_KEY, 0, nowSec);
        if (warnMembers != null) {
            for (String member : warnMembers) {
                try {
                    if (handleWarnMember(member, now)) {
                        processed++;
                    }
                    redisTemplate.opsForZSet().remove(WARN_ZSET_KEY, member);
                } catch (Exception ex) {
                    log.warn("SLA warn handling failed for {}, keeping in ZSet for retry: {}", member, ex.getMessage());
                }
            }
        }

        Set<String> breachMembers = redisTemplate.opsForZSet().rangeByScore(BREACH_ZSET_KEY, 0, nowSec);
        if (breachMembers != null) {
            for (String member : breachMembers) {
                try {
                    if (handleBreachMember(member, now)) {
                        processed++;
                    }
                    redisTemplate.opsForZSet().remove(BREACH_ZSET_KEY, member);
                } catch (Exception ex) {
                    log.warn("SLA breach handling failed for {}, keeping in ZSet for retry: {}", member, ex.getMessage());
                }
            }
        }

        return processed;
    }

    public int reconcileSlaFromDatabase() {
        return reconcileSlaFromDatabase(OffsetDateTime.now());
    }

    public int reconcileSlaFromDatabase(OffsetDateTime now) {
        Instant nowInstant = now.toInstant();
        int processed = 0;
        Map<String, SlaPolicy> policyCache = loadActivePolicyMap();

        // 1. Cursor-based scan for unmarked breached tickets (no 200-ticket starvation)
        long breachCursor = 0L;
        while (true) {
            List<Ticket> breachCandidates = ticketMapper.findUnmarkedBreachedTicketsAfterId(now, breachCursor, 200);
            if (breachCandidates.isEmpty()) {
                break;
            }
            for (Ticket ticket : breachCandidates) {
                breachCursor = ticket.getId();
                if (!Boolean.TRUE.equals(ticket.getFrtBreached())
                        && ticket.getFirstRespondedAt() == null
                        && ticket.getFirstResponseDueAt() != null
                        && !ticket.getFirstResponseDueAt().isAfter(now)) {
                    if (processBreachForTicket(ticket.getTenantId(), ticket.getId(), "FRT", nowInstant, policyCache)) {
                        processed++;
                    }
                }
                if (!Boolean.TRUE.equals(ticket.getTtrBreached())
                        && ticket.getResolveDueAt() != null
                        && !ticket.getResolveDueAt().isAfter(now)) {
                    if (processBreachForTicket(ticket.getTenantId(), ticket.getId(), "TTR", nowInstant, policyCache)) {
                        processed++;
                    }
                }
            }
            if (breachCandidates.size() < 200) {
                break;
            }
        }

        // 2. Cursor-based DB fallback for SLA_WARNED in case Redis ZSet lost warn entries
        long warnCursor = 0L;
        while (true) {
            List<Ticket> warnCandidates = ticketMapper.findUnmarkedWarnCandidatesAfterId(warnCursor, 200);
            if (warnCandidates.isEmpty()) {
                break;
            }
            for (Ticket ticket : warnCandidates) {
                warnCursor = ticket.getId();
                SlaPolicy policy = policyCache.get(policyKey(ticket.getTenantId(), ticket.getPriority()));
                double warnRatio = (policy != null && policy.getWarnRatio() != null)
                        ? policy.getWarnRatio().doubleValue()
                        : 0.80d;
                Instant base = ticket.getCreatedAt() != null ? ticket.getCreatedAt().toInstant() : nowInstant;

                if (!Boolean.TRUE.equals(ticket.getFrtWarned())
                        && !Boolean.TRUE.equals(ticket.getFrtBreached())
                        && ticket.getFirstRespondedAt() == null
                        && ticket.getFirstResponseDueAt() != null) {
                    Instant frtWarnAt = computeWarnInstant(base, ticket.getFirstResponseDueAt().toInstant(), warnRatio);
                    if (!frtWarnAt.isAfter(nowInstant)
                            && processWarnForTicket(ticket.getTenantId(), ticket.getId(), "FRT", nowInstant, policyCache)) {
                        processed++;
                    }
                }
                if (!Boolean.TRUE.equals(ticket.getTtrWarned())
                        && !Boolean.TRUE.equals(ticket.getTtrBreached())
                        && ticket.getResolveDueAt() != null) {
                    Instant ttrWarnAt = computeWarnInstant(base, ticket.getResolveDueAt().toInstant(), warnRatio);
                    if (!ttrWarnAt.isAfter(nowInstant)
                            && processWarnForTicket(ticket.getTenantId(), ticket.getId(), "TTR", nowInstant, policyCache)) {
                        processed++;
                    }
                }
            }
            if (warnCandidates.size() < 200) {
                break;
            }
        }
        return processed;
    }

    public boolean handleWarnMember(String member) {
        return handleWarnMember(member, Instant.now());
    }

    public boolean handleWarnMember(String member, Instant now) {
        String[] parts = member.split(":");
        if (parts.length != 3) {
            return false;
        }
        long tenantId = Long.parseLong(parts[0]);
        long ticketId = Long.parseLong(parts[1]);
        String kind = parts[2];
        return processWarnForTicket(tenantId, ticketId, kind, now, null);
    }

    public boolean processWarnForTicket(Long tenantId, Long ticketId, String kind) {
        return processWarnForTicket(tenantId, ticketId, kind, Instant.now(), null);
    }

    public boolean processWarnForTicket(
            Long tenantId,
            Long ticketId,
            String kind,
            Instant now,
            Map<String, SlaPolicy> policyCache
    ) {
        Boolean res = transactionTemplate.execute(txStatus -> {
            Ticket ticket = ticketMapper.findByTenantAndId(tenantId, ticketId);
            if (ticket == null || stateMachine.isTerminal(ticket.getStatus())) {
                return false;
            }
            if ("FRT".equals(kind) && ticket.getFirstRespondedAt() != null) {
                return false;
            }
            OffsetDateTime dueAt = "FRT".equals(kind) ? ticket.getFirstResponseDueAt() : ticket.getResolveDueAt();
            if (dueAt == null) {
                return false;
            }
            SlaPolicy policy = policyCache != null
                    ? policyCache.get(policyKey(tenantId, ticket.getPriority()))
                    : ticketMapper.findActiveSlaPolicy(tenantId, ticket.getPriority());
            double warnRatio = (policy != null && policy.getWarnRatio() != null)
                    ? policy.getWarnRatio().doubleValue()
                    : 0.80d;
            Instant base = ticket.getCreatedAt() != null ? ticket.getCreatedAt().toInstant() : now;
            Instant warnAt = computeWarnInstant(base, dueAt.toInstant(), warnRatio);
            if (warnAt.isAfter(now)) {
                return false;
            }

            int updated = ticketMapper.markSlaWarnedByKind(tenantId, ticketId, kind);
            if (updated == 0) {
                return false;
            }

            TicketEventLog eventLog = writeEventLog(tenantId, ticketId, "SLA_WARNED", Map.of("kind", kind));
            realtimePublisher.publishAgentEventLog(eventLog);
            realtimePublisher.publishQueueAlert(tenantId, ticketId, "SLA_WARNED", Map.of(
                    "kind", kind,
                    "ticketNo", ticket.getTicketNo()
            ));
            return true;
        });
        return Boolean.TRUE.equals(res);
    }

    public boolean handleBreachMember(String member) {
        return handleBreachMember(member, Instant.now());
    }

    public boolean handleBreachMember(String member, Instant now) {
        String[] parts = member.split(":");
        if (parts.length != 3) {
            return false;
        }
        long tenantId = Long.parseLong(parts[0]);
        long ticketId = Long.parseLong(parts[1]);
        String kind = parts[2];
        return processBreachForTicket(tenantId, ticketId, kind, now, null);
    }

    public boolean processBreachForTicket(Long tenantId, Long ticketId, String kind) {
        return processBreachForTicket(tenantId, ticketId, kind, Instant.now(), null);
    }

    public boolean processBreachForTicket(
            Long tenantId,
            Long ticketId,
            String kind,
            Instant now,
            Map<String, SlaPolicy> policyCache
    ) {
        Boolean res = transactionTemplate.execute(txStatus -> {
            Ticket ticket = ticketMapper.findByTenantAndId(tenantId, ticketId);
            if (ticket == null || stateMachine.isTerminal(ticket.getStatus())) {
                return false;
            }
            if ("FRT".equals(kind) && ticket.getFirstRespondedAt() != null) {
                return false;
            }
            OffsetDateTime dueAt = "FRT".equals(kind) ? ticket.getFirstResponseDueAt() : ticket.getResolveDueAt();
            if (dueAt == null || dueAt.toInstant().isAfter(now)) {
                return false;
            }

            SlaPolicy policy = policyCache != null
                    ? policyCache.get(policyKey(tenantId, ticket.getPriority()))
                    : ticketMapper.findActiveSlaPolicy(tenantId, ticket.getPriority());
            Long escalationGroupId = policy != null ? policy.getEscalationGroupId() : null;

            boolean escalated = false;
            int updated;
            if (escalationGroupId != null && !Boolean.TRUE.equals(ticket.getSlaEscalated())) {
                updated = ticketMapper.markSlaBreachedAndEscalateByKind(tenantId, ticketId, kind, escalationGroupId);
                escalated = updated > 0;
            } else {
                updated = ticketMapper.markSlaBreachedOnlyByKind(tenantId, ticketId, kind);
            }

            if (updated == 0) {
                return false;
            }

            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("kind", kind);
            payload.put("ticketNo", ticket.getTicketNo());
            payload.put("escalated", escalated);
            if (escalationGroupId != null) {
                payload.put("escalationGroupId", escalationGroupId);
            }

            String eventType = escalated ? "SLA_BREACHED_ESCALATED" : "SLA_BREACHED";
            TicketEventLog eventLog = writeEventLog(tenantId, ticketId, eventType, payload);
            outboxService.appendEvent(tenantId, "TICKET", ticketId, "SLA_BREACHED", payload);
            breachedCounter.increment();

            Ticket refreshed = ticketMapper.findByTenantAndId(tenantId, ticketId);
            realtimePublisher.publishAgentEventLog(eventLog);
            if (refreshed != null) {
                realtimePublisher.publishTicketUpdated(refreshed, eventType);
            }
            return true;
        });
        return Boolean.TRUE.equals(res);
    }

    private Map<String, SlaPolicy> loadActivePolicyMap() {
        Map<String, SlaPolicy> map = new LinkedHashMap<>();
        for (SlaPolicy policy : ticketMapper.findAllActiveSlaPolicies()) {
            map.put(policyKey(policy.getTenantId(), policy.getPriority()), policy);
        }
        return map;
    }

    private String policyKey(Long tenantId, String priority) {
        return tenantId + ":" + priority;
    }

    private TicketEventLog writeEventLog(Long tenantId, Long ticketId, String eventType, Map<String, Object> payload) {
        TicketEventLog logEntry = new TicketEventLog();
        logEntry.setTenantId(tenantId);
        logEntry.setTicketId(ticketId);
        logEntry.setEventType(eventType);
        logEntry.setActorType("SYSTEM");
        logEntry.setActorId(null);
        logEntry.setPayloadJson(toJson(payload));
        eventLogMapper.insert(logEntry);
        return logEntry;
    }

    private Instant computeWarnInstant(Instant base, Instant due, double warnRatio) {
        long totalSeconds = Math.max(1L, Duration.between(base, due).getSeconds());
        long warnOffset = Math.max(1L, Math.round(totalSeconds * warnRatio));
        return base.plusSeconds(warnOffset);
    }

    public static String buildMember(Long tenantId, Long ticketId, String kind) {
        return tenantId + ":" + ticketId + ":" + kind;
    }

    private String toJson(Map<String, Object> payload) {
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException ex) {
            return "{}";
        }
    }
}
