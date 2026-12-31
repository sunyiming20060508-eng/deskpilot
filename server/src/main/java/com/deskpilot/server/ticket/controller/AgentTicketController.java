package com.deskpilot.server.ticket.controller;

import com.deskpilot.server.ai.domain.AiTraceSpan;
import com.deskpilot.server.ai.mapper.AiTraceSpanMapper;
import com.deskpilot.server.common.api.ApiResponse;
import com.deskpilot.server.common.exception.BusinessException;
import com.deskpilot.server.common.exception.ErrorCode;
import com.deskpilot.server.security.TenantContext;
import com.deskpilot.server.ticket.domain.Ticket;
import com.deskpilot.server.ticket.domain.TicketMessage;
import com.deskpilot.server.ticket.mapper.TicketMapper;
import com.deskpilot.server.ticket.service.TicketMessageService;
import com.deskpilot.server.ticket.service.TicketOperationsService;
import com.deskpilot.server.ticket.service.TicketService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/agent/tickets")
public class AgentTicketController {

    private final TicketService ticketService;
    private final TicketMessageService messageService;
    private final TicketMapper ticketMapper;
    private final AiTraceSpanMapper traceSpanMapper;
    private final TicketOperationsService operationsService;

    public AgentTicketController(
            TicketService ticketService,
            TicketMessageService messageService,
            TicketMapper ticketMapper,
            AiTraceSpanMapper traceSpanMapper,
            TicketOperationsService operationsService
    ) {
        this.ticketService = ticketService;
        this.messageService = messageService;
        this.ticketMapper = ticketMapper;
        this.traceSpanMapper = traceSpanMapper;
        this.operationsService = operationsService;
    }

    @GetMapping
    public ApiResponse<TicketService.TicketPageResponse> listQueue(
            @RequestParam(defaultValue = "ALL") String tab,
            @RequestParam(required = false) Long handoverFrom,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String priority,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return ApiResponse.ok(ticketService.listAgentTickets(tab, status, priority, keyword, page, size, handoverFrom));
    }

    @GetMapping("/{id}")
    public ApiResponse<TicketService.AgentTicketDetailResponse> getDetail(@PathVariable Long id) {
        return ApiResponse.ok(ticketService.getAgentTicketDetail(id));
    }

    @GetMapping("/{id}/messages")
    public ApiResponse<List<TicketMessage>> listMessages(
            @PathVariable Long id,
            @RequestParam(defaultValue = "0") long afterSeq
    ) {
        return ApiResponse.ok(messageService.listAgentMessages(id, afterSeq));
    }

