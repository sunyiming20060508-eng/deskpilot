package com.deskpilot.server.tool.service;

import com.deskpilot.server.ai.client.AiEngineInternalClient;
import com.deskpilot.server.common.exception.BusinessException;
import com.deskpilot.server.common.exception.ErrorCode;
import com.deskpilot.server.realtime.TicketRealtimePublisher;
import com.deskpilot.server.security.TenantContext;
import com.deskpilot.server.security.TenantPrincipal;
import com.deskpilot.server.ticket.domain.Ticket;
import com.deskpilot.server.ticket.domain.TicketEventLog;
import com.deskpilot.server.ticket.domain.TicketMessage;
import com.deskpilot.server.ticket.mapper.TicketEventLogMapper;
import com.deskpilot.server.ticket.mapper.TicketMapper;
import com.deskpilot.server.ticket.mapper.TicketMessageMapper;
import com.deskpilot.server.ticket.service.TicketMessageService;
import com.deskpilot.server.ticket.service.TicketRecoveryService;
import com.deskpilot.server.ticket.service.TicketStateMachine;
import com.deskpilot.server.tool.domain.ToolApprovalRequest;
import com.deskpilot.server.tool.mapper.ToolApprovalRequestMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

@Service
public class ApprovalWorkflowService {

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final ToolApprovalRequestMapper approvalMapper;
    private final TicketMapper ticketMapper;
    private final TicketMessageMapper messageMapper;
    private final TicketMessageService messageService;
    private final TicketRecoveryService ticketRecoveryService;
    private final TicketEventLogMapper eventLogMapper;
    private final TicketRealtimePublisher realtimePublisher;
    private final AiEngineInternalClient aiEngineClient;
    private final TransactionTemplate transactionTemplate;
    private final ObjectMapper objectMapper;

    public ApprovalWorkflowService(
            ToolApprovalRequestMapper approvalMapper,
            TicketMapper ticketMapper,
            TicketMessageMapper messageMapper,
            TicketMessageService messageService,
            TicketRecoveryService ticketRecoveryService,
            TicketEventLogMapper eventLogMapper,
            TicketRealtimePublisher realtimePublisher,
            AiEngineInternalClient aiEngineClient,
            TransactionTemplate transactionTemplate,
            ObjectMapper objectMapper
    ) {
        this.approvalMapper = approvalMapper;
        this.ticketMapper = ticketMapper;
        this.messageMapper = messageMapper;
        this.messageService = messageService;
        this.ticketRecoveryService = ticketRecoveryService;
        this.eventLogMapper = eventLogMapper;
        this.realtimePublisher = realtimePublisher;
        this.aiEngineClient = aiEngineClient;
        this.transactionTemplate = transactionTemplate;
        this.objectMapper = objectMapper;
    }

    public List<ToolApprovalRequest> listApprovals(String status, Long ticketId) {
        Long tenantId = TenantContext.requireTenantId();
        String normalizedStatus = (status == null || status.isBlank()) ? null : status.trim().toUpperCase();
        return approvalMapper.listByTenant(tenantId, normalizedStatus, ticketId);
    }

