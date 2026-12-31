package com.deskpilot.server.health;

import com.deskpilot.server.common.api.ApiResponse;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/api/v1")
public class HealthController {

    private final JdbcTemplate jdbcTemplate;
    private final StringRedisTemplate redisTemplate;

    public HealthController(JdbcTemplate jdbcTemplate, StringRedisTemplate redisTemplate) {
        this.jdbcTemplate = jdbcTemplate;
        this.redisTemplate = redisTemplate;
    }

    @GetMapping("/health")
    public ApiResponse<Map<String, Object>> health() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("service", "deskpilot-server");

        String pgStatus = "DOWN";
        String pgVectorVersion = null;
        try {
            pgVectorVersion = jdbcTemplate.queryForObject(
                    "SELECT extversion FROM pg_extension WHERE extname = 'vector'",
                    String.class
            );
            pgStatus = "UP";
        } catch (Exception ex) {
            pgStatus = "DOWN: " + ex.getMessage();
        }

        String redisStatus = "DOWN";
        try {
            String pong = redisTemplate.execute((RedisConnection conn) -> conn.ping());
            redisStatus = "PONG".equalsIgnoreCase(pong) ? "UP" : "UNKNOWN";
        } catch (Exception ex) {
            redisStatus = "DOWN: " + ex.getMessage();
        }

        result.put("status", ("UP".equals(pgStatus) && "UP".equals(redisStatus)) ? "UP" : "DEGRADED");
        result.put("postgres", pgStatus);
        result.put("pgvector", pgVectorVersion);
        result.put("redis", redisStatus);
        return ApiResponse.ok(result);
    }
}
