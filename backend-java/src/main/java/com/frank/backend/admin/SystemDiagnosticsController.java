package com.frank.backend.admin;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import com.frank.backend.audit.AuditService;
import com.frank.backend.auth.AdminGuard;
import com.frank.backend.common.ApiResponse;
import com.frank.backend.storage.StorageOrganizerService;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClient;

import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

@RestController
@RequestMapping("/admin/diagnostics")
public class SystemDiagnosticsController {
    private static final int DETAIL_LIMIT = 100;

    private final JdbcTemplate jdbcTemplate;
    private final AdminGuard adminGuard;
    private final AuditService auditService;
    private final RestClient pythonRestClient;
    private final ObjectMapper objectMapper;
    private final Path storageRoot;
    private final String version;
    private final StorageOrganizerService storageOrganizerService;

    public SystemDiagnosticsController(JdbcTemplate jdbcTemplate, AdminGuard adminGuard, AuditService auditService,
                                       @Qualifier("pythonHealthRestClient") RestClient pythonRestClient, ObjectMapper objectMapper,
                                       @Value("${adnc.storage.root}") String storageRoot,
                                       @Value("${adnc.app.version:0.0.5.1}") String version,
                                       StorageOrganizerService storageOrganizerService) {
        this.jdbcTemplate = jdbcTemplate;
        this.adminGuard = adminGuard;
        this.auditService = auditService;
        this.pythonRestClient = pythonRestClient;
        this.objectMapper = objectMapper;
        this.storageRoot = Path.of(storageRoot).toAbsolutePath().normalize();
        this.version = version;
        this.storageOrganizerService = storageOrganizerService;
    }

    @GetMapping
    public ApiResponse<Map<String, Object>> scan() {
        adminGuard.requireAdmin();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("version", version);
        result.put("generatedAt", LocalDateTime.now());
        result.put("database", databaseSummary());
        result.put("predictionStatuses", predictionStatuses());
        result.put("storage", storageSummary());
        result.put("python", pythonSummary());
        return ApiResponse.ok(result);
    }

    @PostMapping("/cleanup-sessions")
    public ApiResponse<Map<String, Object>> cleanupSessions() {
        adminGuard.requireAdmin();
        int deleted = jdbcTemplate.update("DELETE FROM auth_session WHERE expires_at<NOW()");
        auditService.record("SESSION_CLEANUP", "auth_session", null, true, "deleted=" + deleted);
        return ApiResponse.ok(Map.of("deleted", deleted));
    }

    @PostMapping("/organize-storage")
    public ApiResponse<Map<String, Object>> organizeStorage() throws Exception {
        adminGuard.requireAdmin();
        return ApiResponse.ok(storageOrganizerService.organize());
    }