    @GetMapping("/{id}/traces")
    public ApiResponse<List<AiTraceSpan>> listTraces(@PathVariable Long id) {
        Long tenantId = TenantContext.requireTenantId();
        if (ticketMapper.findByTenantAndId(tenantId, id) == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "工单不存在或不属于当前租户");
        }
        return ApiResponse.ok(traceSpanMapper.findByTenantAndTicket(tenantId, id));
    }

    @PostMapping("/{id}/messages")
    public ApiResponse<TicketMessage> sendMessage(
            @PathVariable Long id,
            @Valid @RequestBody SendAgentMessageRequest request,
            @RequestHeader(value = "X-Client-Request-Id", required = false) String headerRequestId
    ) {
        String reqId = (headerRequestId != null && !headerRequestId.isBlank()) ? headerRequestId : request.clientRequestId();
        return ApiResponse.ok(messageService.sendAgentMessage(
                id,
                request.visibility(),
                request.content(),
                Boolean.TRUE.equals(request.waitCustomer()),
                reqId
        ));
    }

    @PostMapping("/{id}/claim")
    public ApiResponse<Ticket> claim(
            @PathVariable Long id,
            @Valid @RequestBody ClaimTicketRequest request
    ) {
        return ApiResponse.ok(ticketService.claimTicket(id, request.version()));
    }

    @PostMapping("/{id}/takeover")
    public ApiResponse<Ticket> takeover(@PathVariable Long id) {
        return ApiResponse.ok(ticketService.takeoverTicket(id));
    }

    @PostMapping("/{id}/transfer")
    public ApiResponse<Ticket> transfer(
            @PathVariable Long id,
            @Valid @RequestBody TransferTicketRequest request
    ) {
        return ApiResponse.ok(ticketService.transferTicket(
                id, request.targetSkillGroupId(), request.targetAssigneeId(), request.reason(), request.expectedAssigneeId()
        ));
    }

    @PatchMapping("/{id}/meta")
    public ApiResponse<Ticket> updateMeta(
            @PathVariable Long id,
            @Valid @RequestBody UpdateTicketMetaRequest request
    ) {
        return ApiResponse.ok(ticketService.updateTicketMeta(id, request.priority(), request.tags()));
    }

    @PostMapping("/{id}/resolve")
    public ApiResponse<Ticket> resolve(
            @PathVariable Long id,
            @RequestBody(required = false) ResolveTicketRequest request
    ) {
        return ApiResponse.ok(ticketService.resolveTicket(id, request == null ? null : request.resolutionNote()));
    }

    @PostMapping("/{id}/close")
    public ApiResponse<Ticket> close(
            @PathVariable Long id,
            @RequestBody(required = false) CloseTicketRequest request
    ) {
        return ApiResponse.ok(ticketService.closeAgentTicket(id, request == null ? null : request.closeReason()));
    }

    @PostMapping("/batch-transfer")
    public ApiResponse<Map<String, Object>> batchTransfer(@RequestBody BatchTransferRequest request) {
        return ApiResponse.ok(operationsService.batchTransferTickets(
                request.ticketIds(),
                request.targetSkillGroupId(),
                request.targetAssigneeId(),
                request.reason(),
                request.handoverNote(), request.expectedAssigneeId()
        ));
    }

    @PostMapping("/{id}/read")
    public ApiResponse<Map<String, Object>> markRead(
            @PathVariable Long id,
            @RequestBody(required = false) MarkReadRequest request
    ) {
        return ApiResponse.ok(operationsService.markTicketRead(
                id, request == null ? null : request.lastReadMessageSeq(), false
        ));
    }

    @GetMapping("/unread-counts")
    public ApiResponse<Map<Long, Integer>> unreadCounts(@RequestParam List<Long> ticketIds) {
        return ApiResponse.ok(operationsService.countUnreadByTicketIds(ticketIds, false));
    }

    public record BatchTransferRequest(
            List<Long> ticketIds,
            Long targetSkillGroupId,
            Long targetAssigneeId,
            String reason,
            String handoverNote,
            Long expectedAssigneeId
    ) {
    }

    public record MarkReadRequest(Long lastReadMessageSeq) {
    }

    public record SendAgentMessageRequest(
            @NotBlank(message = "消息可见性不能为空") @Size(max = 32, message = "可见性长度非法") String visibility,
            @NotBlank(message = "消息内容不能为空") @Size(max = 20000, message = "消息内容不能超过 20000 字符") String content,
            Boolean waitCustomer,
            @Size(max = 128, message = "clientRequestId 长度非法") String clientRequestId
    ) {
    }

    public record ClaimTicketRequest(
            @NotNull(message = "乐观锁版本号 version 不能为空") Long version
    ) {
    }

    public record TransferTicketRequest(
            @NotNull(message = "目标技能组不能为空") Long targetSkillGroupId,
            Long targetAssigneeId,
            @Size(max = 1000, message = "转派原因不能超过 1000 字符") String reason,
            Long expectedAssigneeId
    ) {
    }

    public record ResolveTicketRequest(
            @Size(max = 1000, message = "解决说明不能超过 1000 字符") String resolutionNote
    ) {
    }

    public record CloseTicketRequest(
            @Size(max = 1000, message = "关单原因不能超过 1000 字符") String closeReason
    ) {
    }

    public record UpdateTicketMetaRequest(
            @Size(max = 16, message = "优先级长度非法") String priority,
            List<String> tags
    ) {
    }
}
