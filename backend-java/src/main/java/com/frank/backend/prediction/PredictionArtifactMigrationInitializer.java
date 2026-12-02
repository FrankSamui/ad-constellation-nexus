package com.frank.backend.prediction;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

@Component
@Order(15)
public class PredictionArtifactMigrationInitializer implements ApplicationRunner {
    private static final Logger LOGGER = LoggerFactory.getLogger(PredictionArtifactMigrationInitializer.class);
    private static final long MIGRATION_THRESHOLD_BYTES = 4L * 1024L * 1024L;
    private final JdbcTemplate jdbcTemplate;
    private final PredictionArtifactService artifactService;

    public PredictionArtifactMigrationInitializer(JdbcTemplate jdbcTemplate,
                                                  PredictionArtifactService artifactService) {
        this.jdbcTemplate = jdbcTemplate;
        this.artifactService = artifactService;
    }

    @Override
    public void run(ApplicationArguments args) {
        List<Long> taskIds = jdbcTemplate.queryForList(
                "SELECT id FROM prediction_task WHERE visualization_artifact_path IS NULL " +
                        "AND visualization_json IS NOT NULL AND OCTET_LENGTH(visualization_json)>=? ORDER BY id",
                Long.class, MIGRATION_THRESHOLD_BYTES);
        int migrated = 0;
        for (Long taskId : taskIds) {
            PredictionArtifactService.StoredArtifact staged = null;
            try {
                staged = streamLegacyVisualization(taskId);
                if (staged == null) continue;
                int updated = jdbcTemplate.update(
                        "UPDATE prediction_task SET visualization_json=?,visualization_artifact_path=?," +
                                "visualization_artifact_sha256=?,visualization_artifact_size=?,visualization_artifact_version=? " +
                                "WHERE id=? AND visualization_artifact_path IS NULL",
                        artifactService.manifestJson(staged, null), staged.path(), staged.sha256(), staged.size(), staged.version(), taskId);
                if (updated == 1) {
                    artifactService.completeReplacement(null, staged);
                    migrated++;
                } else {
                    artifactService.discard(staged);
                }
            } catch (Exception exception) {
                artifactService.discard(staged);
                LOGGER.warn("历史预测 {} 的可视化载荷迁移失败：{}", taskId, rootMessage(exception));
            }
        }
        if (migrated > 0) {
            LOGGER.info("数据库升级：已将 {} 条大型预测可视化载荷迁移到压缩文件", migrated);
        }
    }


    private PredictionArtifactService.StoredArtifact streamLegacyVisualization(long taskId) {
        return jdbcTemplate.execute((ConnectionCallback<PredictionArtifactService.StoredArtifact>) connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT visualization_json FROM prediction_task WHERE id=?",
                    ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY)) {
                statement.setLong(1, taskId);
                statement.setFetchSize(Integer.MIN_VALUE);
                try (ResultSet result = statement.executeQuery()) {
                    if (!result.next()) return null;
                    try (var reader = result.getCharacterStream(1)) {
                        if (reader == null) return null;
                        return artifactService.stageVisualizationJson(taskId, reader);
                    } catch (Exception exception) {
                        throw new SQLException("历史预测可视化载荷写入失败", exception);
                    }
                }
            }
        });
    }

    private String rootMessage(Throwable throwable) {
        Throwable current = throwable;
        while (current.getCause() != null && current.getCause() != current) current = current.getCause();
        String message = current.getMessage();
        return message == null || message.isBlank() ? current.getClass().getSimpleName() : message;
    }
}