    public ApprovalDecisionResponse approve(Long approvalId, String comment) {
        TenantPrincipal principal = TenantContext.require();
        String normalizedComment = comment == null ? "" : comment.trim();

        // Phase 1: Commit approval state & generate one-time approval_token in DB transaction
        ApprovedTxResult txResult = transactionTemplate.execute(txStatus -> {
            ToolApprovalRequest locked = approvalMapper.findByTenantAndIdForUpdate(principal.tenantId(), approvalId);
            if (locked == null) {
                throw new BusinessException(ErrorCode.NOT_FOUND, "审批单不存在或不属于当前租户");
            }
            if (!"PENDING".equals(locked.getStatus())) {
                throw new BusinessException(ErrorCode.CONFLICT, "审批单当前状态不可批准: " + locked.getStatus());
            }

            String token = generateSecureToken();
            int updated = approvalMapper.markApproved(
                    principal.tenantId(), approvalId, principal.userId(), normalizedComment, token
            );
            if (updated != 1) {
                throw new BusinessException(ErrorCode.CONFLICT, "审批单已被其他人处理，请刷新");
            }

            TicketEventLog eventLog = recordEvent(
                    principal.tenantId(),
                    locked.getTicketId(),
                    "APPROVAL_APPROVED",
                    principal.role().name(),
                    principal.userId(),
                    Map.of(
                            "approvalRequestId", approvalId,
                            "toolName", locked.getToolName(),
                            "comment", normalizedComment
                    )
            );
            realtimePublisher.publishAgentEventLog(eventLog);
            realtimePublisher.publishQueueAlert(principal.tenantId(), locked.getTicketId(), "APPROVAL_UPDATED", Map.of(
                    "approvalRequestId", approvalId,
                    "toolName", locked.getToolName(),
                    "status", "APPROVED"
            ));
            return new ApprovedTxResult(locked.getThreadId(), token);
        });

        assert txResult != null;

        // Phase 2 (after commit): Call Python HITL resume with HMAC
        AiEngineInternalClient.ResumeHitlResult resume = aiEngineClient.resumeHitl(
                principal.tenantId(),
                txResult.threadId(),
                approvalId,
                "APPROVED",
                txResult.approvalToken(),
                normalizedComment
        );

        ToolApprovalRequest latest = approvalMapper.findByTenantAndId(principal.tenantId(), approvalId);
        return executionState(latest, resume.resumed());
    }

    private ApprovalDecisionResponse executionState(ToolApprovalRequest approval, boolean resumed) {
        boolean executed = "EXECUTED".equals(approval.getStatus());
        boolean written = executed && messageMapper.countApprovalDecisionMessage(approval.getTenantId(),
                approval.getTicketId(), approval.getId().toString(), "EXECUTED") > 0;
        String hint = !executed ? "审批已通过，等待执行，可重试恢复"
                : written ? "审批已通过并执行，结果消息已写入（待客户查看）" : "已执行，未找到结果通知，请核对工单";
        return new ApprovalDecisionResponse(approval, !executed, hint, approval.getStatus(), resumed, written);
    }

    public ApprovalDecisionResponse retryResume(Long approvalId) {
        TenantPrincipal principal = TenantContext.require();
        ToolApprovalRequest existing = approvalMapper.findByTenantAndId(principal.tenantId(), approvalId);
        if (existing == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "审批单不存在或不属于当前租户");
        }
        if ("EXECUTED".equals(existing.getStatus())) {
            return executionState(existing, false);
        }
        if (!"APPROVED".equals(existing.getStatus())) {
            throw new BusinessException(ErrorCode.CONFLICT, "仅 APPROVED 状态的审批单支持重试恢复执行，当前状态: " + existing.getStatus());
        }

        AiEngineInternalClient.ResumeHitlResult resume = aiEngineClient.resumeHitl(
                principal.tenantId(),
                existing.getThreadId(),
                approvalId,
                "APPROVED",
                existing.getApprovalToken(),
                existing.getReviewComment()
        );

