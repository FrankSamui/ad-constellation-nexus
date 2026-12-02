package com.frank.backend.health;

import com.frank.backend.common.ApiResponse;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClient;

import java.util.LinkedHashMap;
import java.util.Map;

@RestController
public class HealthController {
    private final JdbcTemplate jdbcTemplate;
    private final RestClient pythonRestClient;
    private final String version;

    public HealthController(JdbcTemplate jdbcTemplate,
                            @Qualifier("pythonHealthRestClient") RestClient pythonRestClient,
                            @Value("${adnc.app.version:0.0.5.1}") String version) {
        this.jdbcTemplate = jdbcTemplate;
        this.pythonRestClient = pythonRestClient;
        this.version = version;
    }

    @GetMapping("/health")
    public ApiResponse<Map<String, Object>> health() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("version", version);
        boolean databaseUp = true;
        boolean pythonUp = true;
        try {
            jdbcTemplate.queryForObject("SELECT 1", Integer.class);
            result.put("database", "UP");
        } catch (Exception exception) {
            databaseUp = false;
            result.put("database", "DOWN");
        }
        try {
            Map<?, ?> python = pythonRestClient.get().uri("/health").retrieve().body(Map.class);
            result.put("python", python == null ? Map.of("status", "UNKNOWN") : python);
            pythonUp = python != null && "UP".equals(String.valueOf(python.get("status")));
        } catch (Exception exception) {
            pythonUp = false;
            result.put("python", Map.of("status", "DOWN", "message", String.valueOf(exception.getMessage())));
        }
        result.put("status", databaseUp && pythonUp ? "UP" : "DEGRADED");
        return ApiResponse.ok(result);
    }
}
