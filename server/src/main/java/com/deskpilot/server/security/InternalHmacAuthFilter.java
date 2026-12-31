package com.deskpilot.server.security;

import com.deskpilot.server.common.api.ApiResponse;
import com.deskpilot.server.common.exception.ErrorCode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.ObjectProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

@Component
public class InternalHmacAuthFilter extends OncePerRequestFilter {

    public static final String ATTR_INTERNAL_TENANT_ID = "DESKPILOT_INTERNAL_TENANT_ID";
    public static final String HEADER_TENANT_ID = "X-Tenant-Id";
    public static final String HEADER_TIMESTAMP = "X-Internal-Timestamp";
    public static final String HEADER_SIGNATURE = "X-Internal-Signature";
    public static final String HEADER_NONCE = "X-Internal-Nonce";

    private static final String NONCE_KEY_PREFIX = "deskpilot:hmac:nonce:";
    private static final Logger log = LoggerFactory.getLogger(InternalHmacAuthFilter.class);

    private final InternalHmacSigner hmacSigner;
    private final ObjectMapper objectMapper;
    private final ObjectProvider<StringRedisTemplate> redisTemplateProvider;

    public InternalHmacAuthFilter(
            InternalHmacSigner hmacSigner,
            ObjectMapper objectMapper,
            ObjectProvider<StringRedisTemplate> redisTemplateProvider
    ) {
        this.hmacSigner = hmacSigner;
        this.objectMapper = objectMapper;
        this.redisTemplateProvider = redisTemplateProvider;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String uri = request.getRequestURI();
        return uri == null || !uri.startsWith("/api/v1/internal/");
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        CachedBodyHttpServletRequest wrappedRequest = new CachedBodyHttpServletRequest(request);

        String tenantHeader = wrappedRequest.getHeader(HEADER_TENANT_ID);
        String tsHeader = wrappedRequest.getHeader(HEADER_TIMESTAMP);
        String sigHeader = wrappedRequest.getHeader(HEADER_SIGNATURE);
        String nonceHeader = wrappedRequest.getHeader(HEADER_NONCE);

        if (tenantHeader == null || tenantHeader.isBlank()
                || tsHeader == null || tsHeader.isBlank()
                || sigHeader == null || sigHeader.isBlank()
                || nonceHeader == null || nonceHeader.isBlank()) {
            rejectUnauthorized(response, "缺少内部 HMAC 认证请求头");
            return;
        }

        long tenantId;
        long epochSeconds;
        try {
            tenantId = Long.parseLong(tenantHeader.trim());
            epochSeconds = Long.parseLong(tsHeader.trim());
        } catch (NumberFormatException ex) {
            rejectUnauthorized(response, "内部认证请求头格式非法");
            return;
        }

        String nonce = nonceHeader.trim();
        String rawBody = wrappedRequest.getRawBodyString();
        String requestUri = wrappedRequest.getRequestURI();
        String queryString = wrappedRequest.getQueryString();
        String pathWithQuery = (queryString != null && !queryString.isEmpty())
                ? requestUri + "?" + queryString
                : requestUri;

        boolean valid = hmacSigner.verify(
                epochSeconds,
                wrappedRequest.getMethod(),
                pathWithQuery,
                String.valueOf(tenantId),
                nonce,
                rawBody,
                sigHeader.trim(),
                Instant.now()
        );
        if (!valid) {
            rejectUnauthorized(response, "内部 HMAC 签名校验失败或已超时间窗口");
            return;
        }

        Boolean accepted;
        try {
            StringRedisTemplate redis = redisTemplateProvider == null ? null : redisTemplateProvider.getIfAvailable();
            accepted = redis == null ? null : redis.opsForValue().setIfAbsent(NONCE_KEY_PREFIX + nonce, "1",
                    Duration.ofSeconds(Math.max(60L, hmacSigner.getAllowedSkewSeconds() * 2L + 30L)));
        } catch (Exception ex) {
            log.error("Failed to record internal HMAC nonce", ex);
            rejectUnavailable(response);
            return;
        }
        if (Boolean.FALSE.equals(accepted)) {
            rejectUnauthorized(response, "检测到重复的内部 HMAC Nonce 重放请求");
            return;
        }
        if (!Boolean.TRUE.equals(accepted)) {
            log.error("Cannot verify internal HMAC nonce: Redis unavailable or SET NX returned null");
            rejectUnavailable(response);
            return;
        }

        wrappedRequest.setAttribute(ATTR_INTERNAL_TENANT_ID, tenantId);
        UsernamePasswordAuthenticationToken auth = new UsernamePasswordAuthenticationToken(
                "internal-ai-engine:tenant:" + tenantId,
                null,
                List.of(new SimpleGrantedAuthority("ROLE_INTERNAL_AI"))
        );
        SecurityContextHolder.getContext().setAuthentication(auth);
        try {
            filterChain.doFilter(wrappedRequest, response);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private void rejectUnavailable(HttpServletResponse response) throws IOException {
        response.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write(objectMapper.writeValueAsString(
                ApiResponse.error(ErrorCode.SERVICE_UNAVAILABLE, "内部认证暂不可用")));
    }

    private void rejectUnauthorized(HttpServletResponse response, String message) throws IOException {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write(objectMapper.writeValueAsString(ApiResponse.error(ErrorCode.UNAUTHORIZED, message)));
    }
}
