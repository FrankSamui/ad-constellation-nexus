package com.frank.backend.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
@Order(1)
public class SchemaMigrationInitializer implements ApplicationRunner {
    private static final Logger LOGGER = LoggerFactory.getLogger(SchemaMigrationInitializer.class);
    private final JdbcTemplate jdbcTemplate;

    public SchemaMigrationInitializer(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!columnExists("patient", "patient_name")) {
            jdbcTemplate.execute("ALTER TABLE patient ADD COLUMN patient_name VARCHAR(100) NULL AFTER patient_code");
            LOGGER.info("数据库升级：patient.patient_name 已创建");
        }
        dropColumnIfExists("patient", "birth_year");
        dropColumnIfExists("patient", "education_years");
        addColumnIfMissing("prediction_task", "visualization_artifact_path", "VARCHAR(1000) NULL AFTER visualization_json");
        addColumnIfMissing("prediction_task", "visualization_artifact_sha256", "CHAR(64) NULL AFTER visualization_artifact_path");
        addColumnIfMissing("prediction_task", "visualization_artifact_size", "BIGINT NULL AFTER visualization_artifact_sha256");
        addColumnIfMissing("prediction_task", "visualization_artifact_version", "VARCHAR(30) NULL AFTER visualization_artifact_size");
        jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS report_snapshot (" +
                "prediction_task_id BIGINT PRIMARY KEY," +
                "render_version VARCHAR(30) NOT NULL," +
                "source_digest CHAR(64) NOT NULL," +
                "axial_path VARCHAR(1000) NOT NULL," +
                "coronal_path VARCHAR(1000) NOT NULL," +
                "sagittal_path VARCHAR(1000) NOT NULL," +
                "image_width INT NOT NULL," +
                "image_height INT NOT NULL," +
                "created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP," +
                "updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP," +
                "CONSTRAINT fk_report_snapshot_task FOREIGN KEY(prediction_task_id) REFERENCES prediction_task(id) ON DELETE CASCADE" +
                ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
    }


    private void addColumnIfMissing(String table, String column, String definition) {
        if (!columnExists(table, column)) {
            jdbcTemplate.execute("ALTER TABLE " + table + " ADD COLUMN " + column + " " + definition);
            LOGGER.info("数据库升级：{}.{} 已创建", table, column);
        }
    }

    private void dropColumnIfExists(String table, String column) {
        if (columnExists(table, column)) {
            jdbcTemplate.execute("ALTER TABLE " + table + " DROP COLUMN " + column);
            LOGGER.info("数据库升级：{}.{} 已移除", table, column);
        }
    }

    private boolean columnExists(String table, String column) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM information_schema.columns " +
                        "WHERE table_schema=DATABASE() AND table_name=? AND column_name=?",
                Integer.class,
                table,
                column
        );
        return count != null && count > 0;
    }
}
