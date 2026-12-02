package com.frank.backend.diagnosis;

import com.frank.backend.audit.AuditService;
import com.frank.backend.auth.AdminGuard;
import com.frank.backend.auth.AuthContext;
import com.frank.backend.common.ApiResponse;
import com.frank.backend.common.BusinessException;
import com.frank.backend.common.DatabaseSequenceService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.sql.Timestamp;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/diagnosis-records")
public class DiagnosisRecordController {
    private final JdbcTemplate jdbcTemplate;
    private final AuditService auditService;
    private final AdminGuard adminGuard;
    private final DatabaseSequenceService databaseSequenceService;

    public DiagnosisRecordController(JdbcTemplate jdbcTemplate, AuditService auditService, AdminGuard adminGuard,
                                     DatabaseSequenceService databaseSequenceService) {
        this.jdbcTemplate = jdbcTemplate;
        this.auditService = auditService;
        this.adminGuard = adminGuard;
        this.databaseSequenceService = databaseSequenceService;
    }

    @GetMapping
    public ApiResponse<List<Map<String, Object>>> list(@RequestParam long patientId) {
        ensurePatient(patientId);
        return ApiResponse.ok(jdbcTemplate.queryForList(
                "SELECT d.*,p.patient_code FROM diagnosis_record d JOIN patient p ON p.id=d.patient_id " +
                        "WHERE d.patient_id=? ORDER BY d.diagnosis_time DESC,d.id DESC", patientId));
    }

    @GetMapping("/{id}")
    public ApiResponse<Map<String, Object>> detail(@PathVariable long id) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT d.*,p.patient_code FROM diagnosis_record d JOIN patient p ON p.id=d.patient_id WHERE d.id=?", id);
        if (rows.isEmpty()) {
            throw new BusinessException("诊断记录不存在");
        }
        return ApiResponse.ok(rows.getFirst());
    }

    @PostMapping
    @Transactional
    public ApiResponse<Map<String, Object>> create(@Valid @RequestBody DiagnosisRequest request) {
        ensurePatient(request.patientId());
        Timestamp diagnosisTime = parseDiagnosisTime(request.diagnosisTime());
        jdbcTemplate.update(
                "INSERT INTO diagnosis_record(patient_id,diagnosis_time,diagnosis_text,created_by) VALUES(?,?,?,?)",
                request.patientId(), diagnosisTime, request.diagnosis().trim(), AuthContext.get().id());
        Long id = jdbcTemplate.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        auditService.record("DIAGNOSIS_CREATE", "diagnosis_record", id, true, request.diagnosisTime());
        return detail(id);
    }

    @PutMapping("/{id}")
    @Transactional
    public ApiResponse<Map<String, Object>> update(@PathVariable long id, @Valid @RequestBody DiagnosisRequest request) {
        ensurePatient(request.patientId());
        int affected = jdbcTemplate.update(
                "UPDATE diagnosis_record SET patient_id=?,diagnosis_time=?,diagnosis_text=? WHERE id=?",
                request.patientId(), parseDiagnosisTime(request.diagnosisTime()), request.diagnosis().trim(), id);
        if (affected == 0) {
            throw new BusinessException("诊断记录不存在");
        }
        auditService.record("DIAGNOSIS_UPDATE", "diagnosis_record", id, true, request.diagnosisTime());
        return detail(id);
    }

    @DeleteMapping("/{id}")
    @Transactional
    public ApiResponse<Void> delete(@PathVariable long id) {
        adminGuard.requireAdmin();
        if (jdbcTemplate.update("DELETE FROM diagnosis_record WHERE id=?", id) == 0) {
            throw new BusinessException("诊断记录不存在");
        }
        auditService.record("DIAGNOSIS_DELETE", "diagnosis_record", id, true, null);
        databaseSequenceService.normalizeAfterCommit("diagnosis_record");
        return ApiResponse.ok();
    }

    private void ensurePatient(long patientId) {
        Long count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM patient WHERE id=?", Long.class, patientId);
        if (count == null || count == 0) {
            throw new BusinessException("患者不存在");
        }
    }

    static Timestamp parseDiagnosisTime(String value) {
        try {
            return Timestamp.valueOf(value.trim().replace('T', ' '));
        } catch (RuntimeException exception) {
            throw new BusinessException("诊断时间格式无效");
        }
    }

    public record DiagnosisRequest(@NotNull Long patientId, @NotBlank String diagnosisTime,
                                   @NotBlank String diagnosis) {}
}
