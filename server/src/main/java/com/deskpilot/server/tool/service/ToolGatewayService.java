package com.deskpilot.server.tool.service;

import com.deskpilot.server.common.exception.BusinessException;
import com.deskpilot.server.common.exception.ErrorCode;
import com.deskpilot.server.config.DeskPilotProperties;
import com.deskpilot.server.realtime.TicketRealtimePublisher;
import com.deskpilot.server.ticket.domain.Ticket;
import com.deskpilot.server.ticket.domain.TicketEventLog;
import com.deskpilot.server.ticket.domain.TicketMessage;
import com.deskpilot.server.ticket.mapper.TicketEventLogMapper;
import com.deskpilot.server.ticket.mapper.TicketMapper;
import com.deskpilot.server.ticket.service.TicketMessageService;
import com.deskpilot.server.ticket.service.TicketRecoveryService;
import com.deskpilot.server.ticket.service.TicketStateMachine;
import com.deskpilot.server.tool.domain.MockApiQuota;
import com.deskpilot.server.tool.domain.MockOrder;
import com.deskpilot.server.tool.domain.ToolApprovalRequest;
import com.deskpilot.server.tool.domain.ToolDefinition;
import com.deskpilot.server.tool.mapper.BizMockApiQuotaMapper;
import com.deskpilot.server.tool.mapper.BizMockOrderMapper;
import com.deskpilot.server.tool.mapper.ToolApprovalRequestMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class ToolGatewayService {

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final int MAX_ADD_DAILY_LIMIT = 500_000;
    private static final int MAX_ADD_QPS_LIMIT = 200;

    private final TicketMapper ticketMapper;
    private final TicketStateMachine stateMachine;
    private final TicketRecoveryService ticketRecoveryService;
    private final TicketEventLogMapper eventLogMapper;
    private final TicketMessageService messageService;
    private final TicketRealtimePublisher realtimePublisher;
    private final BizMockOrderMapper orderMapper;
    private final BizMockApiQuotaMapper quotaMapper;
    private final ToolApprovalRequestMapper approvalMapper;
    private final DeskPilotProperties properties;
    private final ObjectMapper objectMapper;
    private final Counter toolExecutedCounter;

    public ToolGatewayService(
            TicketMapper ticketMapper,
            TicketStateMachine stateMachine,
            TicketRecoveryService ticketRecoveryService,
            TicketEventLogMapper eventLogMapper,
            TicketMessageService messageService,
            TicketRealtimePublisher realtimePublisher,
            BizMockOrderMapper orderMapper,
            BizMockApiQuotaMapper quotaMapper,
            ToolApprovalRequestMapper approvalMapper,
            DeskPilotProperties properties,
            ObjectMapper objectMapper,
            MeterRegistry meterRegistry
    ) {
        this.ticketMapper = ticketMapper;
        this.stateMachine = stateMachine;
        this.ticketRecoveryService = ticketRecoveryService;
        this.eventLogMapper = eventLogMapper;
        this.messageService = messageService;
        this.realtimePublisher = realtimePublisher;
        this.orderMapper = orderMapper;
        this.quotaMapper = quotaMapper;
        this.approvalMapper = approvalMapper;
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.toolExecutedCounter = Counter.builder("deskpilot_tool_executed_total")
                .description("Total number of L2 high-write tools executed via Tool Gateway")
                .register(meterRegistry);
    }

    @Transactional
    public ToolExecutionResponse executeTool(Long tenantId, ExecuteToolCommand cmd) {
        if (!properties.getDeployment().isAllowMockTools()) {
            throw new BusinessException(
                    ErrorCode.CONFLICT,
                    "当前为正式模式且未接入真实外部业务工具适配器，请转人工处理或先配置真实业务系统连接"
            );
        }
        ToolDefinition toolDef = ToolDefinition.fromName(cmd.toolName());
        Ticket ticket = ticketMapper.findByTenantAndId(tenantId, cmd.ticketId());
        if (ticket == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "工单不存在或不属于当前租户");
        }

        if (toolDef.isReadOnly()) {
            Map<String, Object> result = executeL1ReadTool(tenantId, ticket, toolDef, cmd.args());
            TicketEventLog eventLog = recordEvent(
                    tenantId,
                    ticket.getId(),
                    "TOOL_READ_EXECUTED",
                    "AI",
                    null,
                    Map.of("toolName", toolDef.getToolName(), "args", cmd.args() == null ? Map.of() : cmd.args())
            );
            realtimePublisher.publishAgentEventLog(eventLog);
            return new ToolExecutionResponse(true, false, result, false);
        }

        return executeL2WriteTool(tenantId, ticket, toolDef, cmd);
    }

    @Transactional
    public ToolApprovalRequest createApprovalRequest(Long tenantId, CreateApprovalCommand cmd) {
        if (!properties.getDeployment().isAllowMockTools()) {
            throw new BusinessException(
                    ErrorCode.CONFLICT,
                    "当前为正式模式且未接入真实外部业务工具适配器，不支持创建模拟写操作审批"
            );
        }
        ToolDefinition toolDef = ToolDefinition.fromName(cmd.toolName());
        if (!toolDef.isHighWrite()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "仅 L2 高危写工具需要创建审批单: " + toolDef.getToolName());
        }
        if (cmd.idempotencyKey() == null || cmd.idempotencyKey().isBlank()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "idempotencyKey 不能为空");
        }
        if (cmd.threadId() == null || cmd.threadId().isBlank()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "threadId 不能为空");
        }

        // Idempotency deduplication before creating a new approval request (scoped to tenant)
        ToolApprovalRequest existing = approvalMapper.findByIdempotencyKey(tenantId, cmd.idempotencyKey().trim());
        if (existing != null) {
            return existing;
        }

        Long lockedTicketId = ticketMapper.lockByTenantAndId(tenantId, cmd.ticketId());
        if (lockedTicketId == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "工单不存在或不属于当前租户");
        }
        Ticket ticket = ticketMapper.findByTenantAndId(tenantId, cmd.ticketId());
        stateMachine.assertNotClosed(ticket.getStatus());

        Map<String, Object> normalizedArgs = validateAndNormalizeL2Args(tenantId, ticket, toolDef, cmd.args());

        ToolApprovalRequest approval = new ToolApprovalRequest();
        approval.setTenantId(tenantId);
        approval.setTicketId(ticket.getId());
        approval.setThreadId(cmd.threadId().trim());
        approval.setToolName(toolDef.getToolName());
        approval.setArgsJson(toJson(normalizedArgs));
        approval.setRiskLevel(toolDef.getRiskLevel());
        approval.setStatus("PENDING");
        approval.setIdempotencyKey(cmd.idempotencyKey().trim());
        approval.setRequestedBy("AI_ENGINE");
        approvalMapper.insert(approval);

        // Transition ticket status to WAITING_APPROVAL obeying FSM
        transitionTicketToWaitingApproval(tenantId, ticket);

        TicketEventLog eventLog = recordEvent(
                tenantId,
                ticket.getId(),
                "APPROVAL_REQUESTED",
                "AI",
                null,
                Map.of(
                        "approvalRequestId", approval.getId(),
                        "toolName", toolDef.getToolName(),
                        "threadId", approval.getThreadId(),
                        "idempotencyKey", approval.getIdempotencyKey(),
                        "summary", cmd.summary() == null ? "" : cmd.summary()
                )
        );

        TicketMessage sysMsg = messageService.insertNextSeqMessage(
                tenantId,
                ticket.getId(),
                "SYSTEM",
                null,
                "PUBLIC",
                "您的高危业务操作申请已提交主管审批，审批通过后将自动继续执行",
                null,
                toJson(Map.of(
                        "approvalRequestId", approval.getId(),
                        "toolName", toolDef.getToolName(),
                        "status", "PENDING"
                ))
        );
        ticketMapper.touchOnMessage(tenantId, ticket.getId(), false, null);

        ToolApprovalRequest saved = approvalMapper.findByTenantAndId(tenantId, approval.getId());
        Ticket refreshedTicket = ticketMapper.findByTenantAndId(tenantId, ticket.getId());

        realtimePublisher.publishMessage(sysMsg, ticket.getCustomerId());
        realtimePublisher.publishAgentEventLog(eventLog);
        realtimePublisher.publishTicketUpdated(refreshedTicket, "APPROVAL_REQUESTED");
        realtimePublisher.publishQueueAlert(tenantId, ticket.getId(), "APPROVAL_CREATED", Map.of(
                "approvalRequestId", saved.getId(),
                "toolName", saved.getToolName(),
                "status", saved.getStatus()
        ));

        return saved;
    }

    private Map<String, Object> executeL1ReadTool(
            Long tenantId,
            Ticket ticket,
            ToolDefinition toolDef,
            Map<String, Object> args
    ) {
        Map<String, Object> safeArgs = args == null ? Map.of() : args;
        if (toolDef == ToolDefinition.QUERY_ORDER) {
            String orderNo = trimToNull(safeArgs.get("orderNo"));
            if (orderNo != null) {
                MockOrder order = orderMapper.findByTenantCustomerAndOrderNo(tenantId, ticket.getCustomerId(), orderNo);
                if (order == null) {
                    throw new BusinessException(ErrorCode.FORBIDDEN, "无权查询该订单或订单不属于当前客户: " + orderNo);
                }
                return Map.of("order", orderToMap(order), "orders", List.of(orderToMap(order)));
            }
            List<MockOrder> recent = orderMapper.findRecentByTenantAndCustomer(tenantId, ticket.getCustomerId(), 5);
            List<Map<String, Object>> list = new ArrayList<>();
            for (MockOrder order : recent) {
                list.add(orderToMap(order));
            }
            return Map.of("orders", list, "count", list.size());
        }

        if (toolDef == ToolDefinition.QUERY_API_QUOTA) {
            String appId = trimToNull(safeArgs.get("appId"));
            if (appId != null) {
                MockApiQuota quota = quotaMapper.findByTenantCustomerAndAppId(tenantId, ticket.getCustomerId(), appId);
                if (quota == null) {
                    throw new BusinessException(ErrorCode.FORBIDDEN, "无权查询该应用配额或应用不属于当前客户: " + appId);
                }
                return Map.of("quota", quotaToMap(quota), "quotas", List.of(quotaToMap(quota)));
            }
            List<MockApiQuota> all = quotaMapper.findAllByTenantAndCustomer(tenantId, ticket.getCustomerId());
            List<Map<String, Object>> list = new ArrayList<>();
            for (MockApiQuota quota : all) {
                list.add(quotaToMap(quota));
            }
            return Map.of("quotas", list, "count", list.size());
        }

        throw new BusinessException(ErrorCode.BAD_REQUEST, "不支持的只读工具: " + toolDef.getToolName());
    }

    private ToolExecutionResponse executeL2WriteTool(
            Long tenantId,
            Ticket ticket,
            ToolDefinition toolDef,
            ExecuteToolCommand cmd
    ) {
        if (cmd.approvalRequestId() == null
                || cmd.approvalToken() == null || cmd.approvalToken().isBlank()
                || cmd.idempotencyKey() == null || cmd.idempotencyKey().isBlank()) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "L2 高危写工具必须携带合法审批单、审批令牌与幂等键");
        }

        ToolApprovalRequest approval = approvalMapper.findByTenantAndIdForUpdate(tenantId, cmd.approvalRequestId());
        if (approval == null) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "审批单不存在或不属于当前租户");
        }

        String reqIdemKey = cmd.idempotencyKey().trim();
        if (!reqIdemKey.equals(approval.getIdempotencyKey())) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "幂等键与审批单不匹配");
        }
        if (!ticket.getId().equals(approval.getTicketId()) || !toolDef.getToolName().equals(approval.getToolName())) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "工单或工具名称与审批单不匹配");
        }

        // Strict idempotency: already EXECUTED -> return cached result without re-executing!
        if ("EXECUTED".equals(approval.getStatus())) {
            Map<String, Object> cached = parseJsonObject(approval.getExecutionResultJson());
            return new ToolExecutionResponse(true, true, cached, true);
        }

        if (!"APPROVED".equals(approval.getStatus())) {
            throw new BusinessException(ErrorCode.CONFLICT, "审批单当前状态不允许执行: " + approval.getStatus());
        }

        if (approval.getApprovalToken() == null || !constantTimeEquals(approval.getApprovalToken(), cmd.approvalToken().trim())) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "审批令牌校验失败");
        }

        // Always execute with the approved args stored in DB to prevent payload tampering
        Map<String, Object> approvedArgs = parseJsonObject(approval.getArgsJson());
        Map<String, Object> execResult = switch (toolDef) {
            case REFUND_ORDER -> performRefundOrder(tenantId, ticket, approvedArgs);
            case RESET_API_KEY -> performResetApiKey(tenantId, ticket, approvedArgs);
            case UPGRADE_API_QUOTA -> performUpgradeApiQuota(tenantId, ticket, approvedArgs);
            default -> throw new BusinessException(ErrorCode.BAD_REQUEST, "非 L2 写工具: " + toolDef.getToolName());
        };

        int updated = approvalMapper.markExecuted(tenantId, approval.getId(), toJson(execResult));
        if (updated != 1) {
            throw new BusinessException(ErrorCode.CONFLICT, "审批单状态更新失败，请重试");
        }

        // Move ticket out of WAITING_APPROVAL obeying ownership & avoiding orphan IN_PROGRESS
        if (TicketStateMachine.WAITING_APPROVAL.equals(ticket.getStatus())) {
            ticketRecoveryService.recoverAfterApproval(ticket, true);
        }

        // Commit the public receipt with the business write. A cached replay exits above.
        String receipt = switch (toolDef) {
            case REFUND_ORDER -> "订单 %s 的退款已获批准。本次退款 %s 元，累计已退 %s 元，订单状态 %s。"
                    .formatted(execResult.get("orderNo"), yuan(execResult.get("refundedThisTimeCents")),
                            yuan(execResult.get("refundAmountCents")), execResult.get("orderStatus"));
            case RESET_API_KEY -> "应用 %s 的 API Key 已重置为 v%s（%s）。请前往控制台获取新密钥，旧密钥已失效。"
                    .formatted(execResult.get("appId"), execResult.get("keyVersion"), execResult.get("apiKeyMasked"));
            case UPGRADE_API_QUOTA -> "应用 %s 的配额扩容已生效。当前 QPS 上限 %s，每日调用上限 %s。"
                    .formatted(execResult.get("appId"), execResult.get("qpsLimit"), execResult.get("dailyLimit"));
            default -> throw new IllegalStateException("Unsupported approval");
        };
        TicketMessage notice = messageService.insertNextSeqMessage(tenantId, ticket.getId(), "SYSTEM", null,
                "PUBLIC", receipt, null, toJson(Map.of("approvalRequestId", approval.getId(),
                        "approvalDecision", "EXECUTED", "toolName", approval.getToolName())));
        ticketMapper.touchOnMessage(tenantId, ticket.getId(), false, null);
        realtimePublisher.publishMessage(notice, ticket.getCustomerId());
        toolExecutedCounter.increment();

        TicketEventLog eventLog = recordEvent(
                tenantId,
                ticket.getId(),
                "TOOL_EXECUTED",
                "AI",
                approval.getReviewerId(),
                Map.of(
                        "approvalRequestId", approval.getId(),
                        "toolName", toolDef.getToolName(),
                        "idempotencyKey", approval.getIdempotencyKey(),
                        "result", execResult
                )
        );
        Ticket refreshedTicket = ticketMapper.findByTenantAndId(tenantId, ticket.getId());
        realtimePublisher.publishAgentEventLog(eventLog);
        realtimePublisher.publishTicketUpdated(refreshedTicket, "TOOL_EXECUTED");
        realtimePublisher.publishQueueAlert(tenantId, ticket.getId(), "APPROVAL_UPDATED", Map.of(
                "approvalRequestId", approval.getId(),
                "toolName", approval.getToolName(),
                "status", "EXECUTED"
        ));

        return new ToolExecutionResponse(true, false, execResult, true);
    }

    private Map<String, Object> validateAndNormalizeL2Args(
            Long tenantId,
            Ticket ticket,
            ToolDefinition toolDef,
            Map<String, Object> rawArgs
    ) {
        Map<String, Object> args = rawArgs == null ? Map.of() : rawArgs;
        Map<String, Object> normalized = new LinkedHashMap<>();

        if (toolDef == ToolDefinition.REFUND_ORDER) {
            String orderNo = requireNonBlank(args.get("orderNo"), "orderNo 不能为空");
            long amountCents = requireLong(args.get("amountCents"), "amountCents 必须为正整数");
            String reason = requireNonBlank(args.get("reason"), "reason 不能为空");
            if (amountCents <= 0) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "退款金额 amountCents 必须大于 0");
            }
            MockOrder order = orderMapper.findByTenantCustomerAndOrderNo(tenantId, ticket.getCustomerId(), orderNo);
            if (order == null) {
                throw new BusinessException(ErrorCode.FORBIDDEN, "无权操作该订单或订单不属于当前客户: " + orderNo);
            }
            if (!"PAID".equals(order.getStatus()) && !"REFUND_PENDING".equals(order.getStatus())) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "当前订单状态不允许退款: " + order.getStatus());
            }
            long refundable = order.getAmountCents() - order.getRefundAmountCents();
            if (amountCents > refundable) {
                throw new BusinessException(
                        ErrorCode.BAD_REQUEST,
                        "退款金额超出可退余额（申请 " + amountCents + " 分，剩余可退 " + refundable + " 分）"
                );
            }
            normalized.put("orderNo", orderNo);
            normalized.put("amountCents", amountCents);
            normalized.put("reason", reason);
            return normalized;
        }

        if (toolDef == ToolDefinition.RESET_API_KEY) {
            String appId = requireNonBlank(args.get("appId"), "appId 不能为空");
            String reason = requireNonBlank(args.get("reason"), "reason 不能为空");
            MockApiQuota quota = quotaMapper.findByTenantCustomerAndAppId(tenantId, ticket.getCustomerId(), appId);
            if (quota == null) {
                throw new BusinessException(ErrorCode.FORBIDDEN, "无权操作该应用或应用不属于当前客户: " + appId);
            }
            normalized.put("appId", appId);
            normalized.put("reason", reason);
            return normalized;
        }

        if (toolDef == ToolDefinition.UPGRADE_API_QUOTA) {
            String appId = requireNonBlank(args.get("appId"), "appId 不能为空");
            int addDailyLimit = optionalInt(args.get("addDailyLimit"), 0);
            int addQpsLimit = optionalInt(args.get("addQpsLimit"), 0);
            String reason = requireNonBlank(args.get("reason"), "reason 不能为空");
            if (addDailyLimit < 0 || addDailyLimit > MAX_ADD_DAILY_LIMIT) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "addDailyLimit 必须在 0~" + MAX_ADD_DAILY_LIMIT + " 之间");
            }
            if (addQpsLimit < 0 || addQpsLimit > MAX_ADD_QPS_LIMIT) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "addQpsLimit 必须在 0~" + MAX_ADD_QPS_LIMIT + " 之间");
            }
            if (addDailyLimit == 0 && addQpsLimit == 0) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "addDailyLimit 与 addQpsLimit 至少其一大于 0");
            }
            MockApiQuota quota = quotaMapper.findByTenantCustomerAndAppId(tenantId, ticket.getCustomerId(), appId);
            if (quota == null) {
                throw new BusinessException(ErrorCode.FORBIDDEN, "无权操作该应用或应用不属于当前客户: " + appId);
            }
            normalized.put("appId", appId);
            normalized.put("addDailyLimit", addDailyLimit);
            normalized.put("addQpsLimit", addQpsLimit);
            normalized.put("reason", reason);
            return normalized;
        }

        throw new BusinessException(ErrorCode.BAD_REQUEST, "不支持的 L2 工具: " + toolDef.getToolName());
    }

    private Map<String, Object> performRefundOrder(Long tenantId, Ticket ticket, Map<String, Object> args) {
        String orderNo = requireNonBlank(args.get("orderNo"), "orderNo 不能为空");
        long amountCents = requireLong(args.get("amountCents"), "amountCents 必须为正整数");
        String reason = requireNonBlank(args.get("reason"), "reason 不能为空");

        MockOrder lockedOrder = orderMapper.findByTenantCustomerAndOrderNoForUpdate(tenantId, ticket.getCustomerId(), orderNo);
        if (lockedOrder == null) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "无权操作该订单或订单不属于当前客户: " + orderNo);
        }
        if (!"PAID".equals(lockedOrder.getStatus()) && !"REFUND_PENDING".equals(lockedOrder.getStatus())) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "当前订单状态不允许退款: " + lockedOrder.getStatus());
        }
        long refundable = lockedOrder.getAmountCents() - lockedOrder.getRefundAmountCents();
        if (amountCents <= 0 || amountCents > refundable) {
            throw new BusinessException(
                    ErrorCode.BAD_REQUEST,
                    "退款金额超出可退余额（申请 " + amountCents + " 分，剩余可退 " + refundable + " 分）"
            );
        }

        long newRefundedTotal = lockedOrder.getRefundAmountCents() + amountCents;
        String nextStatus = (newRefundedTotal >= lockedOrder.getAmountCents()) ? "REFUNDED" : "REFUND_PENDING";
        orderMapper.applyRefund(tenantId, lockedOrder.getId(), amountCents, nextStatus);

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("orderNo", lockedOrder.getOrderNo());
        res.put("productName", lockedOrder.getProductName());
        res.put("refundedThisTimeCents", amountCents);
        res.put("refundAmountCents", newRefundedTotal);
        res.put("totalAmountCents", lockedOrder.getAmountCents());
        res.put("orderStatus", nextStatus);
        res.put("reason", reason);
        return res;
    }

    private Map<String, Object> performResetApiKey(Long tenantId, Ticket ticket, Map<String, Object> args) {
        String appId = requireNonBlank(args.get("appId"), "appId 不能为空");
        String reason = requireNonBlank(args.get("reason"), "reason 不能为空");

        MockApiQuota lockedQuota = quotaMapper.findByTenantCustomerAndAppIdForUpdate(tenantId, ticket.getCustomerId(), appId);
        if (lockedQuota == null) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "无权操作该应用或应用不属于当前客户: " + appId);
        }

        byte[] rand = new byte[2];
        SECURE_RANDOM.nextBytes(rand);
        String newMaskedKey = "yf_live_****" + HexFormat.of().formatHex(rand);
        quotaMapper.resetApiKey(tenantId, lockedQuota.getId(), newMaskedKey);

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("appId", lockedQuota.getAppId());
        res.put("previousKeyVersion", lockedQuota.getKeyVersion());
        res.put("keyVersion", lockedQuota.getKeyVersion() + 1);
        res.put("apiKeyMasked", newMaskedKey);
        res.put("reason", reason);
        return res;
    }

    private Map<String, Object> performUpgradeApiQuota(Long tenantId, Ticket ticket, Map<String, Object> args) {
        String appId = requireNonBlank(args.get("appId"), "appId 不能为空");
        int addDailyLimit = optionalInt(args.get("addDailyLimit"), 0);
        int addQpsLimit = optionalInt(args.get("addQpsLimit"), 0);
        String reason = requireNonBlank(args.get("reason"), "reason 不能为空");

        MockApiQuota lockedQuota = quotaMapper.findByTenantCustomerAndAppIdForUpdate(tenantId, ticket.getCustomerId(), appId);
        if (lockedQuota == null) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "无权操作该应用或应用不属于当前客户: " + appId);
        }
        quotaMapper.upgradeQuota(tenantId, lockedQuota.getId(), addDailyLimit, addQpsLimit);

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("appId", lockedQuota.getAppId());
        res.put("addDailyLimit", addDailyLimit);
        res.put("addQpsLimit", addQpsLimit);
        res.put("dailyLimit", lockedQuota.getDailyLimit() + addDailyLimit);
        res.put("qpsLimit", lockedQuota.getQpsLimit() + addQpsLimit);
        res.put("reason", reason);
        return res;
    }

    private void transitionTicketToWaitingApproval(Long tenantId, Ticket ticket) {
        String current = ticket.getStatus();
        if (TicketStateMachine.WAITING_APPROVAL.equals(current)) {
            return;
        }
        if (TicketStateMachine.NEW.equals(current)) {
            stateMachine.validateTransition(current, TicketStateMachine.AI_HANDLING);
            ticketMapper.updateStatus(tenantId, ticket.getId(), TicketStateMachine.AI_HANDLING);
            current = TicketStateMachine.AI_HANDLING;
        }
        if (stateMachine.canTransition(current, TicketStateMachine.WAITING_APPROVAL)) {
            ticketMapper.updateStatus(tenantId, ticket.getId(), TicketStateMachine.WAITING_APPROVAL);
        }
    }

    private Map<String, Object> orderToMap(MockOrder order) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("orderNo", order.getOrderNo());
        map.put("productName", order.getProductName());
        map.put("amountCents", order.getAmountCents());
        map.put("refundAmountCents", order.getRefundAmountCents());
        map.put("refundableCents", Math.max(0L, order.getAmountCents() - order.getRefundAmountCents()));
        map.put("currency", order.getCurrency());
        map.put("status", order.getStatus());
        map.put("invoiceNo", order.getInvoiceNo());
        return map;
    }

    private Map<String, Object> quotaToMap(MockApiQuota quota) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("appId", quota.getAppId());
        map.put("planTier", quota.getPlanTier());
        map.put("dailyLimit", quota.getDailyLimit());
        map.put("dailyUsed", quota.getDailyUsed());
        map.put("qpsLimit", quota.getQpsLimit());
        map.put("apiKeyMasked", quota.getApiKeyMasked());
        map.put("keyVersion", quota.getKeyVersion());
        map.put("status", quota.getStatus());
        return map;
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

    private boolean constantTimeEquals(String expected, String actual) {
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                actual.getBytes(StandardCharsets.UTF_8)
        );
    }

    private String trimToNull(Object val) {
        if (val == null) {
            return null;
        }
        String s = String.valueOf(val).trim();
        return s.isEmpty() ? null : s;
    }

    private String requireNonBlank(Object val, String message) {
        String s = trimToNull(val);
        if (s == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, message);
        }
        return s;
    }

    private long requireLong(Object val, String message) {
        if (val instanceof Number num) {
            return num.longValue();
        }
        if (val != null) {
            try {
                return Long.parseLong(String.valueOf(val).trim());
            } catch (NumberFormatException ignored) {
                // fall through
            }
        }
        throw new BusinessException(ErrorCode.BAD_REQUEST, message);
    }

    private int optionalInt(Object val, int defaultValue) {
        if (val == null) {
            return defaultValue;
        }
        if (val instanceof Number num) {
            return num.intValue();
        }
        try {
            return Integer.parseInt(String.valueOf(val).trim());
        } catch (NumberFormatException ex) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "参数必须为整数: " + val);
        }
    }

    private String toJson(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (JsonProcessingException ex) {
            return "{}";
        }
    }

    private Map<String, Object> parseJsonObject(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<>() {
            });
        } catch (Exception ex) {
            return Map.of();
        }
    }

    public record ExecuteToolCommand(
            Long ticketId,
            String toolName,
            Map<String, Object> args,
            Long approvalRequestId,
            String approvalToken,
            String idempotencyKey
    ) {
    }

    public record CreateApprovalCommand(
            Long ticketId,
            String threadId,
            String toolName,
            Map<String, Object> args,
            String idempotencyKey,
            String summary
    ) {
    }

    private static String yuan(Object cents) {
        return java.math.BigDecimal.valueOf(((Number) cents).longValue(), 2).toPlainString();
    }

    public record ToolExecutionResponse(
            boolean executed,
            boolean idempotentHit,
            Map<String, Object> result,
            boolean notificationHandledByJava
    ) {
    }
}
