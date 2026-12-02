package com.frank.backend.common;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Set;

@Service
public class DatabaseSequenceService {
    private static final Logger LOGGER = LoggerFactory.getLogger(DatabaseSequenceService.class);
    private static final Set<String> ALLOWED_TABLES = Set.of(
            "patient",
            "clinical_record",
            "diagnosis_record",
            "mri_exam",
            "mri_file",
            "model_info",
            "prediction_task",
            "report"
    );

    private final JdbcTemplate jdbcTemplate;

    public DatabaseSequenceService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public void normalizeAfterCommit(String... tableNames) {
        Set<String> tables = new LinkedHashSet<>(Arrays.asList(tableNames));
        tables.forEach(this::validateTableName);
        Runnable normalize = () -> tables.forEach(table -> {
            try {
                normalizeNextValue(table);
            } catch (Exception exception) {
                LOGGER.warn("Failed to normalize AUTO_INCREMENT for table {}", table, exception);
            }
        });

        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    if (status == TransactionSynchronization.STATUS_COMMITTED) {
                        normalize.run();
                    }
                }
            });
        } else {
            normalize.run();
        }
    }

    private void normalizeNextValue(String tableName) {
        Long nextValue = jdbcTemplate.queryForObject(
                "SELECT COALESCE(MAX(id),0)+1 FROM `" + tableName + "`",
                Long.class
        );
        long safeNextValue = nextValue == null ? 1L : Math.max(1L, nextValue);
        jdbcTemplate.execute("ALTER TABLE `" + tableName + "` AUTO_INCREMENT = " + safeNextValue);
    }

    private void validateTableName(String tableName) {
        if (!ALLOWED_TABLES.contains(tableName)) {
            throw new IllegalArgumentException("Unsupported table for sequence normalization: " + tableName);
        }
    }
}
