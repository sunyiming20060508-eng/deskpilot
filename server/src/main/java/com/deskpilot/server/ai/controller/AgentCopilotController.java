package com.deskpilot.server.ai.controller;

import com.deskpilot.server.ai.client.AiEngineInternalClient;
import com.deskpilot.server.common.exception.BusinessException;
import com.deskpilot.server.common.exception.ErrorCode;
import com.deskpilot.server.config.DeskPilotProperties;
import com.deskpilot.server.security.TenantContext;
import com.deskpilot.server.ticket.domain.Ticket;
import com.deskpilot.server.ticket.domain.TicketMessage;
import com.deskpilot.server.ticket.mapper.TicketMapper;
import com.deskpilot.server.ticket.mapper.TicketMessageMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/agent/tickets")
public class AgentCopilotController {

    private static final Logger log = LoggerFactory.getLogger(AgentCopilotController.class);

    private final TicketMapper ticketMapper;
    private final TicketMessageMapper messageMapper;
    private final AiEngineInternalClient aiEngineClient;
    private final DeskPilotProperties properties;
    private final ObjectMapper objectMapper;

    public AgentCopilotController(
            TicketMapper ticketMapper,
            TicketMessageMapper messageMapper,
            AiEngineInternalClient aiEngineClient,
            DeskPilotProperties properties,
            ObjectMapper objectMapper
    ) {
        this.ticketMapper = ticketMapper;
        this.messageMapper = messageMapper;
        this.aiEngineClient = aiEngineClient;
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    @PostMapping("/{ticketId}/copilot/draft/stream")
    public ResponseEntity<StreamingResponseBody> streamCopilotDraft(
            @PathVariable Long ticketId,
            @RequestBody(required = false) CopilotDraftRequest body
    ) {
        if (!properties.getDeployment().isCopilotDraftAllowed()) {
            throw new BusinessException(
                    ErrorCode.CONFLICT,
                    "当前部署模式(" + properties.getDeployment().getMode() + ")未启用 AI 坐席草稿能力"
            );
        }
        Long tenantId = TenantContext.requireTenantId();
        Ticket ticket = ticketMapper.findByTenantAndId(tenantId, ticketId);
        if (ticket == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "工单不存在或不属于当前租户");
        }

        List<TicketMessage> publicMessages = new ArrayList<>(messageMapper.findRecentPublicMessages(tenantId, ticketId, 10));
        java.util.Collections.reverse(publicMessages);
        List<Map<String, Object>> recentMessages = new ArrayList<>();
        for (TicketMessage m : publicMessages) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("msgSeq", m.getMsgSeq());
            item.put("senderType", m.getSenderType());
            item.put("senderName", m.getSenderName() == null ? m.getSenderType() : m.getSenderName());
            item.put("content", m.getContent());
            recentMessages.add(item);
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("tenantId", tenantId);
        payload.put("ticketId", ticket.getId());
        payload.put("ticketNo", ticket.getTicketNo());
        payload.put("title", ticket.getTitle());
        payload.put("description", ticket.getDescription());
        payload.put("category", ticket.getCategory());
        payload.put("priority", ticket.getPriority());
        payload.put("agentHint", body == null || body.agentHint() == null ? "" : body.agentHint().trim());
        payload.put("recentMessages", recentMessages);

        StreamingResponseBody stream = outputStream -> {
            try {
                HttpResponse<InputStream> upstream = aiEngineClient.openCopilotDraftStream(tenantId, payload);
                try (InputStream raw = upstream.body()) {
                    if (upstream.statusCode() < 200 || upstream.statusCode() >= 300) {
                        writeSseError(outputStream, "AI Copilot 引擎返回异常状态(" + upstream.statusCode() + ")，请稍后重试或手动编写回复");
                        return;
                    }
                    try (BufferedReader reader = new BufferedReader(
                            new InputStreamReader(raw, StandardCharsets.UTF_8))) {
                        String line;
                        while ((line = reader.readLine()) != null) {
                            try {
                                outputStream.write((line + "\n").getBytes(StandardCharsets.UTF_8));
                                if (line.isEmpty()) outputStream.flush();
                            } catch (IOException ex) {
                                log.debug("Copilot client disconnected for ticketId={}", ticketId);
                                return;
                            }
                        }
                        try {
                            outputStream.flush();
                        } catch (IOException ex) {
                            log.debug("Copilot client disconnected for ticketId={}", ticketId);
                            return;
                        }
                    }
                }
            } catch (Exception ex) {
                log.warn("Copilot SSE stream degraded for ticketId={}: {}", ticketId, ex.getMessage());
                writeSseError(outputStream, "AI Copilot 引擎暂时不可用，请稍后重试或手动编写回复");
            }
        };

        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("text/event-stream;charset=UTF-8"))
                .cacheControl(CacheControl.noCache())
                .header("X-Accel-Buffering", "no")
                .body(stream);
    }

    private void writeSseError(OutputStream outputStream, String message) {
        try {
            String data = objectMapper.writeValueAsString(Map.of("message", message));
            String frame = "event: error\ndata: " + data + "\n\n";
            outputStream.write(frame.getBytes(StandardCharsets.UTF_8));
            outputStream.flush();
        } catch (IOException ex) {
            log.debug("Copilot client disconnected while sending error", ex);
        }
    }

    public record CopilotDraftRequest(String agentHint) {
    }
}
