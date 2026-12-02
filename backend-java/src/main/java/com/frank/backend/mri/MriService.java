package com.frank.backend.mri;

import tools.jackson.databind.ObjectMapper;
import com.frank.backend.audit.AuditService;
import com.frank.backend.auth.AuthContext;
import com.frank.backend.common.BusinessException;
import com.frank.backend.common.DatabaseSequenceService;
import com.frank.backend.storage.StorageLayoutService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.multipart.MultipartFile;

import java.io.*;
import java.nio.file.*;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.*;

@Service
public class MriService {
    private static final Set<String> ALLOWED_EXTENSIONS = Set.of(".nii", ".nii.gz");
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final RestClient pythonRestClient;
    private final AuditService auditService;
    private final Path storageRoot;
    private final StorageLayoutService storageLayout;
    private final DatabaseSequenceService databaseSequenceService;

    public MriService(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper, RestClient pythonRestClient,
                      AuditService auditService, StorageLayoutService storageLayout, DatabaseSequenceService databaseSequenceService,
                      @Value("${adnc.storage.root}") String storageRoot) throws IOException {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.pythonRestClient = pythonRestClient;
        this.auditService = auditService;
        this.storageLayout = storageLayout;
        this.databaseSequenceService = databaseSequenceService;
        this.storageRoot = Path.of(storageRoot).toAbsolutePath().normalize();
        Files.createDirectories(this.storageRoot.resolve("mri"));
        Files.createDirectories(this.storageRoot.resolve("temp"));
    }

    @Transactional
    public Map<String, Object> createExam(long patientId, LocalDate examDate, String notes,
                                          MultipartFile original, MultipartFile gm, MultipartFile deformation) throws Exception {
        Map<String, Object> patient = requirePatient(patientId);
        validateUpload(original, "原始 MRI");
        validateUpload(gm, "GM 图像");
        validateUpload(deformation, "形变场");
        jdbcTemplate.update("INSERT INTO mri_exam(patient_id,exam_date,status,notes,created_by) VALUES(?,?,?,?,?)",
                patientId, java.sql.Date.valueOf(examDate), "UPLOADING", notes, AuthContext.get().id());
        Long examId = jdbcTemplate.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        if (examId == null) {
            throw new BusinessException("无法创建 MRI 检查记录");
        }
        Path examDir = storageLayout.mriExamDirectory(String.valueOf(patient.get("patient_code")), examDate, examId);
        try {
            Files.createDirectories(examDir);
            StoredFile nativeFile = storeToPath("ORIGINAL", original, examDir);
            StoredFile gmFile = storeToPath("GM", gm, examDir);
            StoredFile deformationFile = storeToPath("DEFORMATION", deformation, examDir);
            ensureNoDuplicate(List.of(nativeFile, gmFile, deformationFile), null);
            insertStored(examId, nativeFile);
            insertStored(examId, gmFile);
            insertStored(examId, deformationFile);
            jdbcTemplate.update("UPDATE mri_exam SET status='VALIDATING' WHERE id=?", examId);
            Map<String, Object> validation = validateWithPython(nativeFile.path(), gmFile.path(), deformationFile.path());
            if (!Boolean.TRUE.equals(validation.get("valid"))) {
                throw new BusinessException("MRI 文件校验失败: " + validation.getOrDefault("message", validation));
            }
            saveValidationMetadata(examId, validation);
            jdbcTemplate.update("UPDATE mri_exam SET status='READY',validation_message=? WHERE id=?",
                    objectMapper.writeValueAsString(validation), examId);
            auditService.record("MRI_CREATE", "mri_exam", examId, true, "三文件上传与校验");
            return getExam(examId);
        } catch (Exception exception) {
            deleteDirectory(examDir);
            throw exception;
        }
    }

