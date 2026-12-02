package com.frank.backend.dashboard;

import com.frank.backend.common.ApiResponse;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/dashboard")
public class DashboardController {
    private final JdbcTemplate jdbcTemplate;

    public DashboardController(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @GetMapping
    public ApiResponse<Map<String, Object>> dashboard() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("patientCount", count("patient"));
        result.put("tableFeatureCount", count("clinical_record"));
        result.put("imageCount", count("mri_exam"));
        result.put("successPredictionCount", statusCount("SUCCEEDED"));
        result.put("activePredictionCount", activePredictionCount());
        result.put("recentTasks", jdbcTemplate.queryForList(
                "SELECT t.id,t.task_no,t.status,t.progress,t.created_at,t.completed_at," +
                        "p.patient_code,p.patient_name,m.model_name " +
                        "FROM prediction_task t JOIN patient p ON p.id=t.patient_id " +
                        "JOIN model_info m ON m.id=t.model_id " +
                        "ORDER BY t.created_at DESC LIMIT 8"));
        result.put("recentReports", jdbcTemplate.queryForList(
                "SELECT r.id,r.report_no,r.generated_at,p.patient_code,p.patient_name,t.task_no FROM report r " +
                        "JOIN prediction_task t ON t.id=r.prediction_task_id JOIN patient p ON p.id=t.patient_id " +
                        "ORDER BY r.generated_at DESC LIMIT 8"));
        return ApiResponse.ok(result);
    }

    private long count(String table) {
        Long value = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Long.class);
        return value == null ? 0 : value;
    }

    private long statusCount(String status) {
        Long value = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM prediction_task WHERE status=?",
                Long.class,
                status
        );
        return value == null ? 0 : value;
    }

    private long activePredictionCount() {
        Long value = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM prediction_task WHERE status IN ('CREATED','VALIDATING','QUEUED','RUNNING')",
                Long.class
        );
        return value == null ? 0 : value;
    }
}
