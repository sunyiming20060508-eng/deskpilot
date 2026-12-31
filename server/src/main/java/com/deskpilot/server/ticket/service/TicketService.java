package com.deskpilot.server.ticket.service;

import com.deskpilot.server.common.exception.BusinessException;
import com.deskpilot.server.common.exception.ErrorCode;
import com.deskpilot.server.common.idempotency.IdempotencyService;
import com.deskpilot.server.common.util.SqlLikeEscaper;
import com.deskpilot.server.config.DeskPilotProperties;
import com.deskpilot.server.outbox.service.OutboxService;
import com.deskpilot.server.realtime.TicketRealtimePublisher;
import com.deskpilot.server.security.TenantContext;
import com.deskpilot.server.security.TenantPrincipal;
import com.deskpilot.server.sla.SlaEngineService;
import com.deskpilot.server.tenant.domain.RoutingRule;
import com.deskpilot.server.tenant.domain.SlaPolicy;
import com.deskpilot.server.tenant.mapper.WorkspaceQueryMapper;
import com.deskpilot.server.ticket.domain.Ticket;
import com.deskpilot.server.ticket.domain.TicketEventLog;
import com.deskpilot.server.ticket.mapper.TicketEventLogMapper;
import com.deskpilot.server.ticket.mapper.TicketMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

@Service
public class TicketService {

    private static final Set<String> VALID_PRIORITIES = Set.of("P0", "P1", "P2", "P3");
    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("yyyyMMdd");

    private final TicketMapper ticketMapper;
    private final TicketEventLogMapper eventLogMapper;
    private final WorkspaceQueryMapper workspaceQueryMapper;
    private final TicketRoutingService ticketRoutingService;
    private final TicketMessageService messageService;
    private final TicketStateMachine stateMachine;
    private final TicketRecoveryService ticketRecoveryService;
    private final AgentAssignmentService agentAssignmentService;
    private final IdempotencyService idempotencyService;
    private final OutboxService outboxService;
    private final SlaEngineService slaEngineService;
    private final TicketRealtimePublisher realtimePublisher;
    private final DeskPilotProperties properties;
    private final ObjectMapper objectMapper;