    @Transactional
    public Map<String, Object> replaceFiles(long examId, MultipartFile original, MultipartFile gm, MultipartFile deformation) throws Exception {
        lockExam(examId);
        Map<String, Object> exam = getExam(examId);
        assertNotUsedByRunningTask(examId);
        validateUpload(original, "原始 MRI");
        validateUpload(gm, "GM 图像");
        validateUpload(deformation, "形变场");
        Path examDir = storageLayout.mriExamDirectory(String.valueOf(exam.get("patient_code")), localDate(exam.get("exam_date")), examId);
        Path staging = storageRoot.resolve("temp").resolve("replace-" + examId + "-" + UUID.randomUUID());
        Files.createDirectories(staging);
        try {
            StoredFile nativeFile = storeToPath("ORIGINAL", original, staging);
            StoredFile gmFile = storeToPath("GM", gm, staging);
            StoredFile deformationFile = storeToPath("DEFORMATION", deformation, staging);
            ensureNoDuplicate(List.of(nativeFile, gmFile, deformationFile), examId);
            Map<String, Object> validation = validateWithPython(nativeFile.path(), gmFile.path(), deformationFile.path());
            if (!Boolean.TRUE.equals(validation.get("valid"))) {
                throw new BusinessException("MRI 文件校验失败: " + validation.getOrDefault("message", validation));
            }
            Files.createDirectories(examDir);
            List<Path> oldPaths = jdbcTemplate.queryForList(
                    "SELECT storage_path FROM mri_file WHERE exam_id=?", String.class, examId).stream()
                    .map(path -> Path.of(path).toAbsolutePath().normalize()).toList();
            Long historyCount = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM prediction_task WHERE mri_exam_id=?", Long.class, examId);
            boolean preserveOldFiles = historyCount != null && historyCount > 0;
            List<Path> newPaths = new ArrayList<>();
            try {
                nativeFile = moveToDirectory(nativeFile, examDir, newPaths);
                gmFile = moveToDirectory(gmFile, examDir, newPaths);
                deformationFile = moveToDirectory(deformationFile, examDir, newPaths);
            } catch (Exception exception) {
                newPaths.forEach(this::deleteFileQuietly);
                throw exception;
            }
            registerReplacementCleanup(newPaths, oldPaths, preserveOldFiles);
            jdbcTemplate.update("DELETE FROM mri_file WHERE exam_id=?", examId);
            insertStored(examId, nativeFile);
            insertStored(examId, gmFile);
            insertStored(examId, deformationFile);
            saveValidationMetadata(examId, validation);
            jdbcTemplate.update("UPDATE mri_exam SET status='READY',validation_message=? WHERE id=?",
                    objectMapper.writeValueAsString(validation), examId);
            auditService.record("MRI_REPLACE_FILES", "mri_exam", examId, true, null);
            return getExam(examId);
        } finally {
            deleteDirectory(staging);
        }
    }

    @Transactional
    public void updateMetadata(long examId, LocalDate examDate, String notes) {
        int affected = jdbcTemplate.update("UPDATE mri_exam SET exam_date=COALESCE(?,exam_date),notes=? WHERE id=?",
                examDate == null ? null : java.sql.Date.valueOf(examDate), notes, examId);
        if (affected == 0) {
            throw new BusinessException("MRI 检查不存在");
        }
        auditService.record("MRI_UPDATE", "mri_exam", examId, true, String.valueOf(examDate));
    }