    private Map<String, Object> databaseSummary() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("users", count("sys_user"));
        result.put("activeUsers", scalar("SELECT COUNT(*) FROM sys_user WHERE enabled=1"));
        result.put("sessions", count("auth_session"));
        result.put("expiredSessions", scalar("SELECT COUNT(*) FROM auth_session WHERE expires_at<NOW()"));
        result.put("patients", count("patient"));
        result.put("clinicalRecords", count("clinical_record"));
        result.put("mriExams", count("mri_exam"));
        result.put("mriFiles", count("mri_file"));
        result.put("models", count("model_info"));
        result.put("enabledModels", scalar("SELECT COUNT(*) FROM model_info WHERE enabled=1"));
        result.put("predictionTasks", count("prediction_task"));
        result.put("reports", count("report"));
        result.put("reportSnapshots", count("report_snapshot"));
        return result;
    }

    private List<Map<String, Object>> predictionStatuses() {
        return jdbcTemplate.queryForList(
                "SELECT status,COUNT(*) count,MIN(created_at) oldest_created_at,MAX(created_at) newest_created_at " +
                        "FROM prediction_task GROUP BY status ORDER BY status");
    }

    private Map<String, Object> storageSummary() {
        List<Map<String, Object>> mriRows = jdbcTemplate.queryForList(
                "SELECT f.id,f.file_role,f.original_name,f.storage_path,f.size_bytes,e.id exam_id,p.patient_code " +
                        "FROM mri_file f JOIN mri_exam e ON e.id=f.exam_id JOIN patient p ON p.id=e.patient_id");
        List<Map<String, Object>> reportRows = jdbcTemplate.queryForList(
                "SELECT r.id,r.report_no,r.file_path,t.task_no FROM report r " +
                        "JOIN prediction_task t ON t.id=r.prediction_task_id");
        List<Map<String, Object>> artifactRows = jdbcTemplate.queryForList(
                "SELECT id,task_no,visualization_artifact_path,visualization_artifact_size " +
                        "FROM prediction_task WHERE visualization_artifact_path IS NOT NULL");
        List<Map<String, Object>> reportSnapshotRows = jdbcTemplate.queryForList(
                "SELECT s.prediction_task_id,t.task_no,s.axial_path,s.coronal_path,s.sagittal_path " +
                        "FROM report_snapshot s JOIN prediction_task t ON t.id=s.prediction_task_id");
        Set<Path> tracked = new HashSet<>();
        List<Map<String, Object>> missingSnapshotFiles = new ArrayList<>();
        long[] snapshotFileCounts = trackPredictionSnapshotFiles(tracked, missingSnapshotFiles);
        List<Map<String, Object>> missingMri = new ArrayList<>();
        List<Map<String, Object>> missingReports = new ArrayList<>();
        List<Map<String, Object>> missingArtifacts = new ArrayList<>();
        List<Map<String, Object>> missingReportSnapshots = new ArrayList<>();
        long trackedBytes = 0;
        for (Map<String, Object> row : mriRows) {
            Path path = normalizedPath(row.get("storage_path"));
            if (isManagedPath(path)) {
                tracked.add(path);
            }
            trackedBytes += number(row.get("size_bytes"));
            if (!isManagedRegularFile(path)) {
                addLimited(missingMri, Map.of(
                        "fileId", row.get("id"),
                        "examId", row.get("exam_id"),
                        "patientCode", String.valueOf(row.get("patient_code")),
                        "fileRole", String.valueOf(row.get("file_role")),
                        "originalName", String.valueOf(row.get("original_name")),
                        "path", String.valueOf(row.get("storage_path"))));
            }
        }
        for (Map<String, Object> row : reportRows) {
            Path path = normalizedPath(row.get("file_path"));
            if (isManagedPath(path)) {
                tracked.add(path);
            }
            if (!isManagedRegularFile(path)) {
                addLimited(missingReports, Map.of(
                        "reportId", row.get("id"),
                        "reportNo", String.valueOf(row.get("report_no")),
                        "taskNo", String.valueOf(row.get("task_no")),
                        "path", String.valueOf(row.get("file_path"))));
            }
        }
        for (Map<String, Object> row : artifactRows) {
            Path path = normalizedPath(row.get("visualization_artifact_path"));
            if (isManagedPath(path)) tracked.add(path);
            trackedBytes += isManagedRegularFile(path) ? fileSize(path) : number(row.get("visualization_artifact_size"));
            if (!isManagedRegularFile(path)) {
                addLimited(missingArtifacts, Map.of(
                        "taskId", row.get("id"),
                        "taskNo", String.valueOf(row.get("task_no")),
                        "path", String.valueOf(row.get("visualization_artifact_path"))));
            }
        }
        for (Map<String, Object> row : reportSnapshotRows) {
            for (String key : List.of("axial_path", "coronal_path", "sagittal_path")) {
                Path path = normalizedPath(row.get(key));
                if (isManagedPath(path)) tracked.add(path);
                if (isManagedRegularFile(path)) trackedBytes += fileSize(path);
                else {
                    addLimited(missingReportSnapshots, Map.of(
                            "taskId", row.get("prediction_task_id"),
                            "taskNo", String.valueOf(row.get("task_no")),
                            "view", key.replace("_path", ""),
                            "path", String.valueOf(row.get(key))));
                }
            }
        }

        List<Map<String, Object>> orphanFiles = new ArrayList<>();
        long[] orphanCount = {0};
        long[] orphanBytes = {0};
        for (String directory : List.of("mri", "reports", "predictions", "report-snapshots")) {
            Path root = storageRoot.resolve(directory);
            if (!Files.isDirectory(root)) {
                continue;
            }
            try (Stream<Path> stream = Files.walk(root)) {
                stream.filter(Files::isRegularFile).forEach(path -> {
                    Path normalized = path.toAbsolutePath().normalize();
                    if (!tracked.contains(normalized)) {
                        orphanCount[0]++;
                        long size = fileSize(normalized);
                        orphanBytes[0] += size;
                        addLimited(orphanFiles, Map.of("path", normalized.toString(), "sizeBytes", size));
                    }
                });
            } catch (Exception exception) {
                addLimited(orphanFiles, Map.of("path", root.toString(), "error", safeMessage(exception)));
            }
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("root", storageRoot.toString());
        result.put("exists", Files.isDirectory(storageRoot));
        result.put("trackedBytes", trackedBytes);
        result.put("historicalSnapshotFileCount", snapshotFileCounts[0]);
        result.put("missingSnapshotFileCount", snapshotFileCounts[1]);
        result.put("missingSnapshotFiles", missingSnapshotFiles);
        result.put("missingMriCount", countMissing(mriRows, "storage_path"));
        result.put("missingMriFiles", missingMri);
        result.put("missingReportCount", countMissing(reportRows, "file_path"));
        result.put("missingReports", missingReports);
        result.put("missingPredictionArtifactCount", missingArtifacts.size());
        result.put("missingPredictionArtifacts", missingArtifacts);
        result.put("missingReportSnapshotCount", missingReportSnapshots.size());
        result.put("missingReportSnapshots", missingReportSnapshots);
        result.put("orphanFileCount", orphanCount[0]);
        result.put("orphanBytes", orphanBytes[0]);
        result.put("orphanFiles", orphanFiles);
        addFileStore(result);
        return result;
    }

    private long[] trackPredictionSnapshotFiles(Set<Path> tracked, List<Map<String, Object>> missingFiles) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT id,task_no,input_snapshot_json FROM prediction_task");
        long count = 0;
        long missingCount = 0;
        for (Map<String, Object> row : rows) {
            Object json = row.get("input_snapshot_json");
            if (json == null || String.valueOf(json).isBlank()) {
                continue;
            }
            try {
                JsonNode files = objectMapper.readTree(String.valueOf(json)).path("mriFiles");
                if (!files.isArray()) {
                    continue;
                }
                for (JsonNode file : files) {
                    String rawPath = file.path("storage_path").asText("");
                    Path path = normalizedPath(rawPath);
                    if (path == null) {
                        continue;
                    }
                    count++;
                    if (isManagedPath(path)) {
                        tracked.add(path);
                    }
                    if (!isManagedRegularFile(path)) {
                        missingCount++;
                        Map<String, Object> detail = new LinkedHashMap<>();
                        detail.put("taskId", row.get("id"));
                        detail.put("taskNo", String.valueOf(row.get("task_no")));
                        detail.put("fileRole", file.path("file_role").asText(""));
                        detail.put("originalName", file.path("original_name").asText(""));
                        detail.put("path", rawPath);
                        addLimited(missingFiles, detail);
                    }
                }
            } catch (Exception exception) {
                missingCount++;
                Map<String, Object> detail = new LinkedHashMap<>();
                detail.put("taskId", row.get("id"));
                detail.put("taskNo", String.valueOf(row.get("task_no")));
                detail.put("error", "输入信息无法解析: " + safeMessage(exception));
                addLimited(missingFiles, detail);
            }
        }
        return new long[]{count, missingCount};
    }

    private Map<String, Object> pythonSummary() {
        try {
            Map<?, ?> response = pythonRestClient.get().uri("/health").retrieve().body(Map.class);
            return response == null ? Map.of("status", "UNKNOWN") : new LinkedHashMap<>(castStringMap(response));
        } catch (Exception exception) {
            return Map.of("status", "DOWN", "message", safeMessage(exception));
        }
    }

    private void addFileStore(Map<String, Object> result) {
        try {
            Path existing = Files.exists(storageRoot) ? storageRoot : storageRoot.getParent();
            if (existing != null && Files.exists(existing)) {
                FileStore store = Files.getFileStore(existing);
                result.put("totalBytes", store.getTotalSpace());
                result.put("usableBytes", store.getUsableSpace());
            }
        } catch (Exception exception) {
            result.put("fileStoreError", safeMessage(exception));
        }
    }

    private long countMissing(List<Map<String, Object>> rows, String key) {
        return rows.stream().filter(row -> {
            Path path = normalizedPath(row.get(key));
            return !isManagedRegularFile(path);
        }).count();
    }

    private boolean isManagedPath(Path path) {
        return path != null && path.startsWith(storageRoot);
    }

    private boolean isManagedRegularFile(Path path) {
        return isManagedPath(path) && Files.isRegularFile(path);
    }

    private Path normalizedPath(Object value) {
        if (value == null || String.valueOf(value).isBlank()) {
            return null;
        }
        try {
            return Path.of(String.valueOf(value)).toAbsolutePath().normalize();
        } catch (Exception exception) {
            return null;
        }
    }

    private long count(String table) {
        return scalar("SELECT COUNT(*) FROM " + table);
    }

    private long scalar(String sql) {
        Long value = jdbcTemplate.queryForObject(sql, Long.class);
        return value == null ? 0 : value;
    }

    private long number(Object value) {
        return value instanceof Number number ? number.longValue() : 0;
    }

    private long fileSize(Path path) {
        try {
            return Files.size(path);
        } catch (Exception exception) {
            return 0;
        }
    }

    private void addLimited(List<Map<String, Object>> target, Map<String, Object> value) {
        if (target.size() < DETAIL_LIMIT) {
            target.add(value);
        }
    }

    private String safeMessage(Exception exception) {
        String message = exception.getMessage();
        return message == null || message.isBlank() ? exception.getClass().getSimpleName() : message;
    }

    private Map<String, Object> castStringMap(Map<?, ?> source) {
        Map<String, Object> result = new LinkedHashMap<>();
        source.forEach((key, value) -> result.put(String.valueOf(key), value));
        return result;
    }
}
