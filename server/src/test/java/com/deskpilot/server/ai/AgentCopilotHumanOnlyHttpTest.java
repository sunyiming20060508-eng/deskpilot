package com.deskpilot.server.ai;

import com.deskpilot.server.ai.client.AiEngineInternalClient;
import com.deskpilot.server.ai.controller.AgentCopilotController;
import com.deskpilot.server.common.exception.GlobalExceptionHandler;
import com.deskpilot.server.config.DeskPilotProperties;
import com.deskpilot.server.config.SecurityConfig;
import com.deskpilot.server.security.InternalHmacAuthFilter;
import com.deskpilot.server.security.InternalHmacSigner;
import com.deskpilot.server.security.AccountSessionService;
import com.deskpilot.server.security.JwtAuthenticationFilter;
import com.deskpilot.server.security.JwtTokenProvider;
import com.deskpilot.server.security.Role;
import com.deskpilot.server.security.TenantPrincipal;
import com.deskpilot.server.tenant.controller.WorkspaceController;
import com.deskpilot.server.tenant.domain.Tenant;
import com.deskpilot.server.tenant.domain.UserAccount;
import com.deskpilot.server.tenant.mapper.TenantMapper;
import com.deskpilot.server.tenant.mapper.UserMapper;
import com.deskpilot.server.tenant.mapper.WorkspaceQueryMapper;
import com.deskpilot.server.tenant.service.WorkspaceService;
import com.deskpilot.server.ticket.mapper.TicketMapper;
import com.deskpilot.server.ticket.mapper.TicketMessageMapper;
import com.deskpilot.server.ticket.service.TicketOperationsService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.context.PropertyPlaceholderAutoConfiguration;
import org.springframework.boot.autoconfigure.http.HttpMessageConvertersAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.autoconfigure.security.servlet.SecurityAutoConfiguration;
import org.springframework.boot.autoconfigure.security.servlet.SecurityFilterAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.DispatcherServletAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.ServletWebServerFactoryAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.WebMvcAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.error.ErrorMvcAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

/**
 * R05 回归测试：在真实嵌入式 Tomcat + Spring Security 环境下验证 HUMAN_ONLY 模式的
 * Copilot SSE 请求不会因内容协商/错误转发被包装成 401，并验证坐席 bootstrap 返回有效能力。
 */
@SpringBootTest(
        classes = AgentCopilotHumanOnlyHttpTest.TestApp.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "deskpilot.deployment.mode=HUMAN_ONLY",
                "deskpilot.jwt.secret=deskpilot-test-jwt-secret-key-at-least-32-chars",
                "deskpilot.internal.hmac-secret=deskpilot-test-hmac-secret-key"
        }
)
class AgentCopilotHumanOnlyHttpTest {

    @Configuration
    @EnableConfigurationProperties(DeskPilotProperties.class)
    @ImportAutoConfiguration({
            PropertyPlaceholderAutoConfiguration.class,
            ServletWebServerFactoryAutoConfiguration.class,
            DispatcherServletAutoConfiguration.class,
            WebMvcAutoConfiguration.class,
            ErrorMvcAutoConfiguration.class,
            HttpMessageConvertersAutoConfiguration.class,
            JacksonAutoConfiguration.class,
            SecurityAutoConfiguration.class,
            SecurityFilterAutoConfiguration.class
    })
    @Import({
            SecurityConfig.class,
            GlobalExceptionHandler.class,
            JwtTokenProvider.class,
            AccountSessionService.class,
            JwtAuthenticationFilter.class,
            InternalHmacSigner.class,
            InternalHmacAuthFilter.class,
            AgentCopilotController.class,
            WorkspaceController.class,
            WorkspaceService.class
    })
    static class TestApp {
    }

    @LocalServerPort
    private int port;

    @Autowired
    private JwtTokenProvider jwtTokenProvider;

    @Autowired
    private ObjectMapper objectMapper;

    @MockitoBean
    private TicketMapper ticketMapper;

    @MockitoBean
    private TicketMessageMapper messageMapper;

    @MockitoBean
    private AiEngineInternalClient aiEngineClient;

    @MockitoBean
    private TenantMapper tenantMapper;

    @MockitoBean
    private UserMapper userMapper;

    @MockitoBean
    private WorkspaceQueryMapper workspaceQueryMapper;

    @MockitoBean
    private TicketOperationsService ticketOperationsService;

    @BeforeEach
    void activeAgent() {
        when(userMapper.findSessionRole(1L, 103L, 0L)).thenReturn("AGENT");
    }

    @Test
    void humanOnlyCopilotStreamWithEventStreamAcceptShouldReturn409InsteadOf401() throws Exception {
        String agentToken = jwtTokenProvider.createToken(
                new TenantPrincipal(103L, 1L, "yunfan", "agent_chen", "陈思源", Role.AGENT)
        );

        HttpClient client = HttpClient.newHttpClient();
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + "/api/v1/agent/tickets/3/copilot/draft/stream"))
                .header("Authorization", "Bearer " + agentToken)
                .header("Content-Type", "application/json")
                .header("Accept", "text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString("{\"agentHint\":\"\"}"))
                .build();

        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isEqualTo(409);
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).isEqualTo("CONFLICT");
        assertThat(body.path("message").asText()).contains("HUMAN_ONLY");
    }

    @Test
    void unauthenticatedCopilotStreamShouldStillReturn401() throws Exception {
        HttpClient client = HttpClient.newHttpClient();
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + "/api/v1/agent/tickets/3/copilot/draft/stream"))
                .header("Content-Type", "application/json")
                .header("Accept", "text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString("{\"agentHint\":\"\"}"))
                .build();

        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isEqualTo(401);
        JsonNode body = objectMapper.readTree(response.body());
        assertThat(body.path("code").asText()).isEqualTo("UNAUTHORIZED");
    }

    @Test
    void agentBootstrapShouldExposeDeploymentCapabilities() throws Exception {
        Tenant tenant = new Tenant();
        tenant.setId(1L);
        tenant.setTenantCode("yunfan");
        tenant.setName("云帆开放平台 SaaS");
        UserAccount user = new UserAccount();
        user.setId(103L);
        user.setTenantId(1L);
        user.setAgentStatus("ONLINE");
        user.setMaxConcurrentTickets(5);
        user.setActive(true);

        when(tenantMapper.findById(1L)).thenReturn(tenant);
        when(userMapper.findByTenantAndId(1L, 103L)).thenReturn(user);
        when(userMapper.findStaffByTenant(1L)).thenReturn(List.of(user));
        when(workspaceQueryMapper.findSkillGroupsByMember(1L, 103L)).thenReturn(List.of());
        when(workspaceQueryMapper.findSkillGroupsByTenant(1L)).thenReturn(List.of());
        when(workspaceQueryMapper.findRecentTicketsByTenant(1L, 20)).thenReturn(List.of());

        String agentToken = jwtTokenProvider.createToken(
                new TenantPrincipal(103L, 1L, "yunfan", "agent_chen", "陈思源", Role.AGENT)
        );

        HttpClient client = HttpClient.newHttpClient();
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + "/api/v1/agent/workspace/bootstrap"))
                .header("Authorization", "Bearer " + agentToken)
                .GET()
                .build();

        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode data = objectMapper.readTree(response.body()).path("data");
        assertThat(data.path("capabilities").path("deploymentMode").asText()).isEqualTo("HUMAN_ONLY");
        assertThat(data.path("capabilities").path("copilotDraftAllowed").asBoolean()).isFalse();
        assertThat(data.path("capabilities").path("autoAiAllowed").asBoolean()).isFalse();
    }
}
