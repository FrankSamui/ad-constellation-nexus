package com.frank.backend.storage;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import com.frank.backend.audit.AuditService;
import com.frank.backend.common.BusinessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.concurrent.atomic.AtomicBoolean;

import java.nio.file.*;
import java.util.*;

@Service
public class StorageOrganizerService {
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final StorageLayoutService layout;
    private final AuditService auditService;

    public StorageOrganizerService(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper,
                                   StorageLayoutService layout, AuditService auditService) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.layout = layout;
        this.auditService = auditService;
    }

    @Transactional
    public Map<String, Object> organize() throws Exception {
        Long active = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM prediction_task WHERE status IN ('CREATED','VALIDATING','QUEUED','RUNNING')", Long.class);
        if (active != null && active > 0) {
            throw new BusinessException("存在正在处理的预测，请完成后再整理存储目录");
        }
        List<MoveRecord> moves = new ArrayList<>();
        AtomicBoolean filesRestored = new AtomicBoolean(false);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    if (status != TransactionSynchronization.STATUS_COMMITTED && filesRestored.compareAndSet(false, true)) {
                        restoreMoves(moves);
                    }
                }
            });
        }
        Map<String, String> pathMapping = new LinkedHashMap<>();
        int mriCount = 0;
        int reportCount = 0;
        try {
            List<Map<String, Object>> mriRows = jdbcTemplate.queryForList(
                    "SELECT f.id,f.file_role,f.extension,f.storage_path,e.id exam_id,e.exam_date,p.patient_code " +
                            "FROM mri_file f JOIN mri_exam e ON e.id=f.exam_id JOIN patient p ON p.id=e.patient_id ORDER BY f.id");
            for (Map<String, Object> row : mriRows) {
                Path source = managedFile(row.get("storage_path"));
                if (source == null) continue;
                String role = String.valueOf(row.get("file_role"));
                Path directory = layout.mriExamDirectory(
                        String.valueOf(row.get("patient_code")),
                        localDate(row.get("exam_date")),
                        ((Number) row.get("exam_id")).longValue());
                String readablePrefix = layout.mriRolePrefix(role) + "_";
                boolean directoryReady = source.getParent() != null && source.getParent().equals(directory);
                boolean nameReady = source.getFileName().toString().startsWith(readablePrefix);
                if (directoryReady && nameReady) continue;
                String fileName = layout.mriFileName(role, String.valueOf(row.get("extension")));
                Path target = directory.resolve(fileName).normalize();
                move(source, target);
                moves.add(new MoveRecord(source, target));
                pathMapping.put(source.toString(), target.toString());
                jdbcTemplate.update("UPDATE mri_file SET internal_name=?,storage_path=? WHERE id=?",
                        fileName, target.toString(), row.get("id"));
                mriCount++;
            }

            for (Map<String, Object> row : jdbcTemplate.queryForList(
                    "SELECT id,input_snapshot_json FROM prediction_task")) {
                JsonNode root = objectMapper.readTree(String.valueOf(row.get("input_snapshot_json")));
                boolean changed = false;
                JsonNode files = root.path("mriFiles");
                if (files instanceof ArrayNode array) {
                    for (JsonNode item : array) {
                        if (!(item instanceof ObjectNode file)) continue;
                        String oldPath = file.path("storage_path").asText("");
                        String newPath = pathMapping.get(oldPath);
                        if (newPath != null) {
                            file.put("storage_path", newPath);
                            file.put("internal_name", Path.of(newPath).getFileName().toString());
                            changed = true;
                        }
                    }
                }
                if (changed) {
                    jdbcTemplate.update("UPDATE prediction_task SET input_snapshot_json=? WHERE id=?",
                            objectMapper.writeValueAsString(root), row.get("id"));
                }
            }

            List<Map<String, Object>> reportRows = jdbcTemplate.queryForList(
                    "SELECT r.id,r.report_no,r.file_path,t.task_no,p.patient_code FROM report r " +
                            "JOIN prediction_task t ON t.id=r.prediction_task_id JOIN patient p ON p.id=t.patient_id ORDER BY r.id");
            for (Map<String, Object> row : reportRows) {
                Path source = managedFile(row.get("file_path"));
                if (source == null) continue;
                Path directory = layout.reportDirectory(String.valueOf(row.get("patient_code")), String.valueOf(row.get("task_no")));
                String reportName = "report_" + layout.safe(String.valueOf(row.get("report_no"))) + ".pdf";
                boolean reportDirectoryReady = source.getParent() != null && source.getParent().equals(directory);
                boolean reportNameReady = source.getFileName().toString().equals(reportName);
                if (reportDirectoryReady && reportNameReady) continue;
                Path target = directory.resolve(reportName).normalize();
                move(source, target);
                moves.add(new MoveRecord(source, target));
                jdbcTemplate.update("UPDATE report SET file_path=? WHERE id=?", target.toString(), row.get("id"));
                reportCount++;
            }
            cleanupEmptyDirectories(layout.storageRoot().resolve("mri"));
            cleanupEmptyDirectories(layout.storageRoot().resolve("reports"));
            auditService.record("STORAGE_ORGANIZE", "storage", null, true,
                    "mri=" + mriCount + ",reports=" + reportCount);
            return Map.of("mriFilesMoved", mriCount, "reportsMoved", reportCount, "root", layout.storageRoot().toString());
        } catch (Exception exception) {
            if (filesRestored.compareAndSet(false, true)) {
                restoreMoves(moves);
            }
            throw exception;
        }
    }

    private java.time.LocalDate localDate(Object value) {
        if (value instanceof java.time.LocalDate date) {
            return date;
        }
        if (value instanceof java.sql.Date date) {
            return date.toLocalDate();
        }
        if (value instanceof java.time.LocalDateTime dateTime) {
            return dateTime.toLocalDate();
        }
        String text = String.valueOf(value);
        return java.time.LocalDate.parse(text.length() >= 10 ? text.substring(0, 10) : text);
    }

    private void restoreMoves(List<MoveRecord> moves) {
        List<MoveRecord> reversed = new ArrayList<>(moves);
        Collections.reverse(reversed);
        for (MoveRecord record : reversed) {
            try {
                if (Files.isRegularFile(record.target())) {
                    move(record.target(), record.source());
                }
            } catch (Exception ignored) {
                // The database rollback remains authoritative; diagnostics will report any unrecoverable file move.
            }
        }
    }

    private Path managedFile(Object raw) {
        try {
            Path path = Path.of(String.valueOf(raw)).toAbsolutePath().normalize();
            return path.startsWith(layout.storageRoot()) && Files.isRegularFile(path) ? path : null;
        } catch (Exception ignored) {
            return null;
        }
    }

    private void move(Path source, Path target) throws Exception {
        Files.createDirectories(target.getParent());
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException exception) {
            Files.move(source, target);
        }
    }

    private void cleanupEmptyDirectories(Path root) {
        if (!Files.isDirectory(root)) return;
        try (var stream = Files.walk(root)) {
            stream.sorted(Comparator.reverseOrder()).filter(Files::isDirectory).filter(path -> !path.equals(root)).forEach(path -> {
                try (var entries = Files.list(path)) {
                    if (entries.findAny().isEmpty()) Files.deleteIfExists(path);
                } catch (Exception ignored) { }
            });
        } catch (Exception ignored) { }
    }

    private record MoveRecord(Path source, Path target) {}
}
