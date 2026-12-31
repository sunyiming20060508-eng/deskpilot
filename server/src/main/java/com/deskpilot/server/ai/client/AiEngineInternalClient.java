package com.deskpilot.server.ai.client;

import com.deskpilot.server.config.DeskPilotProperties;
import com.deskpilot.server.security.InternalHmacAuthFilter;
import com.deskpilot.server.security.InternalHmacSigner;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

@Component
public class AiEngineInternalClient {

    private static final Logger log = LoggerFactory.getLogger(AiEngineInternalClient.class);

    private final DeskPilotProperties properties;
    private final InternalHmacSigner hmacSigner;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public AiEngineInternalClient(
            DeskPilotProperties properties,
            InternalHmacSigner hmacSigner,
            ObjectMapper objectMapper
    ) {
        this.properties = properties;
        this.hmacSigner = hmacSigner;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(5))
                .build();
    }

    public ResumeHitlResult resumeHitl(
            Long tenantId,
            String threadId,
            Long approvalRequestId,
            String decision,
            String approvalToken,
            String comment
    ) {
        String path = "/internal/v1/hitl/resume";
        Map<String, Object> bodyMap = new LinkedHashMap<>();
        bodyMap.put("tenantId", tenantId);
        bodyMap.put("threadId", threadId);
        bodyMap.put("approvalRequestId", approvalRequestId);
        bodyMap.put("decision", decision);
        bodyMap.put("approvalToken", approvalToken);
        bodyMap.put("comment", comment == null ? "" : comment);

        try {
            HttpRequest request = buildSignedPostRequest(path, String.valueOf(tenantId), bodyMap,
                    Duration.ofSeconds(Math.max(10, properties.getAiEngine().getTriageTimeoutSeconds())), null);

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() >= 200 && response.statusCode() < 300) {
                Map<String, Object> data = parseJsonObject(response.body());
                return new ResumeHitlResult(true, String.valueOf(data.getOrDefault("status", "RESUMED")), "AI 恢复执行成功", data);
            }
            log.warn("AI Engine HITL resume returned HTTP {}: {}", response.statusCode(), response.body());
            return new ResumeHitlResult(false, "HTTP_" + response.statusCode(), "AI 引擎返回异常状态(" + response.statusCode() + ")，请稍后重试恢复", Map.of());
        } catch (Exception ex) {
            log.warn("AI Engine HITL resume failed for threadId={}: {}", threadId, ex.getMessage());
            return new ResumeHitlResult(false, "UNREACHABLE", "AI 引擎暂时不可达，审批状态已保留，可通过重试恢复继续执行", Map.of());
        }
    }

    public HttpResponse<InputStream> openCopilotDraftStream(Long tenantId, Map<String, Object> payload)
            throws IOException, InterruptedException {
        String path = "/internal/v1/copilot/draft/stream";
        HttpRequest request = buildSignedPostRequest(path, String.valueOf(tenantId), payload,
                Duration.ofSeconds(Math.max(20, properties.getAiEngine().getTriageTimeoutSeconds())), "text/event-stream");

        return httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());
    }

    public KbSyncResult syncKbDocument(Long tenantId, Long docId) {
        String path = "/internal/v1/kb/sync";
        Map<String, Object> bodyMap = new LinkedHashMap<>();
        if (tenantId != null) {
            bodyMap.put("tenantId", tenantId);
        }
        if (docId != null) {
            bodyMap.put("docId", docId);
        }
        try {
            HttpRequest request = buildSignedPostRequest(path, tenantId != null ? String.valueOf(tenantId) : "0", bodyMap,
                    Duration.ofSeconds(Math.max(docId == null ? 180 : 15, properties.getAiEngine().getTriageTimeoutSeconds())), null);

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() >= 200 && response.statusCode() < 300) {
                Map<String, Object> data = parseJsonObject(response.body());
                return new KbSyncResult(true, "向量索引同步成功", data);
            }
            log.warn("AI Engine KB sync returned HTTP {}: {}", response.statusCode(), response.body());
            return new KbSyncResult(false, "AI 引擎向量同步返回异常(" + response.statusCode() + ")", Map.of());
        } catch (Exception ex) {
            log.warn("AI Engine KB sync failed for tenantId={}, docId={}: {}", tenantId, docId, ex.getMessage());
            return new KbSyncResult(false, "AI 引擎暂时不可达，文档已落库，可稍后手动触发向量同步", Map.of());
        }
    }

    public PostCloseResult triggerPostClose(Long tenantId, Long ticketId, UUID runId) {
        String path = "/internal/v1/post-close/run";
        Map<String, Object> bodyMap = new LinkedHashMap<>();
        bodyMap.put("runId", runId);
        bodyMap.put("tenantId", tenantId);
        bodyMap.put("ticketId", ticketId);
        try {
            HttpRequest request = buildSignedPostRequest(path, String.valueOf(tenantId), bodyMap,
                    Duration.ofSeconds(Math.max(15, properties.getAiEngine().getTriageTimeoutSeconds())), null);

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() >= 200 && response.statusCode() < 300) {
                Map<String, Object> data = parseJsonObject(response.body());
                if (!(data.get("qaAudit") instanceof Map<?, ?>)) {
                    return new PostCloseResult(false, "质检未返回评分，请刷新列表核对", data);
                }
                return new PostCloseResult(true, "AI 结单质检与知识挖掘执行成功", data);
            }
            if (response.statusCode() == 409) {
                return new PostCloseResult(false, "质检正在运行，请稍后刷新", Map.of());
            }
            log.warn("AI Engine post-close returned HTTP {}: {}", response.statusCode(), response.body());
            return new PostCloseResult(false, "AI 引擎质检返回异常(" + response.statusCode() + ")", Map.of());
        } catch (Exception ex) {
            log.warn("AI Engine post-close failed for tenantId={}, ticketId={}: {}", tenantId, ticketId, ex.getMessage());
            return new PostCloseResult(false, "AI 引擎暂时不可达，请稍后重试触发质检", Map.of());
        }
    }

    private HttpRequest buildSignedPostRequest(String path, String tenantHeader, Object body, Duration timeout, String accept) throws IOException {
        String bodyJson = objectMapper.writeValueAsString(body);
        long ts = Instant.now().getEpochSecond();
        String nonce = UUID.randomUUID().toString();
        String signature = hmacSigner.sign(ts, "POST", path, tenantHeader, nonce, bodyJson);
        HttpRequest.Builder builder = HttpRequest.newBuilder().uri(URI.create(baseUrl() + path)).timeout(timeout)
                .header("Content-Type", "application/json")
                .header(InternalHmacAuthFilter.HEADER_TENANT_ID, tenantHeader)
                .header(InternalHmacAuthFilter.HEADER_TIMESTAMP, String.valueOf(ts))
                .header(InternalHmacAuthFilter.HEADER_SIGNATURE, signature)
                .header(InternalHmacAuthFilter.HEADER_NONCE, nonce)
                .POST(HttpRequest.BodyPublishers.ofString(bodyJson, StandardCharsets.UTF_8));
        if (accept != null) builder.header("Accept", accept);
        return builder.build();
    }

    private String baseUrl() {
        String raw = properties.getAiEngine().getBaseUrl();
        return raw.endsWith("/") ? raw.substring(0, raw.length() - 1) : raw;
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

    public record ResumeHitlResult(
            boolean resumed,
            String status,
            String message,
            Map<String, Object> data
    ) {
    }

    public record KbSyncResult(
            boolean synced,
            String message,
            Map<String, Object> data
    ) {
    }

    public record PostCloseResult(
            boolean triggered,
            String message,
            Map<String, Object> data
    ) {
    }
}
