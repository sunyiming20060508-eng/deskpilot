package com.deskpilot.server.ticket.controller;

import com.deskpilot.server.common.api.ApiResponse;
import com.deskpilot.server.ticket.domain.Ticket;
import com.deskpilot.server.ticket.domain.TicketMessage;
import com.deskpilot.server.ticket.service.TicketMessageService;
import com.deskpilot.server.ticket.service.TicketOperationsService;
import com.deskpilot.server.ticket.service.TicketService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.GetMapping;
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
@RequestMapping("/api/v1/portal/tickets")
public class PortalTicketController {

    private final TicketService ticketService;
    private final TicketMessageService messageService;
    private final TicketOperationsService operationsService;

    public PortalTicketController(
            TicketService ticketService,
            TicketMessageService messageService,
            TicketOperationsService operationsService
    ) {
        this.ticketService = ticketService;
        this.messageService = messageService;
        this.operationsService = operationsService;
    }

    @PostMapping
    public ApiResponse<Ticket> createTicket(
            @Valid @RequestBody CreateTicketRequest request,
            @RequestHeader(value = "X-Client-Request-Id", required = false) String headerRequestId
    ) {
        String reqId = (headerRequestId != null && !headerRequestId.isBlank()) ? headerRequestId : request.clientRequestId();
        return ApiResponse.ok(ticketService.createPortalTicket(
                request.title(),
                request.description(),
                request.category(),
                request.priority(),
                Boolean.TRUE.equals(request.requestHuman()),
                reqId
        ));
    }

    @GetMapping
    public ApiResponse<TicketService.TicketPageResponse> listTickets(
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return ApiResponse.ok(ticketService.listPortalTickets(status, page, size));
    }

    @GetMapping("/{id}")
    public ApiResponse<Ticket> getTicket(@PathVariable Long id) {
        return ApiResponse.ok(ticketService.getPortalTicket(id));
    }

    @GetMapping("/{id}/messages")
    public ApiResponse<List<TicketMessage>> listMessages(
            @PathVariable Long id,
            @RequestParam(defaultValue = "0") long afterSeq
    ) {
        return ApiResponse.ok(messageService.listCustomerMessages(id, afterSeq));
    }

    @PostMapping("/{id}/messages")
    public ApiResponse<TicketMessage> sendMessage(
            @PathVariable Long id,
            @Valid @RequestBody SendCustomerMessageRequest request,
            @RequestHeader(value = "X-Client-Request-Id", required = false) String headerRequestId
    ) {
        String reqId = (headerRequestId != null && !headerRequestId.isBlank()) ? headerRequestId : request.clientRequestId();
        return ApiResponse.ok(messageService.sendCustomerMessage(id, request.content(), reqId));
    }

    @PostMapping("/{id}/reopen")
    public ApiResponse<Ticket> reopen(@PathVariable Long id) {
        return ApiResponse.ok(ticketService.reopenPortalTicket(id));
    }

    @PostMapping("/{id}/close")
    public ApiResponse<Ticket> close(@PathVariable Long id) {
        return ApiResponse.ok(ticketService.closePortalTicket(id));
    }

    @PostMapping("/{id}/csat")
    public ApiResponse<Ticket> submitCsat(
            @PathVariable Long id,
            @Valid @RequestBody SubmitCsatRequest request
    ) {
        return ApiResponse.ok(ticketService.submitPortalCsat(id, request.score(), request.comment()));
    }

    @PostMapping("/{id}/read")
    public ApiResponse<Map<String, Object>> markRead(
            @PathVariable Long id,
            @RequestBody(required = false) MarkReadRequest request
    ) {
        return ApiResponse.ok(operationsService.markTicketRead(
                id, request == null ? null : request.lastReadMessageSeq(), true
        ));
    }

    @GetMapping("/unread-counts")
    public ApiResponse<Map<Long, Integer>> unreadCounts(@RequestParam List<Long> ticketIds) {
        return ApiResponse.ok(operationsService.countUnreadByTicketIds(ticketIds, true));
    }

    public record MarkReadRequest(Long lastReadMessageSeq) {
    }

    public record CreateTicketRequest(
            @NotBlank(message = "工单标题不能为空") @Size(max = 200, message = "工单标题不能超过 200 字符") String title,
            @NotBlank(message = "问题描述不能为空") @Size(max = 20000, message = "问题描述不能超过 20000 字符") String description,
            @NotBlank(message = "工单分类不能为空") @Size(max = 64, message = "工单分类不能超过 64 字符") String category,
            @Size(max = 16, message = "优先级长度非法") String priority,
            Boolean requestHuman,
            @Size(max = 128, message = "clientRequestId 长度非法") String clientRequestId
    ) {
    }

    public record SendCustomerMessageRequest(
            @NotBlank(message = "消息内容不能为空") @Size(max = 20000, message = "消息内容不能超过 20000 字符") String content,
            @Size(max = 128, message = "clientRequestId 长度非法") String clientRequestId
    ) {
    }

    public record SubmitCsatRequest(
            @NotNull(message = "评分不能为空")
            @Min(value = 1, message = "评分不能小于 1")
            @Max(value = 5, message = "评分不能大于 5")
            Integer score,
            @Size(max = 1000, message = "评价内容不能超过 1000 字符") String comment
    ) {
    }
}
