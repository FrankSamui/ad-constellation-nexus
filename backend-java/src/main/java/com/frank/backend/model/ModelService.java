package com.frank.backend.model;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import com.frank.backend.audit.AuditService;
import com.frank.backend.auth.AdminGuard;
import com.frank.backend.common.BusinessException;
import com.frank.backend.common.ClassificationTargetSupport;
import com.frank.backend.common.DatabaseSequenceService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestClient;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class ModelService {
    private final JdbcTemplate jdbcTemplate;
    private final RestClient pythonRestClient;
    private final ObjectMapper objectMapper;
    private final AdminGuard adminGuard;
    private final AuditService auditService;
    private final DatabaseSequenceService databaseSequenceService;

    public ModelService(JdbcTemplate jdbcTemplate, RestClient pythonRestClient, ObjectMapper objectMapper,
                        AdminGuard adminGuard, AuditService auditService,
                        DatabaseSequenceService databaseSequenceService) {
        this.jdbcTemplate = jdbcTemplate;
        this.pythonRestClient = pythonRestClient;
        this.objectMapper = objectMapper;
        this.adminGuard = adminGuard;
        this.auditService = auditService;
        this.databaseSequenceService = databaseSequenceService;
    }

    public List<Map<String, Object>> list(boolean includeDisabled) {
        String sql = "SELECT * FROM model_info" + (includeDisabled ? "" : " WHERE enabled=1") + " ORDER BY model_name,model_version";
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql);
        rows.forEach(this::expandJson);
        return rows;
    }

    public Map<String, Object> detail(long id) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("SELECT * FROM model_info WHERE id=?", id);
        if (rows.isEmpty()) {
            throw new BusinessException("模型不存在");
        }
        Map<String, Object> row = new LinkedHashMap<>(rows.getFirst());
        expandJson(row);
        return row;
    }

    @Transactional
    @SuppressWarnings("unchecked")
    public Map<String, Object> synchronize(boolean requireAdmin) throws Exception {
        if (requireAdmin) {
            adminGuard.requireAdmin();
        }
        Map<String, Object> response = pythonRestClient.get().uri("/api/v1/models").retrieve().body(Map.class);
        if (response == null || !(response.get("models") instanceof List<?> models)) {
            throw new BusinessException("计算服务未返回有效模型清单");
        }
        int synchronizedCount = 0;
        List<String> synchronizedCodes = new ArrayList<>();
        for (Object item : models) {
            if (!(item instanceof Map<?, ?> raw)) {
                continue;
            }
            Map<String, Object> model = new LinkedHashMap<>();
            raw.forEach((key, value) -> model.put(String.valueOf(key), value));
            String code = text(model, "code");
            if (code.isBlank()) {
                continue;
            }
            synchronizedCodes.add(code);
            String predictionTarget = ClassificationTargetSupport.normalize(model.get("prediction_target"));
            String features = objectMapper.writeValueAsString(model.getOrDefault("feature_requirements", List.of()));
            String imageRequirements = objectMapper.writeValueAsString(Map.of(
                    "roles", List.of("ORIGINAL", "GM", "DEFORMATION"),
                    "expectedNiiShape", model.getOrDefault("expected_nii_shape", List.of()),
                    "extensions", List.of(".nii", ".nii.gz")
            ));
            Integer exists = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM model_info WHERE model_code=?", Integer.class, code);
            if (exists != null && exists > 0) {
                jdbcTemplate.update("UPDATE model_info SET model_name=?,model_version=?,model_root=?,model_key=?,prediction_target=?," +
                                "feature_requirements_json=?,image_requirements_json=?,decision_threshold=?,description=? WHERE model_code=?",
                        text(model, "name"), text(model, "version"), text(model, "model_root"), text(model, "model_key"),
                        predictionTarget, features, imageRequirements, number(model, "decision_threshold"),
                        text(model, "description"), code);
            } else {
                jdbcTemplate.update("INSERT INTO model_info(model_code,model_name,model_version,model_root,model_key,prediction_target," +
                                "feature_requirements_json,image_requirements_json,decision_threshold,description,enabled) VALUES(?,?,?,?,?,?,?,?,?,?,1)",
                        code, text(model, "name"), text(model, "version"), text(model, "model_root"), text(model, "model_key"),
                        predictionTarget, features, imageRequirements, number(model, "decision_threshold"),
                        text(model, "description"));
            }
            synchronizedCount++;
        }
        if (synchronizedCodes.isEmpty()) {
            jdbcTemplate.update("UPDATE model_info SET enabled=0");
        } else {
            String placeholders = String.join(",", java.util.Collections.nCopies(synchronizedCodes.size(), "?"));
            jdbcTemplate.update("UPDATE model_info SET enabled=0 WHERE model_code NOT IN (" + placeholders + ")", synchronizedCodes.toArray());
        }
        if (requireAdmin) {
            auditService.record("MODEL_SYNC", "model_info", null, true, "count=" + synchronizedCount);
        }
        return Map.of(
                "count", synchronizedCount,
                "models", list(true),
                "diagnostics", response.getOrDefault("diagnostics", Map.of())
        );
    }

    @Transactional
    public Map<String, Object> update(long id, ModelUpdateRequest request) {
        adminGuard.requireAdmin();
        Map<String, Object> current = detail(id);
        boolean currentlyEnabled = Boolean.TRUE.equals(current.get("enabled"))
                || "1".equals(String.valueOf(current.get("enabled")));
        if (request.enabled() && !currentlyEnabled) {
            requireModelAvailable(String.valueOf(current.get("model_code")));
        }
        if (jdbcTemplate.update("UPDATE model_info SET model_name=?,model_version=?,description=?,enabled=? WHERE id=?",
                request.modelName(), request.modelVersion(), request.description(), request.enabled(), id) == 0) {
            throw new BusinessException("模型不存在");
        }
        auditService.record("MODEL_UPDATE", "model_info", id, true, request.modelName());
        return detail(id);
    }

    @Transactional
    public void delete(long id) {
        adminGuard.requireAdmin();
        Map<String, Object> model = detail(id);
        Integer references = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM prediction_task WHERE model_id=?", Integer.class, id);
        if (references != null && references > 0) {
            throw new BusinessException("该模型已有预测记录引用，不能删除；可以停用模型");
        }
        if (jdbcTemplate.update("DELETE FROM model_info WHERE id=?", id) == 0) {
            throw new BusinessException("模型不存在");
        }
        auditService.record("MODEL_DELETE", "model_info", id, true, String.valueOf(model.get("model_code")));
        databaseSequenceService.normalizeAfterCommit("model_info");
    }

    private void requireModelAvailable(String modelCode) {
        Map<String, Object> response;
        try {
            response = pythonRestClient.get().uri("/api/v1/models").retrieve().body(Map.class);
        } catch (Exception exception) {
            throw new BusinessException("无法确认模型资源是否可用，请检查分析服务");
        }
        if (response == null || !(response.get("models") instanceof List<?> models)) {
            throw new BusinessException("分析服务未返回有效模型清单");
        }
        for (Object item : models) {
            if (item instanceof Map<?, ?> model
                    && modelCode.equals(String.valueOf(model.get("code")))) {
                return;
            }
        }
        throw new BusinessException("模型资源不存在或不完整，无法启用；请恢复模型文件并同步模型清单");
    }

    private void expandJson(Map<String, Object> row) {
        row.put("featureRequirements", readJson(row.get("feature_requirements_json"), new TypeReference<List<String>>() {}, List.of()));
        row.put("imageRequirements", readJson(row.get("image_requirements_json"), new TypeReference<Map<String, Object>>() {}, Map.of()));
    }

    private <T> T readJson(Object value, TypeReference<T> type, T fallback) {
        if (value == null) {
            return fallback;
        }
        try {
            return objectMapper.readValue(String.valueOf(value), type);
        } catch (Exception exception) {
            return fallback;
        }
    }

    private String text(Map<String, Object> map, String key) {
        Object value = map.get(key);
        return value == null ? "" : String.valueOf(value);
    }

    private double number(Map<String, Object> map, String key) {
        Object value = map.get(key);
        return value instanceof Number number ? number.doubleValue() : Double.parseDouble(String.valueOf(value));
    }

    public record ModelUpdateRequest(String modelName, String modelVersion,
                                     String description, boolean enabled) {}
}