        ToolApprovalRequest latest = approvalMapper.findByTenantAndId(principal.tenantId(), approvalId);
        return executionState(latest, resume.resumed());
    }

    public ApprovalDecisionResponse reject(Long approvalId, String comment) {
        TenantPrincipal principal = TenantContext.require();
        String normalizedComment = (comment == null || comment.isBlank()) ? "主管驳回该高危操作申请" : comment.trim();

        RejectTxResult txResult = transactionTemplate.execute(txStatus -> {
            ToolApprovalRequest locked = approvalMapper.findByTenantAndIdForUpdate(principal.tenantId(), approvalId);
            if (locked == null) {
                throw new BusinessException(ErrorCode.NOT_FOUND, "审批单不存在或不属于当前租户");
            }
            if (!"PENDING".equals(locked.getStatus())) {
                throw new BusinessException(ErrorCode.CONFLICT, "审批单当前状态不可驳回: " + locked.getStatus());
            }

            int updated = approvalMapper.markRejected(
                    principal.tenantId(), approvalId, principal.userId(), normalizedComment
            );
            if (updated != 1) {
                throw new BusinessException(ErrorCode.CONFLICT, "审批单已被其他人处理，请刷新");
            }

            Long lockedTicketId = ticketMapper.lockByTenantAndId(principal.tenantId(), locked.getTicketId());
            boolean customerMsgWritten = false;
            if (lockedTicketId != null) {
                Ticket ticket = ticketMapper.findByTenantAndId(principal.tenantId(), locked.getTicketId());
                if (ticket != null && TicketStateMachine.WAITING_APPROVAL.equals(ticket.getStatus())) {
                    ticketRecoveryService.recoverAfterApproval(ticket, false);
                }

                int existingNotice = messageMapper.countApprovalDecisionMessage(
                        principal.tenantId(),
                        locked.getTicketId(),
                        String.valueOf(approvalId),
                        "REJECTED"
                );
                if (existingNotice == 0) {
                    String standardCustomerMsg =
                            "很抱歉，您的业务操作申请（" + locked.getToolName() + "）未通过审批，系统未执行任何资金或配置变更。"
                                    + "工单已转交人工客服跟进，如需补充材料请直接回复本工单。";
                    TicketMessage sysMsg = messageService.insertNextSeqMessage(
                            principal.tenantId(),
                            locked.getTicketId(),
                            "SYSTEM",
                            null,
                            "PUBLIC",
                            standardCustomerMsg,
                            null,
                            toJson(Map.of(
                                    "approvalRequestId", String.valueOf(approvalId),
                                    "approvalDecision", "REJECTED",
                                    "toolName", locked.getToolName()
                            ))
                    );
                    ticketMapper.touchOnMessage(principal.tenantId(), locked.getTicketId(), false, null);
                    realtimePublisher.publishMessage(sysMsg, ticket.getCustomerId());
                }
                customerMsgWritten = true;

                Ticket refreshed = ticketMapper.findByTenantAndId(principal.tenantId(), locked.getTicketId());
                if (refreshed != null) {
                    realtimePublisher.publishTicketUpdated(refreshed, "APPROVAL_REJECTED");
                }
            }

            TicketEventLog eventLog = recordEvent(
                    principal.tenantId(),
                    locked.getTicketId(),
                    "APPROVAL_REJECTED",
                    principal.role().name(),
                    principal.userId(),
                    Map.of(
                            "approvalRequestId", approvalId,
                            "toolName", locked.getToolName(),
                            "comment", normalizedComment,
                            "customerMessageWritten", customerMsgWritten
                    )
            );
            realtimePublisher.publishAgentEventLog(eventLog);
            realtimePublisher.publishQueueAlert(principal.tenantId(), locked.getTicketId(), "APPROVAL_UPDATED", Map.of(
                    "approvalRequestId", approvalId,
                    "toolName", locked.getToolName(),
                    "status", "REJECTED"
            ));
            return new RejectTxResult(locked.getThreadId(), customerMsgWritten);
        });

        assert txResult != null;
        AiEngineInternalClient.ResumeHitlResult resume = aiEngineClient.resumeHitl(
                principal.tenantId(),
                txResult.threadId(),
                approvalId,
                "REJECTED",
                null,
                normalizedComment
        );

        ToolApprovalRequest latest = approvalMapper.findByTenantAndId(principal.tenantId(), approvalId);
        String msg = resume.resumed()
                ? "已驳回申请，客户结果消息已写入（待客户查看），审批流程已同步结束"
                : "已驳回申请，客户结果消息已写入（待客户查看），AI 检查点待恢复同步";
        return new ApprovalDecisionResponse(
                latest,
                !resume.resumed(),
                msg,
                "REJECTED",
                resume.resumed(),
                txResult.customerMessageWritten()
        );
    }

    private String generateSecureToken() {
        byte[] bytes = new byte[32];
        SECURE_RANDOM.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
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

    private String toJson(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (JsonProcessingException ex) {
            return "{}";
        }
    }

    private record ApprovedTxResult(String threadId, String approvalToken) {
    }

    private record RejectTxResult(String threadId, boolean customerMessageWritten) {
    }

    public record ApprovalDecisionResponse(
            ToolApprovalRequest approval,
            boolean resumePending,
            String resumeMessage,
            String decisionStatus,
            boolean workflowResumed,
            boolean customerMessageWritten
    ) {
    }
}
