package com.deskpilot.server.security;

import com.deskpilot.server.config.DeskPilotProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import java.time.Duration;
import java.time.Instant;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class InternalHmacAuthFilterTest {
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final ValueOperations<String, String> values = mock(ValueOperations.class);
    private final ObjectProvider<StringRedisTemplate> provider = mock(ObjectProvider.class);

    @Test void nonceTtlAndRedisFailure() throws Exception {
        when(provider.getIfAvailable()).thenReturn(redis);
        when(redis.opsForValue()).thenReturn(values);
        when(values.setIfAbsent(anyString(), eq("1"), any(Duration.class)))
                .thenReturn(true).thenReturn(false).thenThrow(new RuntimeException("redis unavailable"));
        assertResponse(200);
        assertResponse(401);
        assertResponse(503);
        verify(values, times(3)).setIfAbsent(anyString(), eq("1"), eq(Duration.ofSeconds(830)));
    }

    @Test void missingRedisReturns503() throws Exception {
        when(provider.getIfAvailable()).thenReturn(null);
        assertResponse(503);
    }

    @Test void nullSetIfAbsentReturns503() throws Exception {
        when(provider.getIfAvailable()).thenReturn(redis);
        when(redis.opsForValue()).thenReturn(values);
        when(values.setIfAbsent(anyString(), eq("1"), any(Duration.class))).thenReturn(null);
        assertResponse(503);
    }

    private void assertResponse(int status) throws Exception {
        DeskPilotProperties p = new DeskPilotProperties();
        p.getInternal().setHmacSecret("test-secret");
        p.getInternal().setAllowedSkewSeconds(400);
        InternalHmacSigner signer = new InternalHmacSigner(p);
        InternalHmacAuthFilter filter = new InternalHmacAuthFilter(signer, new ObjectMapper().findAndRegisterModules(), provider);
        long ts = Instant.now().getEpochSecond();
        String path = "/api/v1/internal/test";
        String nonce = "nonce";
        MockHttpServletRequest request = new MockHttpServletRequest("POST", path);
        request.addHeader(InternalHmacAuthFilter.HEADER_TENANT_ID, "1");
        request.addHeader(InternalHmacAuthFilter.HEADER_TIMESTAMP, String.valueOf(ts));
        request.addHeader(InternalHmacAuthFilter.HEADER_NONCE, nonce);
        request.addHeader(InternalHmacAuthFilter.HEADER_SIGNATURE, signer.sign(ts, "POST", path, "1", nonce, ""));
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(request, response, chain);
        assertThat(response.getStatus()).isEqualTo(status);
        if (status == 200) {
            assertThat(chain.getRequest()).isNotNull();
        } else {
            assertThat(chain.getRequest()).isNull();
        }
        if (status == 503) {
            assertThat(response.getContentAsString()).contains("SERVICE_UNAVAILABLE");
        }
    }
}
