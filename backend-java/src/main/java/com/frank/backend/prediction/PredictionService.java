package com.frank.backend.prediction;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import com.frank.backend.audit.AuditService;
import com.frank.backend.auth.AuthContext;
import com.frank.backend.common.BusinessException;
import com.frank.backend.common.ClassificationTargetSupport;
import com.frank.backend.common.DatabaseSequenceService;
import com.frank.backend.common.PageResult;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.RestClient;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Date;
import java.time.LocalDate;
import java.time.Period;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.*;

@Service
public class PredictionService {
    private static final Set<String> ACTIVE_STATUSES = Set.of("CREATED", "VALIDATING", "QUEUED", "RUNNING");
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final PredictionRunner predictionRunner;
    private final AuditService auditService;
    private final RestClient pythonRestClient;
    private final Path storageRoot;
    private final DatabaseSequenceService databaseSequenceService;
    private final PredictionArtifactService artifactService;

    public PredictionService(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper,
                             PredictionRunner predictionRunner, AuditService auditService, RestClient pythonRestClient,
                             DatabaseSequenceService databaseSequenceService,
                             PredictionArtifactService artifactService,
                             @Value("${adnc.storage.root}") String storageRoot) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.predictionRunner = predictionRunner;
        this.auditService = auditService;
        this.pythonRestClient = pythonRestClient;
        this.storageRoot = Path.of(storageRoot).toAbsolutePath().normalize();
        this.databaseSequenceService = databaseSequenceService;
        this.artifactService = artifactService;
    }

    public PageResult<Map<String, Object>> list(Long patientId, String patientCode, String status, int page, int size) {
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(size, 1), 200);
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> params = new ArrayList<>();
        if (patientId != null) {
            where.append(" AND t.patient_id=?");
            params.add(patientId);
        }
        if (patientCode != null && !patientCode.isBlank()) {
            where.append(" AND p.patient_code LIKE ?");
            params.add("%" + patientCode.trim() + "%");
        }
        if (status != null && !status.isBlank()) {
            where.append(" AND t.status=?");
            params.add(status.trim().toUpperCase(Locale.ROOT));
        }
        Long total = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM prediction_task t JOIN patient p ON p.id=t.patient_id" + where,
                Long.class, params.toArray());
        params.add(safeSize);
        params.add((safePage - 1) * safeSize);
        String sql = "SELECT t.id,t.task_no,t.patient_id,t.mri_exam_id,t.clinical_record_id,t.model_id,t.status,t.progress," +
                "t.progress_message,t.error_message,t.created_at,t.started_at,t.completed_at,t.duration_ms," +
                "p.patient_code,p.patient_name,m.model_name,m.model_version,m.prediction_target,e.exam_date " +
                "FROM prediction_task t JOIN patient p ON p.id=t.patient_id JOIN model_info m ON m.id=t.model_id " +
                "JOIN mri_exam e ON e.id=t.mri_exam_id" + where + " ORDER BY t.created_at DESC LIMIT ? OFFSET ?";
        return new PageResult<>(jdbcTemplate.queryForList(sql, params.toArray()), total == null ? 0 : total, safePage, safeSize);
    }

    public Map<String, Object> detail(long taskId) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT t.*,p.patient_code,p.patient_name,m.model_name,m.model_version,m.prediction_target,m.decision_threshold,e.exam_date " +
                        "FROM prediction_task t JOIN patient p ON p.id=t.patient_id JOIN model_info m ON m.id=t.model_id " +
                        "JOIN mri_exam e ON e.id=t.mri_exam_id WHERE t.id=?", taskId);
        if (rows.isEmpty()) {
            throw new BusinessException("预测记录不存在");
        }
        Map<String, Object> result = new LinkedHashMap<>(rows.getFirst());
        Map<String, Object> inputSnapshot = readJsonMap(result.get("input_snapshot_json"));
        ClassificationTargetSupport.normalizeSnapshot(inputSnapshot, result.get("prediction_target"));
        String predictionTarget = String.valueOf(inputSnapshot.get("predictionTarget"));
        Map<String, Object> predictionResult = readJsonMap(result.get("result_json"));
        ClassificationTargetSupport.normalizeResult(
                predictionResult,
                predictionTarget,
                inputSnapshot.getOrDefault("decisionThreshold", result.get("decision_threshold")));
        Map<String, Object> visualization = artifactService.readVisualization(result);
        ClassificationTargetSupport.normalizeVisualization(visualization, predictionTarget);
        result.put("inputSnapshot", inputSnapshot);
        result.put("model_name", inputSnapshot.getOrDefault("modelName", result.get("model_name")));
        result.put("model_version", inputSnapshot.getOrDefault("modelVersion", result.get("model_version")));
        result.put("prediction_target", predictionTarget);
        result.put("decision_threshold", inputSnapshot.getOrDefault("decisionThreshold", result.get("decision_threshold")));
        result.put("manualFeatures", readJsonMap(result.get("manual_features_json")));
        result.put("result", predictionResult);
        result.put("explanation", readJsonMap(result.get("explanation_json")));
        result.put("visualization", visualization);
        result.put("reports", jdbcTemplate.queryForList("SELECT id,report_no,report_version,generated_at FROM report WHERE prediction_task_id=? ORDER BY generated_at DESC", taskId));
        return result;
    }

    public Map<String, Object> prepare(long patientId, long mriExamId, long modelId, Long clinicalRecordId) {
        Map<String, Object> patient = requireOne("SELECT * FROM patient WHERE id=?", "患者不存在", patientId);
        Map<String, Object> exam = requireOne("SELECT * FROM mri_exam WHERE id=? AND patient_id=?", "MRI 检查不存在或不属于该患者", mriExamId, patientId);
        if (!"READY".equals(String.valueOf(exam.get("status")))) {
            throw new BusinessException("MRI 检查状态必须为 READY");
        }
        Map<String, Object> model = requireOne("SELECT * FROM model_info WHERE id=? AND enabled=1", "模型不存在或已停用", modelId);
        List<Map<String, Object>> mriFiles = requireCompleteMriFiles(mriExamId);
        validateModelImageShape(model, mriFiles);
        LocalDate mriDate = toLocalDate(exam.get("exam_date"));
        List<Map<String, Object>> eligible = jdbcTemplate.queryForList(
                "SELECT c.*,(SELECT COUNT(*) FROM clinical_record s WHERE s.patient_id=c.patient_id AND " +
                        "(s.record_date<c.record_date OR (s.record_date=c.record_date AND s.id<=c.id))) sequence_no " +
                        "FROM clinical_record c WHERE c.patient_id=? AND ABS(DATEDIFF(c.record_date,?))<=30 " +
                        "ORDER BY ABS(DATEDIFF(c.record_date,?)),c.record_date DESC,c.id DESC",
                patientId, Date.valueOf(mriDate), Date.valueOf(mriDate));
        List<Map<String, Object>> candidates = new ArrayList<>();
        Long nearestDifference = eligible.isEmpty() ? null : Math.abs(
                ChronoUnit.DAYS.between(toLocalDate(eligible.getFirst().get("record_date")), mriDate));
        for (Map<String, Object> row : eligible) {
            LocalDate date = toLocalDate(row.get("record_date"));
            long difference = Math.abs(ChronoUnit.DAYS.between(date, mriDate));
            if (!Objects.equals(nearestDifference, difference)) {
                break;
            }
            Map<String, Object> item = new LinkedHashMap<>(row);
            item.put("features", readJsonMap(row.get("features_json")));
            item.put("dayDifference", difference);
            candidates.add(item);
        }
        Map<String, Object> selected = null;
        if (clinicalRecordId != null) {
            selected = candidates.stream().filter(item -> ((Number) item.get("id")).longValue() == clinicalRecordId)
                    .findFirst().orElseThrow(() -> new BusinessException("所选表格特征不符合 30 天最近记录规则"));
        } else if (candidates.size() == 1) {
            selected = candidates.getFirst();
        }
        List<String> requiredFeatures = readStringList(model.get("feature_requirements_json"));
        Map<String, Object> clinicalFeatures = selected == null ? Map.of() : castMap(selected.get("features"));
        Map<String, Double> resolved = new LinkedHashMap<>();
        Map<String, String> sources = new LinkedHashMap<>();
        for (String feature : requiredFeatures) {
            Double clinicalValue = findNumeric(clinicalFeatures, feature);
            if (clinicalValue != null) {
                resolved.put(feature, clinicalValue);
                sources.put(feature, "CLINICAL_RECORD");
                continue;
            }
            Double patientValue = patientFeature(feature, patient, mriDate);
            if (patientValue != null) {
                resolved.put(feature, patientValue);
                sources.put(feature, "PATIENT");
            }
        }
        List<String> missing = requiredFeatures.stream().filter(feature -> !resolved.containsKey(feature)).toList();
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("patient", patient);
        response.put("mriExam", exam);
        response.put("mriFiles", mriFiles);
        response.put("model", expandModel(model));
        response.put("matched", !candidates.isEmpty());
        response.put("multiple", candidates.size() > 1);
        response.put("candidates", candidates);
        response.put("selectedClinicalRecord", selected);
        response.put("dayDifference", nearestDifference);
        response.put("requiredFeatures", requiredFeatures);
        response.put("resolvedFeatures", resolved);
        response.put("featureSources", sources);
        response.put("missingFeatures", missing);
        return response;
    }

    @Transactional
    public Map<String, Object> create(CreatePredictionRequest request) throws Exception {
        lockMriExam(request.mriExamId());
        Map<String, Object> prepared = prepare(request.patientId(), request.mriExamId(), request.modelId(), request.clinicalRecordId());
        if (Boolean.TRUE.equals(prepared.get("multiple")) && request.clinicalRecordId() == null) {
            throw new BusinessException("最小日期差对应多条表格特征，请明确选择一条记录");
        }
        Map<String, Double> finalFeatures = new LinkedHashMap<>();
        castMap(prepared.get("resolvedFeatures")).forEach((key, value) -> finalFeatures.put(key, numeric(value, key)));
        Map<String, String> sources = new LinkedHashMap<>();
        castMap(prepared.get("featureSources")).forEach((key, value) -> sources.put(key, String.valueOf(value)));
        Map<String, Double> manual = normalizeManual(request.manualFeatures());
        manual.forEach((key, value) -> {
            finalFeatures.put(key, value);
            sources.put(key, "MANUAL");
        });
        List<String> required = castList(prepared.get("requiredFeatures"));
        List<String> missing = required.stream().filter(feature -> !finalFeatures.containsKey(feature)).toList();
        if (!missing.isEmpty()) {
            throw new BusinessException("仍缺少模型特征: " + String.join(", ", missing));
        }
        Long clinicalRecordId = request.clinicalRecordId();
        Map<String, Object> selected = castNullableMap(prepared.get("selectedClinicalRecord"));
        if (clinicalRecordId == null && selected != null) {
            clinicalRecordId = ((Number) selected.get("id")).longValue();
        }
        Map<String, Object> exam = castMap(prepared.get("mriExam"));
        LocalDate examDate = toLocalDate(exam.get("exam_date"));
        if (request.saveManualAsClinicalRecord() && clinicalRecordId == null && !manual.isEmpty()) {
            jdbcTemplate.update("INSERT INTO clinical_record(patient_id,record_date,source,notes,features_json,created_by) VALUES(?,?,?,?,?,?)",
                    request.patientId(), Date.valueOf(examDate), "预测手工输入", "由预测输入页面保存",
                    objectMapper.writeValueAsString(manual), AuthContext.get().id());
            clinicalRecordId = jdbcTemplate.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        }
        Long duplicate = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM prediction_task WHERE patient_id=? AND mri_exam_id=? AND model_id=? AND status IN ('CREATED','VALIDATING','QUEUED','RUNNING')",
                Long.class, request.patientId(), request.mriExamId(), request.modelId());
        if (duplicate != null && duplicate > 0) {
            throw new BusinessException("同一患者、MRI 和模型已有等待中或进行中的预测");
        }
        Map<String, Object> model = castMap(prepared.get("model"));
        Map<String, Object> patient = castMap(prepared.get("patient"));
        List<Map<String, Object>> fileRows = castMapList(prepared.get("mriFiles"));
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("patientId", request.patientId());
        snapshot.put("patientCode", patient.get("patient_code"));
        snapshot.put("patientName", patient.get("patient_name"));
        snapshot.put("mriExamId", request.mriExamId());
        snapshot.put("mriExamDate", examDate);
        snapshot.put("mriFiles", fileRows);
        snapshot.put("clinicalRecordId", clinicalRecordId);
        snapshot.put("clinicalRecordDate", selected == null ? null : selected.get("record_date"));
        snapshot.put("dayDifference", prepared.get("dayDifference"));
        snapshot.put("features", finalFeatures);
        snapshot.put("featureSources", sources);
        snapshot.put("modelId", request.modelId());
        snapshot.put("modelCode", model.get("model_code"));
        snapshot.put("modelName", model.get("model_name"));
        snapshot.put("modelVersion", model.get("model_version"));
        snapshot.put("modelRoot", model.get("model_root"));
        snapshot.put("modelKey", model.get("model_key"));
        snapshot.put("predictionTarget", ClassificationTargetSupport.normalize(model.get("prediction_target")));
        snapshot.put("decisionThreshold", model.get("decision_threshold"));
        PrecisionPreset precision = precisionPreset(request.analysisPrecision());
        snapshot.put("analysisPrecision", precision.code());
        snapshot.put("explanationRepeats", precision.repeats());
        snapshot.put("explanationSteps", precision.steps());
        snapshot.put("clusterGranularity", 2);
        snapshot.put("clusterDistanceLimit", 8.0);
        snapshot.put("minClusterNodes", 5);
        snapshot.put("createdBy", AuthContext.get());
        snapshot.put("createdAt", java.time.LocalDateTime.now());
        String taskNo = "PRED-" + java.time.LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMddHHmmss")) + "-" +
                UUID.randomUUID().toString().substring(0, 8).toUpperCase(Locale.ROOT);
        jdbcTemplate.update("INSERT INTO prediction_task(task_no,patient_id,mri_exam_id,clinical_record_id,model_id,status,progress,progress_message," +
                        "input_snapshot_json,manual_features_json,created_by) VALUES(?,?,?,?,?,'QUEUED',0,'等待分析',?,?,?)",
                taskNo, request.patientId(), request.mriExamId(), clinicalRecordId, request.modelId(),
                objectMapper.writeValueAsString(snapshot), objectMapper.writeValueAsString(manual), AuthContext.get().id());
        Long taskId = jdbcTemplate.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        auditService.record("PREDICTION_CREATE", "prediction_task", taskId, true, taskNo);
        long finalTaskId = Objects.requireNonNull(taskId);
        scheduleAfterCommit(finalTaskId);
        return detail(finalTaskId);
    }


    @Transactional
    public Map<String, Object> retry(long taskId) throws Exception {
        Map<String, Object> source = requireOne(
                "SELECT t.*,m.enabled model_enabled,e.status mri_status FROM prediction_task t " +
                        "JOIN model_info m ON m.id=t.model_id JOIN mri_exam e ON e.id=t.mri_exam_id WHERE t.id=?",
                "预测记录不存在", taskId);
        String status = String.valueOf(source.get("status"));
        if (!Set.of("FAILED", "TIMEOUT", "CANCELLED").contains(status)) {
            throw new BusinessException("仅失败、超时或已取消的预测可以重新分析");
        }
        if (!Boolean.TRUE.equals(source.get("model_enabled"))) {
            throw new BusinessException("原预测使用的模型已停用，不能重新分析");
        }
        if (!"READY".equals(String.valueOf(source.get("mri_status")))) {
            throw new BusinessException("原预测关联的 MRI 当前不可用");
        }
        Long duplicate = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM prediction_task WHERE patient_id=? AND mri_exam_id=? AND model_id=? " +
                        "AND status IN ('CREATED','VALIDATING','QUEUED','RUNNING')",
                Long.class, source.get("patient_id"), source.get("mri_exam_id"), source.get("model_id"));
        if (duplicate != null && duplicate > 0) {
            throw new BusinessException("同一患者、MRI 和模型已有等待中或进行中的预测");
        }
        Map<String, Object> snapshot = readJsonMap(source.get("input_snapshot_json"));
        snapshot.put("retryOfTaskId", taskId);
        snapshot.put("createdBy", AuthContext.get());
        snapshot.put("createdAt", java.time.LocalDateTime.now());
        String taskNo = "PRED-" + java.time.LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMddHHmmss")) + "-" +
                UUID.randomUUID().toString().substring(0, 8).toUpperCase(Locale.ROOT);
        jdbcTemplate.update(
                "INSERT INTO prediction_task(task_no,patient_id,mri_exam_id,clinical_record_id,model_id,status,progress," +
                        "progress_message,input_snapshot_json,manual_features_json,created_by) " +
                        "VALUES(?,?,?,?,?,'QUEUED',0,'等待分析',?,?,?)",
                taskNo, source.get("patient_id"), source.get("mri_exam_id"), source.get("clinical_record_id"),
                source.get("model_id"), objectMapper.writeValueAsString(snapshot),
                source.get("manual_features_json"), AuthContext.get().id());
        Long newTaskId = jdbcTemplate.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        long finalTaskId = Objects.requireNonNull(newTaskId);
        auditService.record("PREDICTION_RETRY", "prediction_task", finalTaskId, true, "sourceTaskId=" + taskId);
        scheduleAfterCommit(finalTaskId);
        return detail(finalTaskId);
    }


    @Transactional
    @SuppressWarnings("unchecked")
    public Map<String, Object> refreshClusters(long taskId, ClusterRequest request) throws Exception {
        if (request.granularity() < 1 || request.granularity() > 5) {
            throw new BusinessException("聚类粒度必须位于 1 到 5");
        }
        if (request.minClusterNodes() < 1 || request.minClusterNodes() > 32) {
            throw new BusinessException("最小聚类节点数必须位于 1 到 32");
        }
        Set<Double> supportedDistances = Set.of(-1.0, 1.0, 4.0, 8.0, 12.0, 16.0, 24.0);
        if (!supportedDistances.contains(request.distanceLimit())) {
            throw new BusinessException("聚类距离仅支持 1、4、8、12、16、24 或无限制");
        }
        Map<String, Object> row = requireOne(
                "SELECT status,visualization_json,visualization_artifact_path,visualization_artifact_sha256," +
                        "visualization_artifact_size,visualization_artifact_version,input_snapshot_json " +
                        "FROM prediction_task WHERE id=?",
                "预测记录不存在", taskId);
        if (!"SUCCEEDED".equals(String.valueOf(row.get("status")))) {
            throw new BusinessException("仅执行成功的预测记录可以刷新聚类");
        }
        Map<String, Object> visualization = artifactService.readVisualization(row);
        Map<String, Object> snapshot = readJsonMap(row.get("input_snapshot_json"));
        Map<String, Object> nativePayload = castMap(visualization.get("native"));
        Object nodes = visualization.containsKey("nodes") ? visualization.get("nodes") : nativePayload.get("nodes");
        Object edges = visualization.get("edges");
        if (!(nodes instanceof List<?>) || !(edges instanceof List<?>)) {
            throw new BusinessException("预测结果缺少节点或连线数据");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model_root", requiredSnapshotValue(snapshot, "modelRoot"));
        body.put("model_key", requiredSnapshotValue(snapshot, "modelKey"));
        body.put("classification_target", requiredSnapshotValue(snapshot, "predictionTarget"));
        body.put("nodes", nodes);
        body.put("edges", edges);
        body.put("granularity", request.granularity());
        body.put("distance_limit", request.distanceLimit());
        body.put("min_cluster_nodes", request.minClusterNodes());
        Map<String, Object> response = pythonRestClient.post().uri("/api/v1/clusters").body(body).retrieve().body(Map.class);
        if (response == null || !(response.get("clusters") instanceof List<?>)) {
            throw new BusinessException("计算服务未返回有效聚类结果");
        }
        visualization.put("clusters", response.get("clusters"));
        visualization.put("clusterConfig", response.getOrDefault("clusterConfig", Map.of(
                "granularity", request.granularity(), "distanceLimit", request.distanceLimit(), "minClusterNodes", request.minClusterNodes())));
        replaceVisualization(taskId, row, visualization);
        auditService.record("PREDICTION_RECLUSTER", "prediction_task", taskId, true,
                "granularity=" + request.granularity() + ",distance=" + request.distanceLimit() + ",minNodes=" + request.minClusterNodes());
        return Map.of(
                "clusters", response.get("clusters"),
                "clusterConfig", visualization.get("clusterConfig"));
    }

    @Transactional
    @SuppressWarnings("unchecked")
    public Map<String, Object> prepareGmOverlay(long taskId) throws Exception {
        Map<String, Object> row = requireOne(
                "SELECT status,visualization_json,visualization_artifact_path,visualization_artifact_sha256," +
                        "visualization_artifact_size,visualization_artifact_version,mri_exam_id " +
                        "FROM prediction_task WHERE id=?",
                "预测记录不存在", taskId);
        if (!"SUCCEEDED".equals(String.valueOf(row.get("status")))) {
            throw new BusinessException("仅执行成功的预测记录可以准备 GM 叠加");
        }
        Map<String, Object> visualization = artifactService.readVisualization(row);
        Map<String, Object> existing = castMap(visualization.get("gm"));
        if (Number.class.isInstance(existing.get("supportVersion"))
                && ((Number) existing.get("supportVersion")).intValue() >= 2) {
            return Map.of("gm", existing);
        }
        Map<String, Object> nativePayload = castMap(visualization.get("native"));
        Map<String, Object> atlas = castMap(visualization.get("atlas"));
        String atlasPath = String.valueOf(atlas.getOrDefault("path", "")).trim();
        if (nativePayload.isEmpty() || atlasPath.isBlank()) {
            throw new BusinessException("历史预测缺少生成 GM 叠加所需的数据");
        }
        Map<String, Object> gmFile = requireOne(
                "SELECT storage_path FROM mri_file WHERE exam_id=? AND file_role='GM'",
                "GM 图像不存在", ((Number) row.get("mri_exam_id")).longValue());
        Map<String, Object> nativeSummary = new LinkedHashMap<>();
        Map<String, Object> nativeRoi = castMap(nativePayload.get("roiLabelVolume"));
        nativeSummary.put("roiLabelVolume", Map.of("labels", nativeRoi.getOrDefault("labels", List.of())));
        nativeSummary.put("roiItems", nativePayload.getOrDefault("roiItems", List.of()));
        nativeSummary.put("nodes", nativePayload.getOrDefault("nodes", List.of()));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("gm_path", String.valueOf(gmFile.get("storage_path")));
        body.put("atlas_path", atlasPath);
        body.put("native_payload", nativeSummary);
        Map<String, Object> response = pythonRestClient.post().uri("/api/v1/gm-overlay")
                .body(body).retrieve().body(Map.class);
        if (response == null || response.isEmpty()) {
            throw new BusinessException("计算服务未返回有效 GM 叠加数据");
        }
        visualization.put("gm", response);
        replaceVisualization(taskId, row, visualization);
        auditService.record("PREDICTION_GM_OVERLAY", "prediction_task", taskId, true, null);
        return Map.of("gm", response);
    }

    @Transactional
    public void cancel(long taskId) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("SELECT status FROM prediction_task WHERE id=?", taskId);
        if (rows.isEmpty()) {
            throw new BusinessException("预测记录不存在");
        }
        String status = String.valueOf(rows.getFirst().get("status"));
        if (!Set.of("CREATED", "VALIDATING", "QUEUED").contains(status)) {
            throw new BusinessException("仅等待中的预测可以取消");
        }
        jdbcTemplate.update("UPDATE prediction_task SET status='CANCELLED',progress_message='用户取消',completed_at=NOW() WHERE id=?", taskId);
        auditService.record("PREDICTION_CANCEL", "prediction_task", taskId, true, null);
    }



    private void lockMriExam(long examId) {
        List<Long> rows = jdbcTemplate.queryForList(
                "SELECT id FROM mri_exam WHERE id=? FOR UPDATE", Long.class, examId);
        if (rows.isEmpty()) {
            throw new BusinessException("MRI 检查不存在");
        }
    }

    private void scheduleAfterCommit(long taskId) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    predictionRunner.run(taskId);
                }
            });
        } else {
            predictionRunner.run(taskId);
        }
    }

    private List<Map<String, Object>> requireCompleteMriFiles(long examId) {
        List<Map<String, Object>> files = jdbcTemplate.queryForList(
                "SELECT id,file_role,original_name,internal_name,storage_path,size_bytes,sha256,metadata_json " +
                        "FROM mri_file WHERE exam_id=? ORDER BY file_role", examId);
        Map<String, Long> counts = new HashMap<>();
        for (Map<String, Object> file : files) {
            counts.merge(String.valueOf(file.get("file_role")), 1L, Long::sum);
        }
        for (String role : List.of("ORIGINAL", "GM", "DEFORMATION")) {
            if (!Objects.equals(counts.get(role), 1L)) {
                throw new BusinessException("MRI 文件不完整，必须各包含一个 ORIGINAL、GM 和 DEFORMATION 文件");
            }
        }
        if (files.size() != 3) {
            throw new BusinessException("MRI 检查必须严格包含三个文件");
        }
        return files;
    }

    private void validateModelImageShape(Map<String, Object> model, List<Map<String, Object>> files) {
        Map<String, Object> requirements = readJsonMap(model.get("image_requirements_json"));
        List<Integer> expected = integerShape(requirements.get("expectedNiiShape"));
        if (expected.isEmpty()) {
            expected = integerShape(requirements.get("expected_nii_shape"));
        }
        if (expected.isEmpty()) {
            throw new BusinessException("模型未声明 expectedNiiShape");
        }
        Map<String, Object> gm = files.stream()
                .filter(file -> "GM".equals(String.valueOf(file.get("file_role"))))
                .findFirst().orElseThrow(() -> new BusinessException("MRI 检查缺少 GM 图像"));
        Map<String, Object> metadata = readJsonMap(gm.get("metadata_json"));
        List<Integer> actual = integerShape(metadata.get("shape"));
        if (actual.isEmpty()) {
            throw new BusinessException("GM 图像缺少尺寸元数据，请重新上传该 MRI 检查");
        }
        if (!expected.equals(actual)) {
            throw new BusinessException("GM 图像尺寸 " + actual + " 不符合模型要求 " + expected);
        }
    }

    private List<Integer> integerShape(Object value) {
        if (!(value instanceof List<?> list) || list.size() < 3) {
            return List.of();
        }
        List<Integer> result = new ArrayList<>(3);
        for (int index = 0; index < 3; index++) {
            Object item = list.get(index);
            if (!(item instanceof Number number) || number.intValue() <= 0) {
                return List.of();
            }
            result.add(number.intValue());
        }
        return result;
    }

    private Object requiredSnapshotValue(Map<String, Object> snapshot, String key) {
        Object value = snapshot.get(key);
        if (value == null || String.valueOf(value).isBlank()) {
            throw new BusinessException("预测输入信息缺少 " + key);
        }
        return value;
    }

    private Map<String, Object> requireOne(String sql, String message, Object... params) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql, params);
        if (rows.isEmpty()) {
            throw new BusinessException(message);
        }
        return new LinkedHashMap<>(rows.getFirst());
    }

    private Map<String, Object> expandModel(Map<String, Object> model) {
        Map<String, Object> result = new LinkedHashMap<>(model);
        result.put("featureRequirements", readStringList(model.get("feature_requirements_json")));
        result.put("imageRequirements", readJsonMap(model.get("image_requirements_json")));
        return result;
    }

    private List<String> readStringList(Object value) {
        if (value == null) {
            return List.of();
        }
        try {
            return objectMapper.readValue(String.valueOf(value), new TypeReference<>() {});
        } catch (Exception exception) {
            return List.of();
        }
    }

    @Transactional
    public void delete(long taskId) {
        Map<String, Object> task = requireOne(
                "SELECT status,visualization_artifact_path FROM prediction_task WHERE id=?",
                "预测记录不存在", taskId);
        if (ACTIVE_STATUSES.contains(String.valueOf(task.get("status")))) {
            throw new BusinessException("分析进行中，不能删除");
        }
        List<String> managedPaths = new ArrayList<>(jdbcTemplate.queryForList(
                "SELECT file_path FROM report WHERE prediction_task_id=?", String.class, taskId));
        String visualizationPath = String.valueOf(task.getOrDefault("visualization_artifact_path", "")).trim();
        if (!visualizationPath.isBlank()) managedPaths.add(visualizationPath);
        for (Map<String, Object> row : jdbcTemplate.queryForList(
                "SELECT axial_path,coronal_path,sagittal_path FROM report_snapshot WHERE prediction_task_id=?", taskId)) {
            for (String key : List.of("axial_path", "coronal_path", "sagittal_path")) {
                String path = String.valueOf(row.getOrDefault(key, "")).trim();
                if (!path.isBlank()) managedPaths.add(path);
            }
        }
        jdbcTemplate.update("DELETE FROM report WHERE prediction_task_id=?", taskId);
        jdbcTemplate.update("DELETE FROM report_snapshot WHERE prediction_task_id=?", taskId);
        jdbcTemplate.update("DELETE FROM prediction_task WHERE id=?", taskId);
        registerFileCleanup(managedPaths);
        auditService.record("PREDICTION_DELETE", "prediction_task", taskId, true, null);
        databaseSequenceService.normalizeAfterCommit("report", "prediction_task");
    }

    private void replaceVisualization(long taskId, Map<String, Object> row,
                                      Map<String, Object> visualization) throws Exception {
        String previousPath = String.valueOf(row.getOrDefault("visualization_artifact_path", "")).trim();
        PredictionArtifactService.StoredArtifact staged = artifactService.stageVisualization(taskId, visualization);
        try {
            jdbcTemplate.update(
                    "UPDATE prediction_task SET visualization_json=?,visualization_artifact_path=?," +
                            "visualization_artifact_sha256=?,visualization_artifact_size=?,visualization_artifact_version=? WHERE id=?",
                    artifactService.manifestJson(staged, visualization), staged.path(), staged.sha256(), staged.size(), staged.version(), taskId);
            artifactService.completeReplacement(previousPath, staged);
        } catch (Exception exception) {
            artifactService.discard(staged);
            throw exception;
        }
    }

    private void registerFileCleanup(List<String> paths) {
        Runnable cleanup = () -> paths.forEach(raw -> {
            try {
                Path path = Path.of(raw).toAbsolutePath().normalize();
                if (path.startsWith(storageRoot)) {
                    Files.deleteIfExists(path);
                    Path parent = path.getParent();
                    if (parent != null && parent.startsWith(storageRoot)) {
                        try (var entries = Files.list(parent)) {
                            if (entries.findAny().isEmpty()) Files.deleteIfExists(parent);
                        }
                    }
                }
            } catch (Exception ignored) {
                // Database deletion is authoritative; storage diagnostics can report residual files.
            }
        });
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { cleanup.run(); }
            });
        } else cleanup.run();
    }

    private Map<String, Object> readJsonMap(Object value) {
        if (value == null || String.valueOf(value).isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            return objectMapper.readValue(String.valueOf(value), new TypeReference<>() {});
        } catch (Exception exception) {
            return new LinkedHashMap<>();
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> castMap(Object value) {
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : new LinkedHashMap<>();
    }


    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> castMapList(Object value) {
        if (!(value instanceof List<?> list)) {
            return List.of();
        }
        List<Map<String, Object>> result = new ArrayList<>();
        for (Object item : list) {
            if (item instanceof Map<?, ?> map) {
                result.add(new LinkedHashMap<>((Map<String, Object>) map));
            }
        }
        return result;
    }

    private Map<String, Object> castNullableMap(Object value) {
        return value instanceof Map<?, ?> ? castMap(value) : null;
    }

    @SuppressWarnings("unchecked")
    private List<String> castList(Object value) {
        return value instanceof List<?> list ? list.stream().map(String::valueOf).toList() : List.of();
    }

    private Double findNumeric(Map<String, Object> features, String requiredName) {
        Object exact = features.get(requiredName);
        if (exact != null) {
            return numericOrNull(exact);
        }
        for (Map.Entry<String, Object> entry : features.entrySet()) {
            if (entry.getKey().equalsIgnoreCase(requiredName)) {
                return numericOrNull(entry.getValue());
            }
        }
        return null;
    }

    private LocalDate toLocalDate(Object value) {
        LocalDate date = toLocalDateOrNull(value);
        if (date == null) {
            throw new BusinessException("日期数据无效");
        }
        return date;
    }

    private LocalDate toLocalDateOrNull(Object value) {
        if (value == null) return null;
        if (value instanceof LocalDate date) return date;
        if (value instanceof Date date) return date.toLocalDate();
        if (value instanceof java.time.LocalDateTime dateTime) return dateTime.toLocalDate();
        String text = String.valueOf(value).trim();
        if (text.isEmpty()) return null;
        return LocalDate.parse(text.length() >= 10 ? text.substring(0, 10) : text);
    }

    private Double patientFeature(String feature, Map<String, Object> patient, LocalDate examDate) {
        String normalized = feature.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
        if (Set.of("age", "ptage").contains(normalized)) {
            LocalDate birthDate = toLocalDateOrNull(patient.get("birth_date"));
            if (birthDate != null) {
                return (double) Period.between(birthDate, examDate).getYears();
            }
        }
        if (Set.of("sex", "gender", "ptgender").contains(normalized)) {
            String sex = String.valueOf(patient.getOrDefault("sex", "")).trim().toLowerCase(Locale.ROOT);
            if (Set.of("m", "male", "男", "1").contains(sex)) {
                return 1.0;
            }
            if (Set.of("f", "female", "女", "0").contains(sex)) {
                return 0.0;
            }
        }
        return null;
    }

    private Map<String, Double> normalizeManual(Map<String, Object> values) {
        Map<String, Double> result = new LinkedHashMap<>();
        if (values == null) {
            return result;
        }
        values.forEach((key, value) -> {
            if (key != null && !key.isBlank() && value != null && !String.valueOf(value).isBlank()) {
                result.put(key.trim(), numeric(value, key));
            }
        });
        return result;
    }

    private Double numericOrNull(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return numeric(value, "特征");
        } catch (BusinessException exception) {
            return null;
        }
    }

    private double numeric(Object value, String name) {
        if (value instanceof Number number) {
            double result = number.doubleValue();
            if (Double.isFinite(result)) {
                return result;
            }
        } else {
            try {
                double result = Double.parseDouble(String.valueOf(value).trim());
                if (Double.isFinite(result)) {
                    return result;
                }
            } catch (NumberFormatException ignored) {
            }
        }
        throw new BusinessException("特征 " + name + " 必须是有限数值");
    }

    public record CreatePredictionRequest(long patientId, long mriExamId, long modelId, Long clinicalRecordId,
                                          Map<String, Object> manualFeatures, boolean saveManualAsClinicalRecord,
                                          String analysisPrecision) {}

    public record ClusterRequest(int granularity, double distanceLimit, int minClusterNodes) {}

    private PrecisionPreset precisionPreset(String value) {
        String normalized = value == null ? "MEDIUM" : value.trim().toUpperCase(Locale.ROOT);
        return switch (normalized) {
            case "LOW" -> new PrecisionPreset("LOW", 16, 16);
            case "HIGH" -> new PrecisionPreset("HIGH", 64, 64);
            case "MEDIUM" -> new PrecisionPreset("MEDIUM", 32, 32);
            default -> throw new BusinessException("解释精度仅支持快速、标准或精细");
        };
    }

    private record PrecisionPreset(String code, int repeats, int steps) {}

}
