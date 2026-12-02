package com.frank.backend.storage;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.UUID;

@Service
public class StorageLayoutService {
    private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");
    private final Path storageRoot;

    public StorageLayoutService(@Value("${adnc.storage.root}") String storageRoot) {
        this.storageRoot = Path.of(storageRoot).toAbsolutePath().normalize();
    }

    public Path storageRoot() {
        return storageRoot;
    }

    public Path mriExamDirectory(String patientCode, LocalDate examDate, long examId) {
        return storageRoot.resolve("mri")
                .resolve("patient_" + safe(patientCode))
                .resolve("exam_" + examDate + "_" + String.format(Locale.ROOT, "%06d", examId))
                .normalize();
    }

    public String mriRolePrefix(String role) {
        return switch (String.valueOf(role).toUpperCase(Locale.ROOT)) {
            case "ORIGINAL" -> "original_mri";
            case "GM" -> "gray_matter";
            case "DEFORMATION" -> "deformation_field";
            default -> safe(role).toLowerCase(Locale.ROOT);
        };
    }

    public String mriFileName(String role, String extension) {
        return mriRolePrefix(role) + "_" + LocalDateTime.now().format(TIMESTAMP) + "_" +
                UUID.randomUUID().toString().substring(0, 8) + extension;
    }

    public Path reportDirectory(String patientCode, String taskNo) {
        return storageRoot.resolve("reports")
                .resolve("patient_" + safe(patientCode))
                .resolve("prediction_" + safe(taskNo))
                .normalize();
    }

    public String safe(String value) {
        String normalized = String.valueOf(value == null ? "unknown" : value).trim()
                .replaceAll("[^A-Za-z0-9._-]+", "_")
                .replaceAll("_+", "_")
                .replaceAll("^[._-]+|[._-]+$", "");
        return normalized.isBlank() ? "unknown" : normalized;
    }
}
