package com.frank.backend.patient;

import com.frank.backend.audit.AuditService;
import com.frank.backend.auth.AuthContext;
import com.frank.backend.auth.AdminGuard;
import com.frank.backend.common.ApiResponse;
import com.frank.backend.common.BusinessException;
import com.frank.backend.common.PageResult;
import com.frank.backend.common.DatabaseSequenceService;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Value;
import jakarta.validation.constraints.NotBlank;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Date;
import java.time.LocalDate;
import java.util.*;

@RestController
@RequestMapping("/patients")
public class PatientController {
    private final JdbcTemplate jdbcTemplate;
    private final AuditService auditService;
    private final Path storageRoot;
    private final AdminGuard adminGuard;
    private final DatabaseSequenceService databaseSequenceService;

    public PatientController(JdbcTemplate jdbcTemplate, AuditService auditService, AdminGuard adminGuard,
                             DatabaseSequenceService databaseSequenceService,
                             @Value("${adnc.storage.root}") String storageRoot) {
        this.jdbcTemplate = jdbcTemplate;
        this.auditService = auditService;
        this.storageRoot = Path.of(storageRoot).toAbsolutePath().normalize();
        this.adminGuard = adminGuard;
        this.databaseSequenceService = databaseSequenceService;
    }

    @GetMapping
    public ApiResponse<PageResult<Map<String, Object>>> list(@RequestParam(defaultValue = "") String keyword,
                                                              @RequestParam(defaultValue = "") String sex,
                                                              @RequestParam(defaultValue = "1") int page,
                                                              @RequestParam(defaultValue = "20") int size) {
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(size, 1), 200);
        StringBuilder where = new StringBuilder(" WHERE 1=1 ");
        List<Object> params = new ArrayList<>();
        if (!keyword.isBlank()) {
            where.append(" AND (p.patient_code LIKE ? OR p.patient_name LIKE ?) ");
            String pattern = "%" + keyword.trim() + "%";
            params.add(pattern);
            params.add(pattern);
        }
        if (!sex.isBlank()) {
            where.append(" AND p.sex = ? ");
            params.add(sex.trim());
        }
        Long total = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM patient p" + where, Long.class, params.toArray());
        params.add(safeSize);
        params.add((safePage - 1) * safeSize);
        String sql = "SELECT p.*, (SELECT COUNT(*) FROM clinical_record c WHERE c.patient_id=p.id) table_feature_count, " +
                "(SELECT COUNT(*) FROM diagnosis_record d WHERE d.patient_id=p.id) diagnosis_count, " +
                "(SELECT COUNT(*) FROM mri_exam m WHERE m.patient_id=p.id) mri_count, " +
                "(SELECT COUNT(*) FROM prediction_task t WHERE t.patient_id=p.id) prediction_count " +
                "FROM patient p" + where + " ORDER BY p.updated_at DESC LIMIT ? OFFSET ?";
        List<Map<String, Object>> items = jdbcTemplate.queryForList(sql, params.toArray());
        return ApiResponse.ok(new PageResult<>(items, total == null ? 0 : total, safePage, safeSize));
    }

    @GetMapping("/{id}")
    public ApiResponse<Map<String, Object>> detail(@PathVariable long id) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("SELECT * FROM patient WHERE id=?", id);
        if (rows.isEmpty()) {
            throw new BusinessException("患者不存在");
        }
        Map<String, Object> result = new LinkedHashMap<>(rows.getFirst());
        result.put("tableFeatures", jdbcTemplate.queryForList("SELECT * FROM clinical_record WHERE patient_id=? ORDER BY record_date DESC,id DESC", id));
        result.put("diagnosisRecords", jdbcTemplate.queryForList("SELECT * FROM diagnosis_record WHERE patient_id=? ORDER BY diagnosis_time DESC,id DESC", id));
        result.put("mriExams", jdbcTemplate.queryForList("SELECT * FROM mri_exam WHERE patient_id=? ORDER BY exam_date DESC,id DESC", id));
        result.put("predictions", jdbcTemplate.queryForList("SELECT t.*,m.model_name,m.model_version FROM prediction_task t JOIN model_info m ON m.id=t.model_id WHERE t.patient_id=? ORDER BY t.created_at DESC", id));
        result.put("reports", jdbcTemplate.queryForList("SELECT r.*,t.task_no FROM report r JOIN prediction_task t ON t.id=r.prediction_task_id WHERE t.patient_id=? ORDER BY r.generated_at DESC", id));
        return ApiResponse.ok(result);
    }

    @PostMapping
    @Transactional
    public ApiResponse<Map<String, Object>> create(@Valid @RequestBody PatientRequest request) {
        try {
            jdbcTemplate.update("INSERT INTO patient(patient_code,patient_name,sex,birth_date,notes,created_by) VALUES(?,?,?,?,?,?)",
                    request.patientCode().trim(), blankToNull(request.patientName()), request.sex(),
                    toSqlDate(request.birthDate()), request.notes(), AuthContext.get().id());
        } catch (Exception exception) {
            if (exception.getMessage() != null && exception.getMessage().toLowerCase().contains("duplicate")) {
                throw new BusinessException("患者编号已存在");
            }
            throw exception;
        }
        Long id = jdbcTemplate.queryForObject("SELECT id FROM patient WHERE patient_code=?", Long.class, request.patientCode().trim());
        auditService.record("PATIENT_CREATE", "patient", id, true, request.patientCode());
        return detail(id);
    }

    @PutMapping("/{id}")
    @Transactional
    public ApiResponse<Map<String, Object>> update(@PathVariable long id, @Valid @RequestBody PatientRequest request) {
        int affected;
        try {
            affected = jdbcTemplate.update("UPDATE patient SET patient_code=?,patient_name=?,sex=?,birth_date=?,notes=? WHERE id=?",
                    request.patientCode().trim(), blankToNull(request.patientName()), request.sex(),
                    toSqlDate(request.birthDate()), request.notes(), id);
        } catch (Exception exception) {
            if (exception.getMessage() != null && exception.getMessage().toLowerCase().contains("duplicate")) {
                throw new BusinessException("患者编号已存在");
            }
            throw exception;
        }
        if (affected == 0) {
            throw new BusinessException("患者不存在");
        }
        auditService.record("PATIENT_UPDATE", "patient", id, true, request.patientCode());
        return detail(id);
    }

    @GetMapping("/{id}/delete-impact")
    public ApiResponse<Map<String, Object>> deleteImpact(@PathVariable long id) {
        return ApiResponse.ok(Map.of(
                "tableFeatures", count("clinical_record", "patient_id", id),
                "diagnosisRecords", count("diagnosis_record", "patient_id", id),
                "mriExams", count("mri_exam", "patient_id", id),
                "predictions", count("prediction_task", "patient_id", id),
                "reports", jdbcTemplate.queryForObject("SELECT COUNT(*) FROM report r JOIN prediction_task t ON t.id=r.prediction_task_id WHERE t.patient_id=?", Long.class, id)
        ));
    }

    @DeleteMapping("/{id}")
    @Transactional
    public ApiResponse<Void> delete(@PathVariable long id, @RequestParam(defaultValue = "false") boolean confirmed) {
        adminGuard.requireAdmin();
        Map<String, Object> impact = deleteImpact(id).data();
        long predictions = ((Number) impact.get("predictions")).longValue();
        long reports = ((Number) impact.get("reports")).longValue();
        if ((predictions > 0 || reports > 0) && !confirmed) {
            throw new BusinessException("患者已有预测结果或报告，需要再次确认删除");
        }
        List<String> managedPaths = new ArrayList<>(jdbcTemplate.queryForList(
                "SELECT r.file_path FROM report r JOIN prediction_task t ON t.id=r.prediction_task_id WHERE t.patient_id=?",
                String.class, id));
        managedPaths.addAll(jdbcTemplate.queryForList(
                "SELECT visualization_artifact_path FROM prediction_task WHERE patient_id=? " +
                        "AND visualization_artifact_path IS NOT NULL", String.class, id));
        for (Map<String, Object> row : jdbcTemplate.queryForList(
                "SELECT s.axial_path,s.coronal_path,s.sagittal_path FROM report_snapshot s " +
                        "JOIN prediction_task t ON t.id=s.prediction_task_id WHERE t.patient_id=?", id)) {
            for (String key : List.of("axial_path", "coronal_path", "sagittal_path")) {
                String path = String.valueOf(row.getOrDefault(key, "")).trim();
                if (!path.isBlank()) managedPaths.add(path);
            }
        }
        List<Path> mriDirectories = jdbcTemplate.queryForList(
                "SELECT f.storage_path FROM mri_file f JOIN mri_exam e ON e.id=f.exam_id WHERE e.patient_id=?",
                String.class, id).stream().map(raw -> Path.of(raw).toAbsolutePath().normalize().getParent())
                .filter(Objects::nonNull).distinct().toList();
        registerPatientFileCleanup(id, mriDirectories, managedPaths);
        if (count("prediction_task", "patient_id", id) > 0) {
            jdbcTemplate.update("DELETE r FROM report r JOIN prediction_task t ON t.id=r.prediction_task_id WHERE t.patient_id=?", id);
            jdbcTemplate.update("DELETE FROM prediction_task WHERE patient_id=?", id);
        }
        jdbcTemplate.update("DELETE FROM clinical_record WHERE patient_id=?", id);
        jdbcTemplate.update("DELETE FROM diagnosis_record WHERE patient_id=?", id);
        jdbcTemplate.update("DELETE FROM mri_exam WHERE patient_id=?", id);
        int affected = jdbcTemplate.update("DELETE FROM patient WHERE id=?", id);
        if (affected == 0) {
            throw new BusinessException("患者不存在");
        }
        auditService.record("PATIENT_DELETE", "patient", id, true, String.valueOf(impact));
        databaseSequenceService.normalizeAfterCommit("report", "prediction_task", "mri_file", "mri_exam", "clinical_record", "diagnosis_record", "patient");
        return ApiResponse.ok();
    }

    private void registerPatientFileCleanup(long patientId, List<Path> mriDirectories, List<String> managedPaths) {
        Runnable cleanup = () -> {
            List<String> errors = new ArrayList<>();
            for (String rawPath : managedPaths) {
                try {
                    Path path = Path.of(rawPath).toAbsolutePath().normalize();
                    if (!path.startsWith(storageRoot)) {
                        errors.add("文件路径不在存储根目录: " + path);
                        continue;
                    }
                    Files.deleteIfExists(path);
                } catch (Exception exception) {
                    errors.add("文件清理失败: " + rawPath + " - " + exception.getMessage());
                }
            }
            mriDirectories.forEach(directory -> deleteDirectory(directory, errors));
            if (!errors.isEmpty()) {
                auditService.record("PATIENT_FILE_CLEANUP_FAILED", "patient", patientId, false,
                        String.join(" | ", errors));
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    if (status == TransactionSynchronization.STATUS_COMMITTED) {
                        cleanup.run();
                    }
                }
            });
        } else {
            cleanup.run();
        }
    }

    private void deleteDirectory(Path path, List<String> errors) {
        if (path == null || !Files.exists(path)) {
            return;
        }
        if (!path.startsWith(storageRoot)) {
            errors.add("MRI 路径不在存储根目录: " + path);
            return;
        }
        try (var stream = Files.walk(path)) {
            stream.sorted(Comparator.reverseOrder()).forEach(item -> {
                try {
                    Files.deleteIfExists(item);
                } catch (IOException exception) {
                    errors.add("MRI 文件清理失败: " + item + " - " + exception.getMessage());
                }
            });
        } catch (IOException exception) {
            errors.add("MRI 目录扫描失败: " + path + " - " + exception.getMessage());
        }
    }

    private long count(String table, String column, long id) {
        Long value = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE " + column + "=?", Long.class, id);
        return value == null ? 0 : value;
    }

    private Date toSqlDate(LocalDate value) {
        return value == null ? null : Date.valueOf(value);
    }

    private String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    public record PatientRequest(@NotBlank String patientCode, String patientName, String sex,
                                 LocalDate birthDate, String notes) {}
}
