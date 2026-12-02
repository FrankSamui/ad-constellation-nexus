package com.frank.backend.clinical;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import com.frank.backend.audit.AuditService;
import com.frank.backend.auth.AuthContext;
import com.frank.backend.auth.AdminGuard;
import com.frank.backend.common.ApiResponse;
import com.frank.backend.common.BusinessException;
import com.frank.backend.common.DatabaseSequenceService;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.math.BigDecimal;
import java.sql.Date;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.*;

@RestController
@RequestMapping("/clinical-records")
public class ClinicalController {
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final AuditService auditService;
    private final AdminGuard adminGuard;
    private final DatabaseSequenceService databaseSequenceService;

    public ClinicalController(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper, AuditService auditService, AdminGuard adminGuard,
                              DatabaseSequenceService databaseSequenceService) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.auditService = auditService;
        this.adminGuard = adminGuard;
        this.databaseSequenceService = databaseSequenceService;
    }

    @GetMapping
    public ApiResponse<List<Map<String, Object>>> list(@RequestParam long patientId) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("SELECT c.*,p.patient_code," +
                "(SELECT COUNT(*) FROM clinical_record s WHERE s.patient_id=c.patient_id AND " +
                "(s.record_date<c.record_date OR (s.record_date=c.record_date AND s.id<=c.id))) sequence_no " +
                "FROM clinical_record c JOIN patient p ON p.id=c.patient_id WHERE c.patient_id=? " +
                "ORDER BY c.record_date DESC,c.id DESC", patientId);
        rows.forEach(this::expandFeatures);
        return ApiResponse.ok(rows);
    }

    @GetMapping("/{id}")
    public ApiResponse<Map<String, Object>> detail(@PathVariable long id) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("SELECT c.*,p.patient_code FROM clinical_record c JOIN patient p ON p.id=c.patient_id WHERE c.id=?", id);
        if (rows.isEmpty()) {
            throw new BusinessException("表格特征不存在");
        }
        Map<String, Object> row = new LinkedHashMap<>(rows.getFirst());
        expandFeatures(row);
        return ApiResponse.ok(row);
    }

    @PostMapping
    @Transactional
    public ApiResponse<Map<String, Object>> create(@Valid @RequestBody ClinicalRequest request) throws Exception {
        ensurePatient(request.patientId());
        jdbcTemplate.update("INSERT INTO clinical_record(patient_id,record_date,source,notes,features_json,created_by) VALUES(?,?,?,?,?,?)",
                request.patientId(), Date.valueOf(request.recordDate()), request.source(), request.notes(), objectMapper.writeValueAsString(normalizeFeatures(request.features())), AuthContext.get().id());
        Long id = jdbcTemplate.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        auditService.record("CLINICAL_CREATE", "clinical_record", id, true, request.recordDate().toString());
        return detail(id);
    }

    @PutMapping("/{id}")
    @Transactional
    public ApiResponse<Map<String, Object>> update(@PathVariable long id, @Valid @RequestBody ClinicalRequest request) throws Exception {
        int affected = jdbcTemplate.update("UPDATE clinical_record SET patient_id=?,record_date=?,source=?,notes=?,features_json=? WHERE id=?",
                request.patientId(), Date.valueOf(request.recordDate()), request.source(), request.notes(), objectMapper.writeValueAsString(normalizeFeatures(request.features())), id);
        if (affected == 0) {
            throw new BusinessException("表格特征不存在");
        }
        auditService.record("CLINICAL_UPDATE", "clinical_record", id, true, request.recordDate().toString());
        return detail(id);
    }

    @DeleteMapping("/{id}")
    @Transactional
    public ApiResponse<Void> delete(@PathVariable long id) {
        adminGuard.requireAdmin();
        Long used = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM prediction_task WHERE clinical_record_id=?", Long.class, id);
        if (used != null && used > 0) {
            throw new BusinessException("该表格特征已被历史预测引用，不能删除");
        }
        if (jdbcTemplate.update("DELETE FROM clinical_record WHERE id=?", id) == 0) {
            throw new BusinessException("表格特征不存在");
        }
        auditService.record("CLINICAL_DELETE", "clinical_record", id, true, null);
        databaseSequenceService.normalizeAfterCommit("clinical_record");
        return ApiResponse.ok();
    }

    @GetMapping("/match")
    public ApiResponse<Map<String, Object>> match(@RequestParam long patientId, @RequestParam LocalDate mriDate) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT c.*,(SELECT COUNT(*) FROM clinical_record s WHERE s.patient_id=c.patient_id AND " +
                        "(s.record_date<c.record_date OR (s.record_date=c.record_date AND s.id<=c.id))) sequence_no " +
                        "FROM clinical_record c WHERE c.patient_id=? AND ABS(DATEDIFF(c.record_date,?))<=30 " +
                        "ORDER BY ABS(DATEDIFF(c.record_date,?)),c.record_date DESC,c.id DESC",
                patientId, Date.valueOf(mriDate), Date.valueOf(mriDate));
        if (rows.isEmpty()) {
            return ApiResponse.ok(Map.of("matched", false, "records", List.of()));
        }
        long nearestDifference = Math.abs(ChronoUnit.DAYS.between(toLocalDate(rows.getFirst().get("record_date")), mriDate));
        List<Map<String, Object>> nearestRecords = rows.stream()
                .filter(row -> Math.abs(ChronoUnit.DAYS.between(toLocalDate(row.get("record_date")), mriDate)) == nearestDifference)
                .map(row -> {
                    Map<String, Object> item = new LinkedHashMap<>(row);
                    expandFeatures(item);
                    item.put("dayDifference", nearestDifference);
                    return item;
                })
                .toList();
        return ApiResponse.ok(Map.of("matched", true, "multiple", nearestRecords.size() > 1, "records", nearestRecords, "dayDifference", nearestDifference));
    }

    @GetMapping("/longitudinal")
    public ApiResponse<Map<String, Object>> longitudinal(@RequestParam long patientId,
                                                         @RequestParam(required = false) LocalDate startDate,
                                                         @RequestParam(required = false) LocalDate endDate) {
        String sql = "SELECT c.*,(SELECT COUNT(*) FROM clinical_record s WHERE s.patient_id=c.patient_id AND " +
                "(s.record_date<c.record_date OR (s.record_date=c.record_date AND s.id<=c.id))) sequence_no " +
                "FROM clinical_record c WHERE c.patient_id=?";
        List<Object> params = new ArrayList<>();
        params.add(patientId);
        if (startDate != null) {
            sql += " AND c.record_date>=?";
            params.add(Date.valueOf(startDate));
        }
        if (endDate != null) {
            sql += " AND c.record_date<=?";
            params.add(Date.valueOf(endDate));
        }
        sql += " ORDER BY c.record_date,c.id";
        List<Map<String, Object>> records = jdbcTemplate.queryForList(sql, params.toArray());
        records.forEach(this::expandFeatures);
        Set<String> numericIndicators = new TreeSet<>();
        for (Map<String, Object> record : records) {
            Object features = record.get("features");
            if (features instanceof Map<?, ?> map) {
                map.forEach((key, value) -> {
                    if (value instanceof Number) numericIndicators.add(String.valueOf(key));
                });
            }
        }
        List<Map<String, Object>> timeline = new ArrayList<>();
        records.forEach(record -> timeline.add(Map.of("type", "CLINICAL", "date", record.get("record_date"), "id", record.get("id"), "label", "表格特征")));
        jdbcTemplate.queryForList("SELECT id,exam_date,status FROM mri_exam WHERE patient_id=? ORDER BY exam_date", patientId)
                .forEach(row -> timeline.add(Map.of("type", "MRI", "date", row.get("exam_date"), "id", row.get("id"),
                        "label", "MRI · " + mriStatusLabel(row.get("status")))));
        jdbcTemplate.queryForList("SELECT id,created_at,status FROM prediction_task WHERE patient_id=? ORDER BY created_at", patientId)
                .forEach(row -> timeline.add(Map.of("type", "PREDICTION", "date", row.get("created_at"), "id", row.get("id"),
                        "label", "预测 · " + predictionStatusLabel(row.get("status")))));
        timeline.sort(Comparator.comparing(item -> String.valueOf(item.get("date"))));
        return ApiResponse.ok(Map.of("records", records, "indicators", numericIndicators, "timeline", timeline));
    }

    @PostMapping(value = "/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Transactional
    public ApiResponse<Map<String, Object>> importExcel(@RequestPart("file") MultipartFile file,
                                                         @RequestParam(defaultValue = "false") boolean commit) throws Exception {
        if (file.isEmpty()) {
            throw new BusinessException("Excel 文件为空");
        }

        List<ImportCandidate> candidates = new ArrayList<>();
        List<Map<String, Object>> rows = new ArrayList<>();
        List<Map<String, Object>> errors = new ArrayList<>();
        try (Workbook workbook = WorkbookFactory.create(file.getInputStream())) {
            Sheet sheet = workbook.getSheetAt(0);
            if (sheet.getPhysicalNumberOfRows() < 2) {
                throw new BusinessException("Excel 中没有数据行");
            }
            Row header = sheet.getRow(sheet.getFirstRowNum());
            Map<Integer, String> columns = new LinkedHashMap<>();
            for (Cell cell : header) {
                columns.put(cell.getColumnIndex(), cell.getStringCellValue().trim());
            }
            for (int rowIndex = header.getRowNum() + 1; rowIndex <= sheet.getLastRowNum(); rowIndex++) {
                Row row = sheet.getRow(rowIndex);
                if (row == null || rowIsBlank(row, columns.keySet())) {
                    continue;
                }
                int displayRow = rowIndex + 1;
                try {
                    Map<String, Object> values = new LinkedHashMap<>();
                    columns.forEach((index, name) -> values.put(name, cellValue(row.getCell(index))));
                    String patientCode = Objects.toString(values.remove("patient_code"), "").trim();
                    LocalDate recordDate = parseDate(values.remove("record_date"));
                    String source = Objects.toString(values.remove("source"), "Excel导入").trim();
                    String notes = Objects.toString(values.remove("notes"), "").trim();
                    if (patientCode.isBlank() || recordDate == null) {
                        throw new IllegalArgumentException("patient_code 和 record_date 必填");
                    }
                    List<Map<String, Object>> patients = jdbcTemplate.queryForList(
                            "SELECT id FROM patient WHERE patient_code=?", patientCode);
                    if (patients.isEmpty()) {
                        throw new IllegalArgumentException("患者编号不存在");
                    }
                    long patientId = ((Number) patients.getFirst().get("id")).longValue();
                    Map<String, Object> features = normalizeFeatures(values);
                    candidates.add(new ImportCandidate(
                            displayRow,
                            patientCode,
                            patientId,
                            recordDate,
                            source.isBlank() ? "Excel导入" : source,
                            notes,
                            features,
                            featureSignature(features)
                    ));
                } catch (Exception exception) {
                    errors.add(importError(displayRow, null, null, exception.getMessage()));
                }
            }
        }

        Map<ImportKey, List<ImportCandidate>> grouped = new LinkedHashMap<>();
        for (ImportCandidate candidate : candidates) {
            grouped.computeIfAbsent(new ImportKey(candidate.patientId(), candidate.recordDate()), ignored -> new ArrayList<>())
                    .add(candidate);
        }

        List<ImportCandidate> ready = new ArrayList<>();
        int skippedCount = 0;
        for (List<ImportCandidate> group : grouped.values()) {
            Set<String> uploadedSignatures = new LinkedHashSet<>();
            group.forEach(candidate -> uploadedSignatures.add(candidate.signature()));
            if (uploadedSignatures.size() > 1) {
                String reason = "同一患者编号和日期在 Excel 中出现了不同的表格记录";
                for (ImportCandidate candidate : group) {
                    errors.add(importError(candidate.row(), candidate.patientCode(), candidate.recordDate(), reason));
                }
                continue;
            }

            ImportCandidate primary = group.getFirst();
            List<Map<String, Object>> existingRows = jdbcTemplate.queryForList(
                    "SELECT features_json FROM clinical_record WHERE patient_id=? AND record_date=? ORDER BY id",
                    primary.patientId(), Date.valueOf(primary.recordDate()));
            Set<String> existingSignatures = new LinkedHashSet<>();
            for (Map<String, Object> existing : existingRows) {
                existingSignatures.add(featureSignature(readFeatures(existing.get("features_json"))));
            }

            if (!existingSignatures.isEmpty() &&
                    (existingSignatures.size() > 1 || !existingSignatures.contains(primary.signature()))) {
                String reason = "数据库已有相同患者编号和日期、但特征数据不同的表格记录";
                for (ImportCandidate candidate : group) {
                    errors.add(importError(candidate.row(), candidate.patientCode(), candidate.recordDate(), reason));
                }
                continue;
            }

            if (!existingSignatures.isEmpty()) {
                for (ImportCandidate candidate : group) {
                    rows.add(importRow(candidate, "SKIPPED_EXISTING", "数据库中已有完全相同的表格记录", true));
                    skippedCount++;
                }
                continue;
            }

            ready.add(primary);
            rows.add(importRow(primary, "READY", "可以导入", false));
            for (int index = 1; index < group.size(); index++) {
                ImportCandidate duplicate = group.get(index);
                rows.add(importRow(duplicate, "SKIPPED_DUPLICATE", "Excel 中的完全相同记录已合并", true));
                skippedCount++;
            }
        }

        int committedCount = 0;
        if (commit) {
            for (ImportCandidate candidate : ready) {
                jdbcTemplate.update(
                        "INSERT INTO clinical_record(patient_id,record_date,source,notes,features_json,created_by) VALUES(?,?,?,?,?,?)",
                        candidate.patientId(),
                        Date.valueOf(candidate.recordDate()),
                        candidate.source(),
                        candidate.notes(),
                        objectMapper.writeValueAsString(candidate.features()),
                        AuthContext.get().id()
                );
                committedCount++;
            }
        }

        auditService.record(
                commit ? "CLINICAL_IMPORT" : "CLINICAL_IMPORT_PREVIEW",
                "clinical_record",
                null,
                errors.isEmpty(),
                "ready=" + ready.size() + ", committed=" + committedCount +
                        ", skipped=" + skippedCount + ", rejected=" + errors.size()
        );
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("committed", commit);
        result.put("successCount", commit ? committedCount : ready.size());
        result.put("readyCount", ready.size());
        result.put("committedCount", committedCount);
        result.put("skippedCount", skippedCount);
        result.put("failureCount", errors.size());
        result.put("rows", rows);
        result.put("errors", errors);
        return ApiResponse.ok(result);
    }

    @GetMapping("/export")
    public void exportExcel(@RequestParam long patientId, HttpServletResponse response) throws IOException {
        List<Map<String, Object>> records = jdbcTemplate.queryForList("SELECT c.*,p.patient_code FROM clinical_record c JOIN patient p ON p.id=c.patient_id WHERE c.patient_id=? ORDER BY c.record_date", patientId);
        Set<String> features = new TreeSet<>();
        records.forEach(row -> features.addAll(readFeatures(row.get("features_json")).keySet()));
        try (Workbook workbook = new XSSFWorkbook()) {
            Sheet sheet = workbook.createSheet("table_features");
            Row header = sheet.createRow(0);
            List<String> columns = new ArrayList<>(List.of("patient_code", "record_date", "source", "notes"));
            columns.addAll(features);
            for (int i = 0; i < columns.size(); i++) header.createCell(i).setCellValue(columns.get(i));
            int rowIndex = 1;
            for (Map<String, Object> record : records) {
                Row row = sheet.createRow(rowIndex++);
                Map<String, Object> featureMap = readFeatures(record.get("features_json"));
                for (int i = 0; i < columns.size(); i++) {
                    String column = columns.get(i);
                    Object value = switch (column) {
                        case "patient_code" -> record.get("patient_code");
                        case "record_date" -> record.get("record_date");
                        case "source" -> record.get("source");
                        case "notes" -> record.get("notes");
                        default -> featureMap.get(column);
                    };
                    if (value instanceof Number number) row.createCell(i).setCellValue(number.doubleValue());
                    else row.createCell(i).setCellValue(value == null ? "" : String.valueOf(value));
                }
            }
            response.setContentType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
            response.setHeader("Content-Disposition", "attachment; filename=table_features.xlsx");
            workbook.write(response.getOutputStream());
        }
        auditService.record("CLINICAL_EXPORT", "patient", patientId, true, null);
    }

    private boolean rowIsBlank(Row row, Set<Integer> columnIndexes) {
        for (Integer index : columnIndexes) {
            Object value = cellValue(row.getCell(index));
            if (value != null && !String.valueOf(value).isBlank()) {
                return false;
            }
        }
        return true;
    }

    private String featureSignature(Map<String, Object> features) throws Exception {
        Map<String, String> canonical = new TreeMap<>();
        features.forEach((key, value) -> canonical.put(key, canonicalFeatureValue(value)));
        return objectMapper.writeValueAsString(canonical);
    }

    private String canonicalFeatureValue(Object value) {
        if (value instanceof Number number) {
            try {
                return "N:" + new BigDecimal(number.toString()).stripTrailingZeros().toPlainString();
            } catch (NumberFormatException ignored) {
                return "N:" + number;
            }
        }
        if (value instanceof Boolean bool) {
            return "B:" + bool;
        }
        return "S:" + Objects.toString(value, "").trim();
    }

    private Map<String, Object> importRow(ImportCandidate candidate, String status, String message, boolean duplicate) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("row", candidate.row());
        item.put("patientCode", candidate.patientCode());
        item.put("patientId", candidate.patientId());
        item.put("recordDate", candidate.recordDate());
        item.put("duplicate", duplicate);
        item.put("status", status);
        item.put("message", message);
        item.put("features", candidate.features());
        return item;
    }

    private Map<String, Object> importError(int row, String patientCode, LocalDate recordDate, String reason) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("row", row);
        if (patientCode != null) item.put("patientCode", patientCode);
        if (recordDate != null) item.put("recordDate", recordDate);
        item.put("reason", reason == null || reason.isBlank() ? "无法解析该记录" : reason);
        return item;
    }

    private String mriStatusLabel(Object value) {
        return switch (String.valueOf(value)) {
            case "UPLOADING" -> "上传中";
            case "VALIDATING" -> "检查中";
            case "READY" -> "可用";
            case "VALIDATION_FAILED" -> "校验失败";
            default -> String.valueOf(value);
        };
    }

    private String predictionStatusLabel(Object value) {
        return switch (String.valueOf(value)) {
            case "CREATED" -> "准备中";
            case "VALIDATING" -> "检查数据";
            case "QUEUED" -> "等待分析";
            case "RUNNING" -> "分析中";
            case "SUCCEEDED" -> "已完成";
            case "FAILED" -> "失败";
            case "TIMEOUT" -> "超时";
            case "CANCELLED" -> "已取消";
            default -> String.valueOf(value);
        };
    }

    private void ensurePatient(long patientId) {
        Long count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM patient WHERE id=?", Long.class, patientId);
        if (count == null || count == 0) throw new BusinessException("患者不存在");
    }

    private Map<String, Object> normalizeFeatures(Map<String, Object> features) {
        Map<String, Object> normalized = new LinkedHashMap<>();
        if (features == null) return normalized;
        features.forEach((key, value) -> {
            if (key == null || key.isBlank() || value == null || String.valueOf(value).isBlank()) return;
            if (value instanceof Number || value instanceof Boolean) normalized.put(key.trim(), value);
            else {
                try { normalized.put(key.trim(), Double.parseDouble(String.valueOf(value).trim())); }
                catch (NumberFormatException exception) { normalized.put(key.trim(), String.valueOf(value).trim()); }
            }
        });
        return normalized;
    }

    private void expandFeatures(Map<String, Object> row) {
        row.put("features", readFeatures(row.get("features_json")));
    }

    private Map<String, Object> readFeatures(Object value) {
        if (value == null) return new LinkedHashMap<>();
        try {
            return objectMapper.readValue(String.valueOf(value), new TypeReference<>() {});
        } catch (Exception exception) {
            return new LinkedHashMap<>();
        }
    }

    private Object cellValue(Cell cell) {
        if (cell == null) return null;
        return switch (cell.getCellType()) {
            case NUMERIC -> DateUtil.isCellDateFormatted(cell) ? cell.getLocalDateTimeCellValue().toLocalDate() : cell.getNumericCellValue();
            case BOOLEAN -> cell.getBooleanCellValue();
            case FORMULA -> cell.getCellFormula();
            default -> cell.getStringCellValue().trim();
        };
    }

    private LocalDate toLocalDate(Object value) {
        if (value instanceof LocalDate date) return date;
        if (value instanceof Date date) return date.toLocalDate();
        if (value instanceof java.time.LocalDateTime dateTime) return dateTime.toLocalDate();
        String text = String.valueOf(value).trim();
        return LocalDate.parse(text.length() >= 10 ? text.substring(0, 10) : text);
    }

    private LocalDate parseDate(Object value) {
        if (value instanceof LocalDate date) return date;
        if (value instanceof java.time.LocalDateTime dateTime) return dateTime.toLocalDate();
        if (value == null || String.valueOf(value).isBlank()) return null;
        return LocalDate.parse(String.valueOf(value).trim());
    }

    private record ImportKey(long patientId, LocalDate recordDate) {}

    private record ImportCandidate(int row, String patientCode, long patientId, LocalDate recordDate,
                                   String source, String notes, Map<String, Object> features, String signature) {}

    public record ClinicalRequest(@NotNull Long patientId, @NotNull LocalDate recordDate, String source, String notes,
                                  @NotNull Map<String, Object> features) {}
}