    public Map<String, Object> getExam(long examId) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT e.*,p.patient_code,p.patient_name FROM mri_exam e JOIN patient p ON p.id=e.patient_id WHERE e.id=?", examId);
        if (rows.isEmpty()) {
            throw new BusinessException("MRI 检查不存在");
        }
        Map<String, Object> result = new LinkedHashMap<>(rows.getFirst());
        result.put("files", jdbcTemplate.queryForList(
                "SELECT id,file_role,original_name,internal_name,extension,size_bytes,sha256,metadata_json,uploaded_at " +
                        "FROM mri_file WHERE exam_id=? ORDER BY FIELD(file_role,'ORIGINAL','GM','DEFORMATION')", examId));
        return result;
    }

    public Map<String, Object> getFile(long fileId) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("SELECT * FROM mri_file WHERE id=?", fileId);
        if (rows.isEmpty()) {
            throw new BusinessException("MRI 文件不存在");
        }
        Map<String, Object> file = new LinkedHashMap<>(rows.getFirst());
        Path path = Path.of(String.valueOf(file.get("storage_path"))).toAbsolutePath().normalize();
        if (!path.startsWith(storageRoot) || !Files.isRegularFile(path)) {
            throw new BusinessException("MRI 文件已丢失或路径非法");
        }
        file.put("path", path);
        return file;
    }

    public Map<String, Object> getViewableFile(long fileId) {
        Map<String, Object> file = getFile(fileId);
        String role = String.valueOf(file.get("file_role"));
        if (!Set.of("ORIGINAL", "GM").contains(role)) {
            throw new BusinessException("形变场仅用于分析，不能在 MRI 查看器中打开");
        }
        return file;
    }

    @Transactional
    public void deleteExam(long examId) {
        lockExam(examId);
        assertNotUsedByRunningTask(examId);
        Long history = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM prediction_task WHERE mri_exam_id=?", Long.class, examId);
        if (history != null && history > 0) {
            throw new BusinessException("该 MRI 已被历史预测引用，不能删除");
        }
        Map<String, Object> exam = getExam(examId);
        Path examDir = storageLayout.mriExamDirectory(String.valueOf(exam.get("patient_code")), localDate(exam.get("exam_date")), examId);
        registerDirectoryCleanup(examId, examDir);
        jdbcTemplate.update("DELETE FROM mri_exam WHERE id=?", examId);
        auditService.record("MRI_DELETE", "mri_exam", examId, true, null);
        databaseSequenceService.normalizeAfterCommit("mri_file", "mri_exam");
    }

    private LocalDate localDate(Object value) {
        if (value instanceof LocalDate date) {
            return date;
        }
        if (value instanceof java.sql.Date date) {
            return date.toLocalDate();
        }
        if (value instanceof java.time.LocalDateTime dateTime) {
            return dateTime.toLocalDate();
        }
        String text = String.valueOf(value);
        return LocalDate.parse(text.length() >= 10 ? text.substring(0, 10) : text);
    }

    private void lockExam(long examId) {
        List<Long> rows = jdbcTemplate.queryForList(
                "SELECT id FROM mri_exam WHERE id=? FOR UPDATE", Long.class, examId);
        if (rows.isEmpty()) {
            throw new BusinessException("MRI 检查不存在");
        }
    }

    private Map<String, Object> requirePatient(long patientId) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("SELECT id,patient_code FROM patient WHERE id=?", patientId);
        if (rows.isEmpty()) throw new BusinessException("患者不存在");
        return rows.getFirst();
    }

    private void assertNotUsedByRunningTask(long examId) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM prediction_task WHERE mri_exam_id=? AND status IN ('CREATED','VALIDATING','QUEUED','RUNNING')",
                Long.class, examId);
        if (count != null && count > 0) {
            throw new BusinessException("MRI 正在被预测记录使用");
        }
    }

    private void validateUpload(MultipartFile file, String label) {
        if (file == null || file.isEmpty()) {
            throw new BusinessException(label + "不能为空");
        }
        String originalName = Optional.ofNullable(file.getOriginalFilename()).orElse("").trim();
        String extension = extension(originalName);
        if (!ALLOWED_EXTENSIONS.contains(extension)) {
            throw new BusinessException(label + "仅支持 .nii 或 .nii.gz");
        }
        if (originalName.contains("..") || originalName.contains("/") || originalName.contains("\\")) {
            throw new BusinessException(label + "文件名非法");
        }
    }

    private StoredFile storeToPath(String role, MultipartFile file, Path directory) throws Exception {
        String originalName = Objects.requireNonNull(file.getOriginalFilename()).trim();
        String extension = extension(originalName);
        String internalName = storageLayout.mriFileName(role, extension);
        Path target = directory.resolve(internalName).normalize();
        if (!target.startsWith(directory)) {
            throw new BusinessException("文件路径非法");
        }
        try (InputStream input = file.getInputStream()) {
            Files.copy(input, target, StandardCopyOption.REPLACE_EXISTING);
        }
        long size = Files.size(target);
        String sha256 = sha256(target);
        return new StoredFile(role, originalName, internalName, extension, size, sha256, target);
    }

    private StoredFile moveToDirectory(StoredFile file, Path directory, List<Path> movedPaths) throws IOException {
        Path target = directory.resolve(file.path().getFileName()).toAbsolutePath().normalize();
        if (!target.startsWith(directory.toAbsolutePath().normalize())) {
            throw new BusinessException("文件路径非法");
        }
        try {
            Files.move(file.path(), target, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException exception) {
            Files.move(file.path(), target);
        }
        movedPaths.add(target);
        return file.withPath(target);
    }

    private void registerReplacementCleanup(List<Path> newPaths, List<Path> oldPaths, boolean preserveOldFiles) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            if (!preserveOldFiles) {
                oldPaths.forEach(this::deleteFileQuietly);
            }
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status != TransactionSynchronization.STATUS_COMMITTED) {
                    newPaths.forEach(MriService.this::deleteFileQuietly);
                } else if (!preserveOldFiles) {
                    oldPaths.forEach(MriService.this::deleteFileQuietly);
                }
            }
        });
    }

    private void deleteFileQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
        }
    }

    private void insertStored(long examId, StoredFile file) {
        jdbcTemplate.update("INSERT INTO mri_file(exam_id,file_role,original_name,internal_name,storage_path,extension,size_bytes,sha256,uploaded_by) " +
                        "VALUES(?,?,?,?,?,?,?,?,?)",
                examId, file.role(), file.originalName(), file.internalName(), file.path().toString(), file.extension(),
                file.size(), file.sha256(), AuthContext.get().id());
    }

    private void ensureNoDuplicate(List<StoredFile> files, Long excludedExamId) {
        Set<String> hashes = new HashSet<>();
        for (StoredFile file : files) {
            if (!hashes.add(file.sha256())) {
                throw new BusinessException("三个上传文件中存在内容重复");
            }
            Long count = excludedExamId == null
                    ? jdbcTemplate.queryForObject("SELECT COUNT(*) FROM mri_file WHERE sha256=?", Long.class, file.sha256())
                    : jdbcTemplate.queryForObject("SELECT COUNT(*) FROM mri_file WHERE sha256=? AND exam_id<>?", Long.class, file.sha256(), excludedExamId);
            if (count != null && count > 0) {
                throw new BusinessException("文件已存在于平台中: " + file.originalName());
            }
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> validateWithPython(Path original, Path gm, Path deformation) {
        MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
        body.add("original", new FileSystemResource(original));
        body.add("gm", new FileSystemResource(gm));
        body.add("deformation", new FileSystemResource(deformation));
        Map<String, Object> response = pythonRestClient.post().uri("/api/v1/nifti/validate")
                .contentType(MediaType.MULTIPART_FORM_DATA).body(body).retrieve().body(Map.class);
        if (response == null) {
            throw new BusinessException("计算服务未返回校验结果");
        }
        return response;
    }

    @SuppressWarnings("unchecked")
    private void saveValidationMetadata(long examId, Map<String, Object> validation) throws Exception {
        Object value = validation.get("files");
        if (!(value instanceof Map<?, ?> files)) {
            return;
        }
        Map<String, String> roles = Map.of("original", "ORIGINAL", "gm", "GM", "deformation", "DEFORMATION");
        for (Map.Entry<String, String> entry : roles.entrySet()) {
            Object metadata = files.get(entry.getKey());
            if (metadata != null) {
                jdbcTemplate.update("UPDATE mri_file SET metadata_json=? WHERE exam_id=? AND file_role=?",
                        objectMapper.writeValueAsString(metadata), examId, entry.getValue());
            }
        }
    }

    private String extension(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".nii.gz")) {
            return ".nii.gz";
        }
        if (lower.endsWith(".nii")) {
            return ".nii";
        }
        return "";
    }

    private String sha256(Path path) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream input = Files.newInputStream(path); DigestInputStream stream = new DigestInputStream(input, digest)) {
            stream.transferTo(OutputStream.nullOutputStream());
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private void registerDirectoryCleanup(long examId, Path directory) {
        Runnable cleanup = () -> {
            deleteDirectory(directory);
            if (Files.exists(directory)) {
                auditService.record("MRI_FILE_CLEANUP_FAILED", "mri_exam", examId, false,
                        "目录未能完全删除: " + directory);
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

    private void deleteDirectory(Path path) {
        if (path == null || !Files.exists(path)) {
            return;
        }
        try (var stream = Files.walk(path)) {
            stream.sorted(Comparator.reverseOrder()).forEach(item -> {
                try {
                    Files.deleteIfExists(item);
                } catch (IOException ignored) {
                }
            });
        } catch (IOException ignored) {
        }
    }

    private record StoredFile(String role, String originalName, String internalName, String extension,
                              long size, String sha256, Path path) {
        StoredFile withPath(Path newPath) {
            return new StoredFile(role, originalName, internalName, extension, size, sha256, newPath);
        }
    }
}