    public TicketService(
            TicketMapper ticketMapper,
            TicketEventLogMapper eventLogMapper,
            WorkspaceQueryMapper workspaceQueryMapper,
            TicketRoutingService ticketRoutingService,
            TicketMessageService messageService,
            TicketStateMachine stateMachine,
            TicketRecoveryService ticketRecoveryService,
            AgentAssignmentService agentAssignmentService,
            IdempotencyService idempotencyService,
            OutboxService outboxService,
            SlaEngineService slaEngineService,
            TicketRealtimePublisher realtimePublisher,
            DeskPilotProperties properties,
            ObjectMapper objectMapper
    ) {
        this.ticketMapper = ticketMapper;
        this.eventLogMapper = eventLogMapper;
        this.workspaceQueryMapper = workspaceQueryMapper;
        this.ticketRoutingService = ticketRoutingService;
        this.messageService = messageService;
        this.stateMachine = stateMachine;
        this.ticketRecoveryService = ticketRecoveryService;
        this.agentAssignmentService = agentAssignmentService;
        this.idempotencyService = idempotencyService;
        this.outboxService = outboxService;
        this.slaEngineService = slaEngineService;
        this.realtimePublisher = realtimePublisher;
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    @Transactional
    public Ticket createPortalTicket(
            String title,
            String description,
            String category,
            String requestedPriority,
            boolean requestHuman
    ) {
        return createPortalTicket(title, description, category, requestedPriority, requestHuman, null);
    }

    @Transactional
    public Ticket createPortalTicket(
            String title,
            String description,
            String category,
            String requestedPriority,
            boolean requestHuman,
            String clientRequestId
    ) {
        TenantPrincipal principal = TenantContext.require();
        Long tenantId = principal.tenantId();
        String cleanCategory = category == null ? "" : category.trim().toUpperCase(Locale.ROOT);
        String requestHash = idempotencyService.hashPayload(
                (title == null ? "" : title.trim()) + "|"
                        + (description == null ? "" : description.trim()) + "|"
                        + cleanCategory + "|"
                        + (requestedPriority == null ? "" : requestedPriority.trim().toUpperCase(Locale.ROOT)) + "|"
                        + requestHuman
        );
        Long existingTicketId = idempotencyService.checkExisting(
                tenantId, principal.userId(), "CREATE_TICKET", clientRequestId, requestHash
        );
        if (existingTicketId != null) {
            Ticket existing = ticketMapper.findByTenantCustomerAndId(tenantId, principal.userId(), existingTicketId);
            if (existing != null) {
                return existing;
            }
        }

        if (cleanCategory.isBlank()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "服务分类不能为空");
        }
        if (ticketMapper.countActiveServiceCategories(tenantId) == 0) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "当前企业尚未配置可用的服务分类，请联系管理员配置");
        }
        if (!ticketMapper.existsActiveServiceCategory(tenantId, cleanCategory)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "不支持或已停用的服务分类: " + cleanCategory);
        }

        TicketRoutingService.RoutingDecision decision = ticketRoutingService.resolveRouting(tenantId, cleanCategory, title, description);
        Long targetSkillGroupId = decision.targetSkillGroupId();

        String priority = resolvePriority(requestedPriority, decision.defaultPriority());
        SlaPolicy slaPolicy = ticketMapper.findActiveSlaPolicy(tenantId, priority);
        OffsetDateTime now = OffsetDateTime.now();
        OffsetDateTime firstResponseDue = slaPolicy != null
                ? now.plusMinutes(slaPolicy.getFirstResponseMinutes())
                : now.plusMinutes(60);
        OffsetDateTime resolveDue = slaPolicy != null
                ? now.plusMinutes(slaPolicy.getResolveMinutes())
                : now.plusMinutes(720);

        boolean autoAi = properties.getDeployment().isAutoAiAllowed()
                && !requestHuman
                && (!decision.matched() || decision.autoAiEnabled());
        String ownerMode;
        String initialStatus;
        Long assigneeId = null;

        if (!autoAi) {
            ownerMode = "HUMAN";
            if (targetSkillGroupId != null) {
                assigneeId = agentAssignmentService.acquireAgentForSkillGroup(tenantId, targetSkillGroupId);
            }
            initialStatus = assigneeId != null ? TicketStateMachine.IN_PROGRESS : TicketStateMachine.QUEUED;
        } else {
            ownerMode = "AI_AUTO";
            initialStatus = TicketStateMachine.AI_HANDLING;
        }

        Ticket ticket = new Ticket();
        ticket.setTenantId(tenantId);
        ticket.setTicketNo(generateTicketNo(tenantId, principal.tenantCode()));
        ticket.setTitle(title.trim());
        ticket.setDescription(description.trim());
        ticket.setCategory(cleanCategory);
        ticket.setStatus(initialStatus);
        ticket.setPriority(priority);
        ticket.setOwnerMode(ownerMode);
        ticket.setAssignmentEpoch(1L);
        ticket.setVersion(0L);
        ticket.setCustomerId(principal.userId());
        ticket.setAssigneeId(assigneeId);
        ticket.setSkillGroupId(targetSkillGroupId);
        ticket.setTagsJson("[]");
        ticket.setFirstResponseDueAt(firstResponseDue);
        ticket.setResolveDueAt(resolveDue);
        if (autoAi) {
            ticket.setPendingCustomerMsgSeq(1L);
            ticket.setAiTurnStartedAt(now);
        }

        ticketMapper.insert(ticket);

        // First customer message (msg_seq = 1)
        messageService.insertNextSeqMessage(
                tenantId, ticket.getId(), "CUSTOMER", principal.userId(), "PUBLIC", description.trim(), null, null
        );

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("ticketNo", ticket.getTicketNo());
        payload.put("category", ticket.getCategory());
        payload.put("priority", ticket.getPriority());
        payload.put("ownerMode", ticket.getOwnerMode());
        payload.put("status", ticket.getStatus());
        payload.put("skillGroupId", ticket.getSkillGroupId());
        payload.put("assigneeId", ticket.getAssigneeId());
        payload.put("triggerMsgSeq", 1L);

        recordEvent(tenantId, ticket.getId(), "TICKET_CREATED", "CUSTOMER", principal.userId(), payload);
        outboxService.appendEvent(tenantId, "TICKET", ticket.getId(), "TICKET_CREATED", payload);
        idempotencyService.record(tenantId, principal.userId(), "CREATE_TICKET", clientRequestId, requestHash, ticket.getId());

        Ticket saved = ticketMapper.findByTenantAndId(tenantId, ticket.getId());
        slaEngineService.registerTicketSla(saved, slaPolicy);
        realtimePublisher.publishTicketUpdated(saved, "TICKET_CREATED");
        return saved;
    }

    public TicketPageResponse listPortalTickets(String status, int page, int size) {
        TenantPrincipal principal = TenantContext.require();
        int safePage = Math.max(1, page);
        int safeSize = Math.min(Math.max(1, size), 100);
        int offset = (safePage - 1) * safeSize;
        String cleanStatus = (status == null || status.isBlank()) ? null : status.trim().toUpperCase(Locale.ROOT);

        List<Ticket> items = ticketMapper.findByCustomer(principal.tenantId(), principal.userId(), cleanStatus, safeSize, offset);
        long total = ticketMapper.countByCustomer(principal.tenantId(), principal.userId(), cleanStatus);
        return new TicketPageResponse(items, total, safePage, safeSize);
    }

    public Ticket getPortalTicket(Long ticketId) {
        TenantPrincipal principal = TenantContext.require();
        Ticket ticket = ticketMapper.findByTenantCustomerAndId(principal.tenantId(), principal.userId(), ticketId);
        if (ticket == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "工单不存在或无权访问");
        }
        return ticket;
    }

    @Transactional
    public Ticket reopenPortalTicket(Long ticketId) {
        TenantPrincipal principal = TenantContext.require();
        Long locked = ticketMapper.lockByTenantAndId(principal.tenantId(), ticketId);
        if (locked == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "工单不存在或无权访问");
        }
        Ticket ticket = ticketMapper.findByTenantCustomerAndId(principal.tenantId(), principal.userId(), ticketId);
        if (ticket == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "工单不存在或无权访问");
        }
        String nextStatus = ticketRecoveryService.reopenTicket(ticket);

        TicketEventLog log = recordEvent(
                principal.tenantId(), ticketId, "TICKET_REOPENED", "CUSTOMER", principal.userId(),
                Map.of("fromStatus", ticket.getStatus(), "toStatus", nextStatus)
        );
        Ticket updated = ticketMapper.findByTenantAndId(principal.tenantId(), ticketId);
        realtimePublisher.publishAgentEventLog(log);
        realtimePublisher.publishTicketUpdated(updated, "TICKET_REOPENED");
        return updated;
    }

    @Transactional
    public Ticket closePortalTicket(Long ticketId) {
        TenantPrincipal principal = TenantContext.require();
        Long locked = ticketMapper.lockByTenantAndId(principal.tenantId(), ticketId);
        if (locked == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "工单不存在或无权访问");
        }
        Ticket ticket = ticketMapper.findByTenantCustomerAndId(principal.tenantId(), principal.userId(), ticketId);
        if (ticket == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "工单不存在或无权访问");
        }
        return doCloseTicket(ticket, "CUSTOMER", principal.userId(), "客户确认关闭");
    }

    @Transactional
    public Ticket submitPortalCsat(Long ticketId, int score, String comment) {
        if (score < 1 || score > 5) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "CSAT 评分必须在 1 到 5 之间");
        }
        TenantPrincipal principal = TenantContext.require();
        Ticket ticket = ticketMapper.findByTenantCustomerAndId(principal.tenantId(), principal.userId(), ticketId);
        if (ticket == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "工单不存在或无权访问");
        }
        if (!TicketStateMachine.RESOLVED.equals(ticket.getStatus()) && !TicketStateMachine.CLOSED.equals(ticket.getStatus())) {
            throw new BusinessException(ErrorCode.CONFLICT, "仅已解决或已关闭的工单支持提交 CSAT 评价");
        }
        ticketMapper.updateCsat(principal.tenantId(), ticketId, principal.userId(), score, comment == null ? "" : comment.trim());
        TicketEventLog log = recordEvent(
                principal.tenantId(), ticketId, "CSAT_SUBMITTED", "CUSTOMER", principal.userId(),
                Map.of("score", score, "comment", comment == null ? "" : comment.trim())
        );
        realtimePublisher.publishAgentEventLog(log);
        return ticketMapper.findByTenantAndId(principal.tenantId(), ticketId);
    }

    public TicketPageResponse listAgentTickets(String tab, String status, String priority, String keyword, int page, int size) {
        return listAgentTickets(tab, status, priority, keyword, page, size, null);
    }

    public TicketPageResponse listAgentTickets(
            String tab,
            String status,
            String priority,
            String keyword,
            int page,
            int size,
            Long handoverFrom
    ) {
        TenantPrincipal principal = TenantContext.require();
        int safePage = Math.max(1, page);
        int safeSize = Math.min(Math.max(1, size), 100);
        int offset = (safePage - 1) * safeSize;

        String cleanTab = (tab == null || tab.isBlank()) ? "ALL" : tab.trim().toUpperCase(Locale.ROOT);
        String cleanStatus = (status == null || status.isBlank()) ? null : status.trim().toUpperCase(Locale.ROOT);
        String cleanPriority = (priority == null || priority.isBlank()) ? null : priority.trim().toUpperCase(Locale.ROOT);
        String cleanKeyword = SqlLikeEscaper.escape(keyword);

        Long queueOwner = principal.userId();
        if ("HANDOVER".equals(cleanTab)) {
            if (!"ADMIN".equals(principal.role().name()) && !"SUPERVISOR".equals(principal.role().name())) {
                throw new BusinessException(ErrorCode.FORBIDDEN, "仅主管或管理员可查看交接队列");
            }
            if (handoverFrom == null || handoverFrom <= 0) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "请选择待交接员工");
            }
            queueOwner = handoverFrom;
        }
        List<Ticket> items = ticketMapper.searchAgentQueue(
                principal.tenantId(), queueOwner, cleanTab, cleanStatus, cleanPriority, cleanKeyword, safeSize, offset
        );
        long total = ticketMapper.countAgentQueue(
                principal.tenantId(), queueOwner, cleanTab, cleanStatus, cleanPriority, cleanKeyword
        );
        return new TicketPageResponse(items, total, safePage, safeSize);
    }

    public AgentTicketDetailResponse getAgentTicketDetail(Long ticketId) {
        Long tenantId = TenantContext.requireTenantId();
        Ticket ticket = ticketMapper.findByTenantAndId(tenantId, ticketId);
        if (ticket == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "工单不存在或不属于当前租户");
        }
        List<TicketEventLog> events = eventLogMapper.findByTicket(tenantId, ticketId, 50);
        return new AgentTicketDetailResponse(ticket, events);
    }

    @Transactional
    public Ticket claimTicket(Long ticketId, Long expectedVersion) {
        TenantPrincipal principal = TenantContext.require();
        Ticket existing = ticketMapper.findByTenantAndId(principal.tenantId(), ticketId);
        if (existing == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "工单不存在或不属于当前租户");
        }
        stateMachine.assertNotClosed(existing.getStatus());

        int updated = ticketMapper.claimTicketOptimistic(
                principal.tenantId(), ticketId, principal.userId(), expectedVersion
        );
        if (updated == 0) {
            throw new BusinessException(ErrorCode.CONFLICT, "工单已被其他坐席抢单或状态已变更，请刷新后重试");
        }

        Ticket refreshed = ticketMapper.findByTenantAndId(principal.tenantId(), ticketId);
        TicketEventLog log = recordEvent(
                principal.tenantId(), ticketId, "TICKET_CLAIMED", "AGENT", principal.userId(),
                Map.of("assigneeId", principal.userId(), "assignmentEpoch", refreshed.getAssignmentEpoch())
        );
        realtimePublisher.publishAgentEventLog(log);
        realtimePublisher.publishTicketUpdated(refreshed, "TICKET_CLAIMED");
        return refreshed;
    }

    @Transactional
    public Ticket takeoverTicket(Long ticketId) {
        TenantPrincipal principal = TenantContext.require();
        Long locked = ticketMapper.lockByTenantAndId(principal.tenantId(), ticketId);
        if (locked == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "工单不存在或不属于当前租户");
        }
        Ticket existing = ticketMapper.findByTenantAndId(principal.tenantId(), ticketId);
        stateMachine.assertNotClosed(existing.getStatus());
        if (!"AI_AUTO".equals(existing.getOwnerMode())) {
            throw new BusinessException(ErrorCode.CONFLICT, "当前工单已处于人工处理模式，无需重复接管");
        }

        int updated = ticketMapper.takeoverFromAi(principal.tenantId(), ticketId, principal.userId());
        if (updated == 0) {
            throw new BusinessException(ErrorCode.CONFLICT, "人工接管失败，请刷新工单状态");
        }

        Ticket refreshed = ticketMapper.findByTenantAndId(principal.tenantId(), ticketId);
        Map<String, Object> payload = Map.of(
                "assigneeId", principal.userId(),
                "previousEpoch", existing.getAssignmentEpoch(),
                "assignmentEpoch", refreshed.getAssignmentEpoch()
        );
        TicketEventLog log = recordEvent(
                principal.tenantId(), ticketId, "HUMAN_TAKEOVER", "AGENT", principal.userId(), payload
        );
        outboxService.appendEvent(principal.tenantId(), "TICKET", ticketId, "TICKET_TAKEOVER", payload);

        realtimePublisher.publishAgentEventLog(log);
        realtimePublisher.publishTicketUpdated(refreshed, "HUMAN_TAKEOVER");
        return refreshed;
    }

    @Transactional
    public Ticket transferTicket(Long ticketId, Long targetSkillGroupId, Long targetAssigneeId, String reason,
                                 Long expectedAssigneeId) {
        TenantPrincipal principal = TenantContext.require();
        Long tenantId = principal.tenantId();
        Long locked = ticketMapper.lockByTenantAndId(tenantId, ticketId);
        if (locked == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "工单不存在或不属于当前租户");
        }
        Ticket existing = ticketMapper.findByTenantAndId(tenantId, ticketId);
        if (expectedAssigneeId != null && (!expectedAssigneeId.equals(existing.getAssigneeId())
                || !isWorkloadOccupyingStatus(existing.getStatus()))) {
            throw new BusinessException(ErrorCode.CONFLICT, "工单已交接或不再在办，请刷新队列");
        }
        stateMachine.assertNotClosed(existing.getStatus());

        if (ticketMapper.countSkillGroupInTenant(tenantId, targetSkillGroupId) == 0) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "目标技能组不存在或不属于当前租户");
        }
        Long previousAssigneeId = existing.getAssigneeId();
        boolean previouslyOccupyingSlot = previousAssigneeId != null && isWorkloadOccupyingStatus(existing.getStatus());

        if (targetAssigneeId != null) {
            if (ticketMapper.countStaffInTenant(tenantId, targetAssigneeId) == 0) {
                throw new BusinessException(ErrorCode.NOT_FOUND, "目标坐席不存在或不属于当前租户");
            }
            if (!ticketMapper.isAgentMemberOfSkillGroup(tenantId, targetSkillGroupId, targetAssigneeId)) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "目标坐席不属于所选技能组");
            }
            boolean sameOccupyingAssignee = previouslyOccupyingSlot && targetAssigneeId.equals(previousAssigneeId);
            if (!sameOccupyingAssignee && !agentAssignmentService.tryAcquireSpecificAgentForTransfer(tenantId, targetAssigneeId)) {
                throw new BusinessException(ErrorCode.CONFLICT, "目标坐席当前不可接单或已达最大并发容量");
            }
        }

        String nextStatus = targetAssigneeId != null ? TicketStateMachine.IN_PROGRESS : TicketStateMachine.QUEUED;
        if (!existing.getStatus().equals(nextStatus)) {
            stateMachine.validateTransition(existing.getStatus(), nextStatus);
        }

        ticketMapper.transferTicket(tenantId, ticketId, targetSkillGroupId, targetAssigneeId, nextStatus);
        Ticket refreshed = ticketMapper.findByTenantAndId(tenantId, ticketId);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("previousAssigneeId", previousAssigneeId);
        payload.put("targetSkillGroupId", targetSkillGroupId);
        payload.put("targetAssigneeId", targetAssigneeId);
        payload.put("assignmentEpoch", refreshed.getAssignmentEpoch());
        if (reason != null && !reason.isBlank()) {
            payload.put("reason", reason.trim());
        }

        TicketEventLog log = recordEvent(tenantId, ticketId, "TICKET_TRANSFERRED", "AGENT", principal.userId(), payload);
        realtimePublisher.publishAgentEventLog(log);
        realtimePublisher.publishTicketUpdated(refreshed, "TICKET_TRANSFERRED");

        // R04: 转出释放原坐席名额后，自动补派其所属技能组内排队工单
        if (previouslyOccupyingSlot && !previousAssigneeId.equals(targetAssigneeId)) {
            agentAssignmentService.dispatchQueuedTicketsForAgent(tenantId, previousAssigneeId);
        }
        return refreshed;
    }

    @Transactional
    public Ticket updateTicketMeta(Long ticketId, String priority, List<String> tags) {
        TenantPrincipal principal = TenantContext.require();
        Long locked = ticketMapper.lockByTenantAndId(principal.tenantId(), ticketId);
        if (locked == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "工单不存在或不属于当前租户");
        }
        Ticket existing = ticketMapper.findByTenantAndId(principal.tenantId(), ticketId);
        stateMachine.assertNotClosed(existing.getStatus());

        String normalizedPriority = null;
        if (priority != null && !priority.isBlank()) {
            normalizedPriority = priority.trim().toUpperCase(Locale.ROOT);
            if (!VALID_PRIORITIES.contains(normalizedPriority)) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "非法优先级，允许值: P0/P1/P2/P3");
            }
        }

        String tagsJson = null;
        if (tags != null) {
            List<String> cleaned = tags.stream()
                    .filter(t -> t != null && !t.isBlank())
                    .map(t -> t.trim().substring(0, Math.min(32, t.trim().length())))
                    .distinct()
                    .limit(12)
                    .toList();
            try {
                tagsJson = objectMapper.writeValueAsString(cleaned);
            } catch (JsonProcessingException ex) {
                tagsJson = "[]";
            }
        }

        boolean priorityChanged = normalizedPriority != null && !normalizedPriority.equals(existing.getPriority());
        OffsetDateTime newFrtDue = null;
        OffsetDateTime newResolveDue = null;
        SlaPolicy newPolicy = null;

        if (priorityChanged && !stateMachine.isTerminal(existing.getStatus())) {
            newPolicy = ticketMapper.findActiveSlaPolicy(principal.tenantId(), normalizedPriority);
            OffsetDateTime baseCreated = existing.getCreatedAt() != null ? existing.getCreatedAt() : OffsetDateTime.now();
            int frtMinutes = newPolicy != null ? newPolicy.getFirstResponseMinutes() : 60;
            int resolveMinutes = newPolicy != null ? newPolicy.getResolveMinutes() : 720;
            if (existing.getFirstRespondedAt() == null) {
                newFrtDue = baseCreated.plusMinutes(frtMinutes);
            }
            newResolveDue = baseCreated.plusMinutes(resolveMinutes);
            ticketMapper.updateMetaAndSla(
                    principal.tenantId(), ticketId, normalizedPriority, newFrtDue, newResolveDue, tagsJson
            );

            Map<String, Object> slaChangePayload = new LinkedHashMap<>();
            slaChangePayload.put("oldPriority", existing.getPriority());
            slaChangePayload.put("newPriority", normalizedPriority);
            slaChangePayload.put("oldFirstResponseDueAt", existing.getFirstResponseDueAt() != null ? existing.getFirstResponseDueAt().toString() : null);
            slaChangePayload.put("newFirstResponseDueAt", newFrtDue != null ? newFrtDue.toString() : (existing.getFirstResponseDueAt() != null ? existing.getFirstResponseDueAt().toString() : null));
            slaChangePayload.put("oldResolveDueAt", existing.getResolveDueAt() != null ? existing.getResolveDueAt().toString() : null);
            slaChangePayload.put("newResolveDueAt", newResolveDue.toString());
            if (newPolicy != null) {
                slaChangePayload.put("newPolicyId", newPolicy.getId());
                slaChangePayload.put("newPolicyName", newPolicy.getName());
            }
            TicketEventLog slaLog = recordEvent(
                    principal.tenantId(), ticketId, "PRIORITY_SLA_UPDATED", "AGENT", principal.userId(), slaChangePayload
            );
            realtimePublisher.publishAgentEventLog(slaLog);
        } else {
            ticketMapper.updateMeta(principal.tenantId(), ticketId, normalizedPriority, tagsJson);
        }

        Ticket refreshed = ticketMapper.findByTenantAndId(principal.tenantId(), ticketId);
        if (priorityChanged && !stateMachine.isTerminal(refreshed.getStatus())) {
            slaEngineService.registerTicketSla(refreshed, newPolicy);
            if (refreshed.getFirstRespondedAt() != null) {
                slaEngineService.clearFrt(principal.tenantId(), ticketId);
            }
        }
        realtimePublisher.publishTicketUpdated(refreshed, "TICKET_META_UPDATED");
        return refreshed;
    }

    @Transactional
    public Ticket resolveTicket(Long ticketId, String resolutionNote) {
        TenantPrincipal principal = TenantContext.require();
        Long locked = ticketMapper.lockByTenantAndId(principal.tenantId(), ticketId);
        if (locked == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "工单不存在或不属于当前租户");
        }
        Ticket existing = ticketMapper.findByTenantAndId(principal.tenantId(), ticketId);
        stateMachine.validateTransition(existing.getStatus(), TicketStateMachine.RESOLVED);

        boolean releasedSlot = existing.getAssigneeId() != null && isWorkloadOccupyingStatus(existing.getStatus());
        ticketMapper.updateStatus(principal.tenantId(), ticketId, TicketStateMachine.RESOLVED);
        slaEngineService.clearAll(principal.tenantId(), ticketId);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("fromStatus", existing.getStatus());
        payload.put("toStatus", TicketStateMachine.RESOLVED);
        if (resolutionNote != null && !resolutionNote.isBlank()) {
            payload.put("resolutionNote", resolutionNote.trim());
        }
        TicketEventLog log = recordEvent(principal.tenantId(), ticketId, "TICKET_RESOLVED", "AGENT", principal.userId(), payload);
        Ticket refreshed = ticketMapper.findByTenantAndId(principal.tenantId(), ticketId);
        realtimePublisher.publishAgentEventLog(log);
        realtimePublisher.publishTicketUpdated(refreshed, "TICKET_RESOLVED");
        if (releasedSlot) {
            agentAssignmentService.dispatchQueuedTicketsForAgent(principal.tenantId(), existing.getAssigneeId());
        }
        return refreshed;
    }

    @Transactional
    public Ticket closeAgentTicket(Long ticketId, String closeReason) {
        TenantPrincipal principal = TenantContext.require();
        Long locked = ticketMapper.lockByTenantAndId(principal.tenantId(), ticketId);
        if (locked == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "工单不存在或不属于当前租户");
        }
        Ticket existing = ticketMapper.findByTenantAndId(principal.tenantId(), ticketId);
        return doCloseTicket(existing, "AGENT", principal.userId(), closeReason);
    }

    private Ticket doCloseTicket(Ticket existing, String actorType, Long actorId, String closeReason) {
        stateMachine.validateTransition(existing.getStatus(), TicketStateMachine.CLOSED);
        boolean releasedSlot = existing.getAssigneeId() != null && isWorkloadOccupyingStatus(existing.getStatus());
        ticketMapper.updateStatus(existing.getTenantId(), existing.getId(), TicketStateMachine.CLOSED);
        slaEngineService.clearAll(existing.getTenantId(), existing.getId());

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("fromStatus", existing.getStatus());
        payload.put("toStatus", TicketStateMachine.CLOSED);
        if (closeReason != null && !closeReason.isBlank()) {
            payload.put("closeReason", closeReason.trim());
        }

        TicketEventLog log = recordEvent(existing.getTenantId(), existing.getId(), "TICKET_CLOSED", actorType, actorId, payload);
        outboxService.appendEvent(existing.getTenantId(), "TICKET", existing.getId(), "TICKET_CLOSED", payload);

        Ticket refreshed = ticketMapper.findByTenantAndId(existing.getTenantId(), existing.getId());
        realtimePublisher.publishAgentEventLog(log);
        realtimePublisher.publishTicketUpdated(refreshed, "TICKET_CLOSED");
        if (releasedSlot) {
            agentAssignmentService.dispatchQueuedTicketsForAgent(existing.getTenantId(), existing.getAssigneeId());
        }
        return refreshed;
    }

    private boolean isWorkloadOccupyingStatus(String status) {
        return TicketStateMachine.IN_PROGRESS.equals(status)
                || TicketStateMachine.WAITING_CUSTOMER.equals(status)
                || TicketStateMachine.WAITING_APPROVAL.equals(status);
    }

    private String resolvePriority(String requestedPriority, String ruleDefaultPriority) {
        if (requestedPriority != null && !requestedPriority.isBlank()) {
            String normalized = requestedPriority.trim().toUpperCase(Locale.ROOT);
            if (VALID_PRIORITIES.contains(normalized)) {
                return normalized;
            }
        }
        if (ruleDefaultPriority != null
                && VALID_PRIORITIES.contains(ruleDefaultPriority.toUpperCase(Locale.ROOT))) {
            return ruleDefaultPriority.toUpperCase(Locale.ROOT);
        }
        return "P2";
    }

    private String generateTicketNo(Long tenantId, String tenantCode) {
        String customPrefix = resolveTenantTicketPrefix(tenantId);
        String codePrefix;
        if (customPrefix != null && !customPrefix.isBlank()) {
            codePrefix = customPrefix.trim().toUpperCase(Locale.ROOT);
        } else if ("xinghe".equalsIgnoreCase(tenantCode)) {
            codePrefix = "XH";
        } else if ("yunfan".equalsIgnoreCase(tenantCode)) {
            codePrefix = "YF";
        } else {
            String letters = tenantCode == null ? "" : tenantCode.replaceAll("[^A-Za-z0-9]", "").toUpperCase(Locale.ROOT);
            codePrefix = letters.isEmpty() ? "DP" : letters.substring(0, Math.min(4, letters.length()));
        }
        String prefix = codePrefix.endsWith("-TKT-") ? codePrefix : (codePrefix + "-TKT-");
        long seq = ticketMapper.nextTicketSeq();
        return prefix + LocalDate.now().format(DATE_FMT) + "-" + String.format("%04d", seq);
    }

    private String resolveTenantTicketPrefix(Long tenantId) {
        try {
            String settingsJson = ticketMapper.findTenantSettingsJson(tenantId);
            if (settingsJson == null || settingsJson.isBlank()) {
                return null;
            }
            Map<String, Object> settings = objectMapper.readValue(settingsJson, new TypeReference<>() {
            });
            Object prefix = settings.get("ticketPrefix");
            return prefix != null ? String.valueOf(prefix) : null;
        } catch (Exception ex) {
            return null;
        }
    }

    private TicketEventLog recordEvent(
            Long tenantId,
            Long ticketId,
            String eventType,
            String actorType,
            Long actorId,
            Map<String, Object> payload
    ) {
        TicketEventLog entry = new TicketEventLog();
        entry.setTenantId(tenantId);
        entry.setTicketId(ticketId);
        entry.setEventType(eventType);
        entry.setActorType(actorType);
        entry.setActorId(actorId);
        entry.setPayloadJson(toJson(payload));
        eventLogMapper.insert(entry);
        return entry;
    }

    private String toJson(Map<String, Object> payload) {
        try {
            return objectMapper.writeValueAsString(payload == null ? Map.of() : payload);
        } catch (JsonProcessingException ex) {
            return "{}";
        }
    }

    public record TicketPageResponse(
            List<Ticket> items,
            long total,
            int page,
            int size
    ) {
    }

    public record AgentTicketDetailResponse(
            Ticket ticket,
            List<TicketEventLog> events
    ) {
    }
}
