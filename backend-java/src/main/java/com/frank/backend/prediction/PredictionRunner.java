package com.frank.backend.prediction;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

@Service
public class PredictionRunner {
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final RestClient pythonRestClient;
    private final RestClient pythonProgressRestClient;
    private final int defaultExplanationRepeats;
    private final int defaultExplanationSteps;
    private final int defaultClusterGranularity;
    private final double defaultClusterDistanceLimit;
    private final int defaultMinClusterNodes;
    private final Path storageRoot;
    private final PredictionArtifactService artifactService;

    public PredictionRunner(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper,
                            RestClient pythonRestClient,
                            @Qualifier("pythonProgressRestClient") RestClient pythonProgressRestClient,
                            PredictionArtifactService artifactService,
                            @Value("${adnc.storage.root}") String storageRoot,
                            @Value("${adnc.prediction.explanation-repeats:32}") int explanationRepeats,
                            @Value("${adnc.prediction.explanation-steps:32}") int explanationSteps,
                            @Value("${adnc.prediction.cluster-granularity:2}") int clusterGranularity,
                            @Value("${adnc.prediction.cluster-distance-limit:8}") double clusterDistanceLimit,
                            @Value("${adnc.prediction.min-cluster-nodes:5}") int minClusterNodes) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.pythonRestClient = pythonRestClient;
        this.pythonProgressRestClient = pythonProgressRestClient;
        this.storageRoot = Path.of(storageRoot).toAbsolutePath().normalize();
        this.artifactService = artifactService;
        this.defaultExplanationRepeats = explanationRepeats;
        this.defaultExplanationSteps = explanationSteps;
        this.defaultClusterGranularity = clusterGranularity;
        this.defaultClusterDistanceLimit = clusterDistanceLimit;
        this.defaultMinClusterNodes = minClusterNodes;
    }

    @Async("predictionExecutor")
    @SuppressWarnings("unchecked")
    public void run(long taskId) {
        Instant started = Instant.now();
        try {
            int claimed = jdbcTemplate.update(
                    "UPDATE prediction_task SET status='RUNNING',progress=2,progress_message='准备分析数据'," +
                            "started_at=NOW(),completed_at=NULL,duration_ms=NULL,error_message=NULL " +
                            "WHERE id=? AND status IN ('CREATED','VALIDATING','QUEUED')", taskId);
            if (claimed == 0) {
                return;
            }
            Map<String, Object> task = jdbcTemplate.queryForMap(
                    "SELECT input_snapshot_json FROM prediction_task WHERE id=?", taskId);
            Map<String, Object> snapshot = objectMapper.readValue(
                    String.valueOf(task.get("input_snapshot_json")), new TypeReference<>() {});
            Map<String, Object> paths = filePaths(snapshot.get("mriFiles"));
            Map<String, Object> features = new LinkedHashMap<>();
            if (snapshot.get("features") instanceof Map<?, ?> values) {
                values.forEach((key, value) -> features.put(String.valueOf(key), value));
            }

            Map<String, Object> request = new LinkedHashMap<>();
            request.put("task_id", taskId);
            request.put("model_root", requiredSnapshotValue(snapshot, "modelRoot"));
            request.put("model_key", requiredSnapshotValue(snapshot, "modelKey"));
            request.put("classification_target", requiredSnapshotValue(snapshot, "predictionTarget"));
            request.put("original_path", paths.get("ORIGINAL"));
            request.put("gm_path", paths.get("GM"));
            request.put("deformation_path", paths.get("DEFORMATION"));
            request.put("features", features);
            request.put("explanation_repeats", integerValue(snapshot, "explanationRepeats", defaultExplanationRepeats));
            request.put("explanation_steps", integerValue(snapshot, "explanationSteps", defaultExplanationSteps));
            request.put("cluster_granularity", integerValue(snapshot, "clusterGranularity", defaultClusterGranularity));
            request.put("cluster_distance_limit", doubleValue(snapshot, "clusterDistanceLimit", defaultClusterDistanceLimit));
            request.put("min_cluster_nodes", integerValue(snapshot, "minClusterNodes", defaultMinClusterNodes));

            CompletableFuture<Map<String, Object>> future = CompletableFuture.supplyAsync(() ->
                    pythonRestClient.post().uri("/api/v1/infer").body(request).retrieve().body(Map.class));
            while (!future.isDone()) {
                updateProgress(taskId);
                TimeUnit.MILLISECONDS.sleep(500);
            }
            Map<String, Object> response = future.join();
            if (response == null || !(response.get("result") instanceof Map<?, ?>)) {
                throw new IllegalStateException("计算服务未返回有效结果");
            }
            long duration = Duration.between(started, Instant.now()).toMillis();
            Map<String, Object> visualization = response.get("visualization") instanceof Map<?, ?> map
                    ? castMap(map) : new LinkedHashMap<>();
            PredictionArtifactService.StoredArtifact staged = artifactService.stageVisualization(taskId, visualization);
            try {
                int updated = jdbcTemplate.update(
                        "UPDATE prediction_task SET status='SUCCEEDED',progress=100,progress_message='分析完成'," +
                                "result_json=?,explanation_json=?,visualization_json=?,visualization_artifact_path=?," +
                                "visualization_artifact_sha256=?,visualization_artifact_size=?,visualization_artifact_version=?," +
                                "completed_at=NOW(),duration_ms=? WHERE id=? AND status='RUNNING'",
                        objectMapper.writeValueAsString(response.getOrDefault("result", Map.of())),
                        objectMapper.writeValueAsString(response.getOrDefault("explanation", Map.of())),
                        artifactService.manifestJson(staged, visualization), staged.path(), staged.sha256(), staged.size(), staged.version(),
                        duration, taskId);
                if (updated != 1) {
                    throw new IllegalStateException("预测状态已变化，结果未保存");
                }
                artifactService.completeReplacement(null, staged);
            } catch (Exception exception) {
                artifactService.discard(staged);
                throw exception;
            }
        } catch (Exception exception) {
            long duration = Duration.between(started, Instant.now()).toMillis();
            String message = rootMessage(exception);
            boolean timeout = isTimeout(exception);
            String status = timeout ? "TIMEOUT" : "FAILED";
            String progressMessage = timeout ? "分析超时" : "分析失败";
            jdbcTemplate.update("UPDATE prediction_task SET status=?,progress_message=?,error_message=?,completed_at=NOW(),duration_ms=? WHERE id=? AND status='RUNNING'",
                    status, progressMessage, message, duration, taskId);
        }
    }

    @SuppressWarnings("unchecked")
    private void updateProgress(long taskId) {
        try {
            Map<String, Object> progress = pythonProgressRestClient.get()
                    .uri("/api/v1/progress/{taskId}", taskId).retrieve().body(Map.class);
            if (progress == null) {
                return;
            }
            int value = Math.max(2, Math.min(99, integerValue(progress.get("progress"), 2)));
            String message = String.valueOf(progress.getOrDefault("message", "正在分析"));
            jdbcTemplate.update(
                    "UPDATE prediction_task SET progress=?,progress_message=? WHERE id=? AND status='RUNNING' AND progress<=?",
                    value, message, taskId, value);
        } catch (Exception ignored) {
            // Progress reporting is auxiliary and must not interrupt the analysis.
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> filePaths(Object value) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (value instanceof List<?> files) {
            for (Object item : files) {
                if (!(item instanceof Map<?, ?> file)) {
                    continue;
                }
                String role = String.valueOf(file.get("file_role"));
                Path path = Path.of(String.valueOf(file.get("storage_path"))).toAbsolutePath().normalize();
                if (!path.startsWith(storageRoot) || !Files.isRegularFile(path)) {
                    throw new IllegalStateException(role + " 文件不存在或路径非法: " + path);
                }
                result.put(role, path.toString());
            }
        }
        for (String role : List.of("ORIGINAL", "GM", "DEFORMATION")) {
            if (!result.containsKey(role)) {
                throw new IllegalStateException("MRI 文件不完整，缺少 " + role);
            }
        }
        return result;
    }

    private Object requiredSnapshotValue(Map<String, Object> snapshot, String key) {
        Object value = snapshot.get(key);
        if (value == null || String.valueOf(value).isBlank()) {
            throw new IllegalStateException("预测输入信息缺少 " + key);
        }
        return value;
    }

    private int integerValue(Map<String, Object> values, String key, int fallback) {
        return integerValue(values.get(key), fallback);
    }

    private int integerValue(Object value, int fallback) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        try {
            return Integer.parseInt(String.valueOf(value));
        } catch (Exception ignored) {
            return fallback;
        }
    }

    private double doubleValue(Map<String, Object> values, String key, double fallback) {
        Object value = values.get(key);
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        try {
            return Double.parseDouble(String.valueOf(value));
        } catch (Exception ignored) {
            return fallback;
        }
    }

    private boolean isTimeout(Throwable throwable) {
        Throwable current = throwable;
        while (current != null) {
            if (current instanceof java.net.SocketTimeoutException ||
                    current instanceof java.net.http.HttpTimeoutException) {
                return true;
            }
            String message = current.getMessage();
            if (message != null) {
                String normalized = message.toLowerCase(java.util.Locale.ROOT);
                if (normalized.contains("timed out") || normalized.contains("timeout") || normalized.contains("read timed out")) {
                    return true;
                }
            }
            current = current.getCause();
        }
        return false;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> castMap(Map<?, ?> value) {
        return (Map<String, Object>) value;
    }

    private String rootMessage(Throwable throwable) {
        Throwable current = throwable;
        while (current.getCause() != null) {
            current = current.getCause();
        }
        String message = current.getMessage();
        return message == null || message.isBlank() ? current.getClass().getSimpleName() : message;
    }
}
