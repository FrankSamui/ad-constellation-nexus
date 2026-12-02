package com.frank.backend.prediction;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
@Order(20)
public class PredictionRecoveryInitializer implements ApplicationRunner {
    private final JdbcTemplate jdbcTemplate;
    private final PredictionRunner predictionRunner;

    public PredictionRecoveryInitializer(JdbcTemplate jdbcTemplate, PredictionRunner predictionRunner) {
        this.jdbcTemplate = jdbcTemplate;
        this.predictionRunner = predictionRunner;
    }

    @Override
    public void run(ApplicationArguments args) {
        jdbcTemplate.update(
                "UPDATE prediction_task SET status='FAILED',progress_message='服务重启导致预测中断'," +
                        "error_message='平台在预测期间重启，请使用重新分析功能继续',completed_at=NOW() " +
                        "WHERE status='RUNNING'");
        jdbcTemplate.update(
                "UPDATE prediction_task SET status='QUEUED',progress=0,progress_message='服务重启后恢复排队'," +
                        "started_at=NULL,completed_at=NULL,duration_ms=NULL,error_message=NULL " +
                        "WHERE status IN ('CREATED','VALIDATING')");
        List<Long> queuedTaskIds = jdbcTemplate.queryForList(
                "SELECT id FROM prediction_task WHERE status='QUEUED' ORDER BY created_at,id", Long.class);
        queuedTaskIds.forEach(predictionRunner::run);
    }
}
