package com.deskpilot.server.config;

import com.deskpilot.server.common.api.ApiResponse;
import com.deskpilot.server.common.exception.ErrorCode;
import com.deskpilot.server.security.InternalHmacAuthFilter;
import com.deskpilot.server.security.JwtAuthenticationFilter;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity
public class SecurityConfig {

    private final InternalHmacAuthFilter internalHmacAuthFilter;
    private final JwtAuthenticationFilter jwtAuthenticationFilter;
    private final DeskPilotProperties properties;
    private final ObjectMapper objectMapper;

    public SecurityConfig(
            InternalHmacAuthFilter internalHmacAuthFilter,
            JwtAuthenticationFilter jwtAuthenticationFilter,
            DeskPilotProperties properties,
            ObjectMapper objectMapper
    ) {
        this.internalHmacAuthFilter = internalHmacAuthFilter;
        this.jwtAuthenticationFilter = jwtAuthenticationFilter;
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
                .csrf(AbstractHttpConfigurer::disable)
                .cors(Customizer.withDefaults())
                .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint((req, res, authEx) ->
                                writeError(res, ErrorCode.UNAUTHORIZED, ErrorCode.UNAUTHORIZED.getDefaultMessage()))
                        .accessDeniedHandler((req, res, deniedEx) ->
                                writeError(res, ErrorCode.FORBIDDEN, ErrorCode.FORBIDDEN.getDefaultMessage()))
                )
                .authorizeHttpRequests(auth -> auth
                        .dispatcherTypeMatchers(DispatcherType.ASYNC, DispatcherType.ERROR).permitAll()
                        .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                        .requestMatchers("/ws", "/ws/**", "/ws-sockjs", "/ws-sockjs/**").permitAll()
                        .requestMatchers("/api/v1/health", "/actuator/health").permitAll()
                        .requestMatchers("/actuator/prometheus", "/actuator/metrics", "/actuator/metrics/**").hasAnyRole("ADMIN", "INTERNAL_AI")
                        .requestMatchers("/api/v1/auth/login", "/api/v1/auth/tenants", "/api/v1/auth/activate").permitAll()
                        .requestMatchers("/api/v1/admin/invitations", "/api/v1/admin/invitations/**").hasRole("ADMIN")
                        .requestMatchers("/api/v1/internal/**").hasRole("INTERNAL_AI")
                        .requestMatchers("/api/v1/admin/skill-groups/*/retirement").hasRole("ADMIN")
                        .requestMatchers("/api/v1/admin/**").hasAnyRole("ADMIN", "SUPERVISOR")
                        .requestMatchers("/api/v1/agent/**").hasAnyRole("AGENT", "SUPERVISOR", "ADMIN")
                        .requestMatchers("/api/v1/tenants/current/overview").hasAnyRole("AGENT", "SUPERVISOR", "ADMIN")
                        .requestMatchers("/api/v1/portal/tickets", "/api/v1/portal/tickets/**").hasRole("CUSTOMER")
                        .requestMatchers("/api/v1/portal/**").authenticated()
                        .anyRequest().authenticated()
                )
                .addFilterBefore(internalHmacAuthFilter, UsernamePasswordAuthenticationFilter.class)
                .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOrigins(properties.getCors().getNormalizedAllowedOrigins());
        config.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        config.setAllowedHeaders(List.of("*"));
        config.setAllowCredentials(true);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", config);
        return source;
    }

    private void writeError(HttpServletResponse response, ErrorCode code, String message) throws IOException {
        response.setStatus(code.getHttpStatus().value());
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write(objectMapper.writeValueAsString(ApiResponse.error(code, message)));
    }
}
