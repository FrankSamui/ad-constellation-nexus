package com.frank.backend.report;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import com.frank.backend.audit.AuditService;
import com.frank.backend.auth.AuthContext;
import com.frank.backend.common.BusinessException;
import com.frank.backend.common.ClassificationTargetSupport;
import com.frank.backend.common.DatabaseSequenceService;
import com.frank.backend.storage.StorageLayoutService;
import com.frank.backend.prediction.PredictionArtifactService;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;

@Service
public class ReportService {
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final AuditService auditService;
    private final Path reportRoot;
    private final Path fontPath;
    private final StorageLayoutService storageLayout;
    private final DatabaseSequenceService databaseSequenceService;
    private final ReportSnapshotService reportSnapshotService;
    private final PredictionArtifactService predictionArtifactService;
    private final Path storageRoot;

    public ReportService(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper, AuditService auditService,
                         StorageLayoutService storageLayout, DatabaseSequenceService databaseSequenceService,
                         ReportSnapshotService reportSnapshotService,
                         PredictionArtifactService predictionArtifactService,
                         @Value("${adnc.storage.root}") String storageRoot,
                         @Value("${adnc.report.font-path:}") String fontPath) throws IOException {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.auditService = auditService;
        this.storageLayout = storageLayout;
        this.databaseSequenceService = databaseSequenceService;
        this.reportSnapshotService = reportSnapshotService;
        this.predictionArtifactService = predictionArtifactService;
        this.storageRoot = Path.of(storageRoot).toAbsolutePath().normalize();
        this.reportRoot = this.storageRoot.toAbsolutePath().normalize().resolve("reports");
        this.fontPath = fontPath == null || fontPath.isBlank() ? null : Path.of(fontPath).toAbsolutePath().normalize();
        Files.createDirectories(this.reportRoot);
    }

    public List<Map<String, Object>> list(Long patientId, String patientCode) {
        String sql = "SELECT r.id,r.report_no,r.report_version,r.generated_at,r.prediction_task_id,t.task_no,t.status," +
                "p.id patient_id,p.patient_code,p.patient_name,m.model_name,m.model_version FROM report r " +
                "JOIN prediction_task t ON t.id=r.prediction_task_id JOIN patient p ON p.id=t.patient_id " +
                "JOIN model_info m ON m.id=t.model_id";
        List<Object> params = new ArrayList<>();
        List<String> conditions = new ArrayList<>();
        if (patientId != null) {
            conditions.add("p.id=?");
            params.add(patientId);
        }
        if (patientCode != null && !patientCode.isBlank()) {
            conditions.add("p.patient_code LIKE ?");
            params.add("%" + patientCode.trim() + "%");
        }
        if (!conditions.isEmpty()) sql += " WHERE " + String.join(" AND ", conditions);
        return jdbcTemplate.queryForList(sql + " ORDER BY r.generated_at DESC", params.toArray());
    }

    public Map<String, Object> generate(long taskId, boolean chinese) throws Exception {
        Map<String, Object> task = requireTask(taskId);
        if (!"SUCCEEDED".equals(String.valueOf(task.get("status")))) {
            throw new BusinessException("仅执行成功的预测记录可以生成报告");
        }
        String reportNo = "RPT-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMddHHmmss")) + "-" +
                UUID.randomUUID().toString().substring(0, 6).toUpperCase(Locale.ROOT);
        Path directory = storageLayout.reportDirectory(String.valueOf(task.get("patient_code")), String.valueOf(task.get("task_no")));
        Files.createDirectories(directory);
        Path output = directory.resolve("report_" + reportNo + ".pdf").normalize();
        if (!output.startsWith(reportRoot)) throw new BusinessException("报告路径非法");
        Map<String, byte[]> images = reportSnapshotService.requireImages(taskId);
        Long reportId;
        try {
            createPdf(output, reportNo, task, images, chinese);
            KeyHolder keyHolder = new GeneratedKeyHolder();
            jdbcTemplate.update(connection -> {
                PreparedStatement statement = connection.prepareStatement(
                        "INSERT INTO report(report_no,prediction_task_id,file_path,report_version,generated_by) VALUES(?,?,?,?,?)",
                        Statement.RETURN_GENERATED_KEYS);
                statement.setString(1, reportNo);
                statement.setLong(2, taskId);
                statement.setString(3, output.toString());
                statement.setString(4, "0.0.5.1");
                statement.setLong(5, AuthContext.get().id());
                return statement;
            }, keyHolder);
            Number generatedKey = keyHolder.getKey();
            if (generatedKey == null) throw new BusinessException("报告记录编号生成失败");
            reportId = generatedKey.longValue();
        } catch (Exception exception) {
            Files.deleteIfExists(output);
            throw exception;
        }
        auditService.record("REPORT_GENERATE", "report", reportId, true, reportNo);
        return jdbcTemplate.queryForMap("SELECT * FROM report WHERE id=?", reportId);
    }

    public Path path(long reportId) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("SELECT file_path FROM report WHERE id=?", reportId);
        if (rows.isEmpty()) throw new BusinessException("报告不存在");
        Path path = Path.of(String.valueOf(rows.getFirst().get("file_path"))).toAbsolutePath().normalize();
        if (!path.startsWith(reportRoot) || !Files.isRegularFile(path)) {
            throw new BusinessException("报告文件不存在或路径非法");
        }
        return path;
    }

    @Transactional
    public void delete(long reportId) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("SELECT file_path FROM report WHERE id=?", reportId);
        if (rows.isEmpty()) throw new BusinessException("报告不存在");
        Path path = Path.of(String.valueOf(rows.getFirst().get("file_path"))).toAbsolutePath().normalize();
        jdbcTemplate.update("DELETE FROM report WHERE id=?", reportId);
        Runnable cleanup = () -> {
            try {
                if (path.startsWith(reportRoot)) {
                    Files.deleteIfExists(path);
                    Path parent = path.getParent();
                    if (parent != null) {
                        try (var entries = Files.list(parent)) {
                            if (entries.findAny().isEmpty()) Files.deleteIfExists(parent);
                        }
                    }
                }
            } catch (Exception ignored) { }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { cleanup.run(); }
            });
        } else cleanup.run();
        auditService.record("REPORT_DELETE", "report", reportId, true, null);
        databaseSequenceService.normalizeAfterCommit("report");
    }

    private Map<String, Object> requireTask(long taskId) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT t.*,p.patient_code,p.patient_name,e.exam_date,m.model_name,m.model_version,m.prediction_target,m.decision_threshold " +
                        "FROM prediction_task t JOIN patient p ON p.id=t.patient_id JOIN mri_exam e ON e.id=t.mri_exam_id " +
                        "JOIN model_info m ON m.id=t.model_id WHERE t.id=?", taskId);
        if (rows.isEmpty()) throw new BusinessException("预测记录不存在");
        return new LinkedHashMap<>(rows.getFirst());
    }

    private void createPdf(Path output, String reportNo, Map<String, Object> task, Map<String, byte[]> images, boolean requestedChinese) throws Exception {
        Map<String, Object> snapshot = readMap(task.get("input_snapshot_json"));
        Map<String, Object> result = readMap(task.get("result_json"));
        Map<String, Object> explanation = readMap(task.get("explanation_json"));
        Map<String, Object> visualization = readMap(task.get("visualization_json"));
        if (mapValue(visualization.get("native")).isEmpty() || !visualization.containsKey("clusters")) {
            visualization = predictionArtifactService.readVisualization(task);
        }
        ClassificationTargetSupport.normalizeSnapshot(snapshot, task.get("prediction_target"));
        String predictionTarget = String.valueOf(snapshot.get("predictionTarget"));
        ClassificationTargetSupport.normalizeResult(
                result,
                predictionTarget,
                snapshot.getOrDefault("decisionThreshold", task.get("decision_threshold")));
        ClassificationTargetSupport.normalizeVisualization(visualization, predictionTarget);
        Map<String, Object> nativePayload = mapValue(visualization.get("native"));
        try (PDDocument document = new PDDocument()) {
            PDFont font = loadFont(document);
            if (requestedChinese && !(font instanceof PDType0Font)) {
                throw new BusinessException("生成中文报告需要配置中文字体");
            }
            try (FormalReportWriter writer = new FormalReportWriter(document, font, requestedChinese)) {
                String generatedAt = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
                String patientName = display(task.get("patient_name"));
                String patientCode = display(task.get("patient_code"));
                String model = display(snapshot.getOrDefault("modelName", task.get("model_name"))) + " " +
                        display(snapshot.getOrDefault("modelVersion", task.get("model_version")));
                String confidence = decimalConfidence(result.get("confidence"));
                String confidenceLabel = confidenceLabel(numberValue(result.get("confidence")), requestedChinese);

                writer.newPage(label(requestedChinese, "AD Constellation 分析报告", "AD Constellation Analysis Report"));
                writer.infoColumns(
                        label(requestedChinese, "患者信息", "Patient Information"),
                        List.of(
                                new InfoRow(label(requestedChinese, "姓名", "Name"), patientName),
                                new InfoRow(label(requestedChinese, "患者编号", "Patient ID"), patientCode),
                                new InfoRow(label(requestedChinese, "生成时间", "Generated"), generatedAt),
                                new InfoRow(label(requestedChinese, "报告编号", "Report No."), reportNo),
                                new InfoRow(label(requestedChinese, "预测编号", "Prediction No."), display(task.get("task_no")))
                        ),
                        label(requestedChinese, "影像与模型信息", "Imaging and Model Information"),
                        List.of(
                                new InfoRow(label(requestedChinese, "MRI 检查日期", "MRI Date"), formatDateValue(task.get("exam_date"))),
                                new InfoRow(label(requestedChinese, "表格记录日期", "Table Record Date"), formatDateValue(snapshot.get("clinicalRecordDate"))),
                                new InfoRow(label(requestedChinese, "图像形状", "Image Shape"), shapeText(nativePayload.get("shape"))),
                                new InfoRow(label(requestedChinese, "模型", "Model"), model.trim()),
                                new InfoRow(label(requestedChinese, "预测目标", "Target"), display(snapshot.getOrDefault("predictionTarget", task.get("prediction_target")))),
                                new InfoRow(label(requestedChinese, "解释精度", "Explanation Precision"), precisionLabel(explanation.getOrDefault("analysisPrecision", snapshot.get("analysisPrecision")), requestedChinese))
                        )
                );
                writer.summaryCards(
                        label(requestedChinese, "结果摘要", "Result Summary"),
                        List.of(
                                new SummaryCard(label(requestedChinese, "分类结果", "Classification"), display(result.get("predictedLabel"))),
                                new SummaryCard(label(requestedChinese, "自信", "Confidence"), confidenceLabel),
                                new SummaryCard(label(requestedChinese, "置信度", "Confidence Value"), confidence)
                        )
                );

                List<BarItem> roiItems = new ArrayList<>();
                for (Map<String, Object> item : listOfMaps(explanation.get("roiItems"))) {
                    roiItems.add(new BarItem(
                            display(item.getOrDefault("name", item.getOrDefault("roi_name", "ROI"))),
                            attributionAlpha(item), "", ""));
                }
                List<BarItem> categoryItems = new ArrayList<>();
                for (Map<String, Object> item : listOfMaps(explanation.get("categoryItems"))) {
                    categoryItems.add(new BarItem(
                            display(item.getOrDefault("name", item.getOrDefault("category", item.getOrDefault("label", "")))),
                            attributionAlpha(item), "", ""));
                }
                List<BarItem> constellationItems = new ArrayList<>();
                int clusterIndex = 1;
                for (Map<String, Object> cluster : listOfMaps(visualization.get("clusters"))) {
                    Object clusterId = cluster.getOrDefault("cluster_id", cluster.getOrDefault("cluster_index", clusterIndex));
                    String dominantRoi = optionalText(cluster.getOrDefault("dominant_roi_name", firstValue(cluster.get("top_roi_names"), cluster.get("top_rois"))));
                    String clusterConfidence = "available".equals(String.valueOf(cluster.get("similarity_analysis")))
                            ? decimalConfidence(cluster.get("cluster_predicted_confidence")) : "--";
                    constellationItems.add(new BarItem(
                            label(requestedChinese, "体素簇 ", "Cluster ") + clusterId,
                            attributionAlpha(cluster),
                            clusterConfidence, dominantRoi));
                    clusterIndex++;
                }

                writer.newPage(label(requestedChinese, "归因结果", "Attribution Results"));
                writer.note(label(requestedChinese,
                        "红色表示正向贡献，蓝色表示负向贡献。",
                        "Red indicates positive contribution; blue indicates negative contribution."));
                writer.twoCharts(
                        label(requestedChinese, "ROI 归因结果", "ROI Attribution"), roiItems,
                        label(requestedChinese, "全脑归因结果", "Whole-Brain Attribution"), categoryItems
                );
                writer.fullChart(
                        label(requestedChinese, "星宿归因结果", "Constellation Attribution"), constellationItems,
                        label(requestedChinese, "自信", "Confidence"),
                        label(requestedChinese, "主导 ROI", "Dominant ROI")
                );

                writer.newPage(label(requestedChinese, "星宿图", "Constellation Views"));
                writer.twoImages(
                        images.get("axialScreenshot"), label(requestedChinese, "轴位", "Axial"),
                        images.get("coronalScreenshot"), label(requestedChinese, "冠状位", "Coronal")
                );

                writer.newPage(label(requestedChinese, "星宿图（续）", "Constellation Views (continued)"));
                writer.singleImage(images.get("sagittalScreenshot"), label(requestedChinese, "矢状位", "Sagittal"));
                writer.note(label(requestedChinese,
                        "本报告用于科研与辅助分析，不构成正式临床诊断结论。",
                        "This report is intended for research and analytical assistance and is not a clinical diagnosis."));
            }
            document.save(output.toFile());
        }
    }

    private PDFont loadFont(PDDocument document) throws IOException {
        if (fontPath != null && Files.isRegularFile(fontPath)) {
            try (var input = Files.newInputStream(fontPath)) {
                return PDType0Font.load(document, input, true);
            }
        }
        return new PDType1Font(Standard14Fonts.FontName.HELVETICA);
    }

    private String formatDateValue(Object value) {
        if (value == null || String.valueOf(value).isBlank()) return "";
        if (value instanceof java.sql.Date date) return date.toLocalDate().toString();
        if (value instanceof LocalDate date) return date.toString();
        String text = String.valueOf(value).trim();
        if (text.matches("\\d{4}-\\d{2}-\\d{2}")) return text;
        if (text.matches("\\d{4}-\\d{2}-\\d{2}[T ].*")) {
            try {
                Instant instant = text.endsWith("Z") ? Instant.parse(text) : OffsetDateTime.parse(text).toInstant();
                return instant.atZone(ZoneId.of("Asia/Shanghai")).toLocalDate().toString();
            } catch (Exception ignored) {
                return text.substring(0, 10);
            }
        }
        return text;
    }

    private String precisionLabel(Object value, boolean chinese) {
        return switch (String.valueOf(value == null ? "" : value).toUpperCase(Locale.ROOT)) {
            case "LOW" -> chinese ? "快速" : "Quick";
            case "MEDIUM" -> chinese ? "标准" : "Standard";
            case "HIGH" -> chinese ? "精细" : "Detailed";
            default -> display(value);
        };
    }

    static String confidenceLabel(double confidence, boolean chinese) {
        if (confidence > 0.9) return chinese ? "很高" : "Very high";
        if (confidence > 0.8) return chinese ? "较高" : "High";
        if (confidence > 0.7) return chinese ? "中等" : "Moderate";
        if (confidence > 0.6) return chinese ? "犹豫" : "Hesitant";
        return chinese ? "非常犹豫" : "Very hesitant";
    }

    private String label(boolean chinese, String zh, String en) {
        return chinese ? zh : en;
    }

    private String display(Object value) {
        String text = String.valueOf(value == null ? "" : value).trim();
        return text.isEmpty() ? "--" : text;
    }

    private String optionalText(Object value) {
        return String.valueOf(value == null ? "" : value).trim();
    }

    private String shapeText(Object value) {
        if (value instanceof List<?> list && !list.isEmpty()) {
            return list.stream().map(String::valueOf).reduce((a, b) -> a + " × " + b).orElse("--");
        }
        if (value != null && value.getClass().isArray()) {
            int length = java.lang.reflect.Array.getLength(value);
            List<String> parts = new ArrayList<>();
            for (int index = 0; index < length; index++) parts.add(String.valueOf(java.lang.reflect.Array.get(value, index)));
            return String.join(" × ", parts);
        }
        return display(value);
    }

    private Object firstValue(Object first, Object second) {
        for (Object candidate : List.of(first == null ? List.of() : first, second == null ? List.of() : second)) {
            if (candidate instanceof List<?> list && !list.isEmpty()) return list.getFirst();
        }
        return "";
    }

    private double numberValue(Object value) {
        if (value instanceof Number number) return number.doubleValue();
        try { return Double.parseDouble(String.valueOf(value)); }
        catch (Exception exception) { return 0.0; }
    }

    static String decimalConfidence(Object value) {
        if (value == null || String.valueOf(value).isBlank()) return "--";
        double confidence;
        try {
            confidence = value instanceof Number number
                    ? number.doubleValue()
                    : Double.parseDouble(String.valueOf(value));
        } catch (Exception exception) {
            return "--";
        }
        if (!Double.isFinite(confidence)) return "--";
        return String.format(Locale.ROOT, "%.3f", Math.max(0.0, Math.min(1.0, confidence)));
    }

    private Map<String, Object> readMap(Object value) {
        if (value == null) return new LinkedHashMap<>();
        try { return objectMapper.readValue(String.valueOf(value), new TypeReference<>() {}); }
        catch (Exception exception) { return new LinkedHashMap<>(); }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> mapValue(Object value) {
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> listOfMaps(Object value) {
        if (!(value instanceof List<?> list)) return List.of();
        List<Map<String, Object>> result = new ArrayList<>();
        for (Object item : list) if (item instanceof Map<?, ?> map) result.add((Map<String, Object>) map);
        return result;
    }

    private double attributionAlpha(Map<String, Object> item) {
        for (String key : List.of("scoreAlpha", "score_alpha", "alpha")) {
            if (item.containsKey(key)) return Math.max(-1.0, Math.min(1.0, numberValue(item.get(key))));
        }
        return 0.0;
    }

    private String rootMessage(Throwable throwable) {
        Throwable current = throwable;
        while (current.getCause() != null && current.getCause() != current) current = current.getCause();
        String message = current.getMessage();
        return message == null || message.isBlank() ? current.getClass().getSimpleName() : message;
    }

    private record InfoRow(String label, String value) {}
    private record SummaryCard(String label, String value) {}
    private record BarItem(String label, double value, String confidence, String dominantRoi) {}

    private static final class FormalReportWriter implements AutoCloseable {
        private static final PDRectangle PAGE_SIZE = new PDRectangle(PDRectangle.A4.getHeight(), PDRectangle.A4.getWidth());
        private static final float LEFT = 56f;
        private static final float RIGHT = 56f;
        private static final float TOP = 48f;
        private static final float BOTTOM = 42f;
        private final PDDocument document;
        private final PDFont font;
        private final boolean unicode;
        private PDPage page;
        private PDPageContentStream stream;
        private int pageNumber;

        private FormalReportWriter(PDDocument document, PDFont font, boolean unicode) {
            this.document = document;
            this.font = font;
            this.unicode = unicode;
        }

        private void newPage(String title) throws IOException {
            closeStream();
            page = new PDPage(PAGE_SIZE);
            document.addPage(page);
            stream = new PDPageContentStream(document, page);
            pageNumber++;
            text(title, 20f, LEFT, PAGE_SIZE.getHeight() - TOP, true, rgb("101828"));
            line(LEFT, PAGE_SIZE.getHeight() - TOP - 12f, PAGE_SIZE.getWidth() - RIGHT, PAGE_SIZE.getHeight() - TOP - 12f, rgb("98A2B3"), 0.8f);
            line(LEFT, 27f, PAGE_SIZE.getWidth() - RIGHT, 27f, rgb("CBD5E1"), 0.6f);
            text("AD Constellation", 7.8f, LEFT, 15f, false, rgb("4B5563"));
            textRight((unicode ? "第 " : "Page ") + pageNumber + (unicode ? " 页" : ""), 7.8f,
                    PAGE_SIZE.getWidth() - RIGHT, 15f, false, rgb("4B5563"));
        }

        private void infoColumns(String leftTitle, List<InfoRow> leftRows, String rightTitle, List<InfoRow> rightRows) throws IOException {
            float top = PAGE_SIZE.getHeight() - 92f;
            float gap = 18f;
            float width = (PAGE_SIZE.getWidth() - LEFT - RIGHT - gap) / 2f;
            section(leftTitle, LEFT, top);
            infoTable(leftRows, LEFT, top - 22f, width);
            section(rightTitle, LEFT + width + gap, top);
            infoTable(rightRows, LEFT + width + gap, top - 22f, width);
        }

        private void summaryCards(String title, List<SummaryCard> cards) throws IOException {
            float sectionY = 285f;
            section(title, LEFT, sectionY);
            float gap = 10f;
            float width = (PAGE_SIZE.getWidth() - LEFT - RIGHT - gap * 2) / 3f;
            float bottom = 188f;
            for (int index = 0; index < Math.min(3, cards.size()); index++) {
                float x = LEFT + index * (width + gap);
                fillRect(x, bottom, width, 70f, rgb("FFFFFF"));
                strokeRect(x, bottom, width, 70f, rgb("B8C3D0"), 0.65f);
                fillRect(x, bottom + 47f, width, 23f, rgb("EEF1F5"));
                textCentered(cards.get(index).label(), 8.5f, x + width / 2f, bottom + 55f, false, rgb("475467"));
                textCentered(fit(cards.get(index).value(), width - 18f, 16f), 16f, x + width / 2f, bottom + 20f, true, rgb("101828"));
            }
        }

        private void note(String value) throws IOException {
            text(value, 8.8f, LEFT, PAGE_SIZE.getHeight() - 86f, false, rgb("475467"));
        }

        private void twoCharts(String leftTitle, List<BarItem> leftItems, String rightTitle, List<BarItem> rightItems) throws IOException {
            float gap = 18f;
            float width = (PAGE_SIZE.getWidth() - LEFT - RIGHT - gap) / 2f;
            chart(LEFT, 304f, width, 190f, leftTitle, leftItems, false, "", "");
            chart(LEFT + width + gap, 304f, width, 190f, rightTitle, rightItems, false, "", "");
        }

        private void fullChart(String title, List<BarItem> items, String confidenceTitle, String roiTitle) throws IOException {
            chart(LEFT, 54f, PAGE_SIZE.getWidth() - LEFT - RIGHT, 226f, title, items, true, confidenceTitle, roiTitle);
        }

        private void chart(float x, float y, float width, float height, String title, List<BarItem> source,
                           boolean showConfidence, String confidenceTitle, String roiTitle) throws IOException {
            fillRect(x, y, width, height, rgb("FCFDFF"));
            strokeRect(x, y, width, height, rgb("B8C3D0"), 0.65f);
            float leftPadding = 12f;
            float rightPadding = 12f;
            text(title, 11.2f, x + leftPadding, y + height - 20f, true, rgb("111827"));

            float contributionWidth = 62f;
            float confidenceWidth = showConfidence ? 58f : 0f;
            float columnGap = 8f;
            float confidenceRight = x + width - rightPadding;
            float contributionRight = showConfidence
                    ? confidenceRight - confidenceWidth - columnGap
                    : x + width - rightPadding;
            float headerY = y + height - 39f;
            textRight(unicode ? "贡献" : "Contribution", 7.8f, contributionRight, headerY, false, rgb("465366"));
            if (showConfidence) {
                textRight(confidenceTitle, 7.8f, confidenceRight, headerY, false, rgb("465366"));
            }

            List<BarItem> items = source.stream()
                    .sorted(Comparator.comparingDouble(item -> -Math.abs(item.value())))
                    .limit(8).toList();
            if (items.isEmpty()) {
                textCentered(unicode ? "无可展示结果" : "No result available", 9.5f,
                        x + width / 2f, y + height / 2f, false, rgb("667085"));
                return;
            }

            double maximum = items.stream().mapToDouble(item -> Math.abs(item.value())).max().orElse(1.0);
            if (maximum <= 0) maximum = 1.0;
            float rowAreaTop = y + height - 56f;
            float bottomPadding = 13f;
            float availableRowHeight = Math.max(1f, rowAreaTop - y - bottomPadding);
            float rowHeight = Math.max(14f, Math.min(19f, availableRowHeight / items.size()));
            if (rowHeight * items.size() > availableRowHeight) rowHeight = availableRowHeight / items.size();
            float labelWidth = Math.max(72f, contributionRight - contributionWidth - (x + leftPadding) - 8f);
            float trackWidth = Math.max(60f, width - leftPadding - rightPadding);
            float labelFontSize = Math.max(7.4f, Math.min(8.4f, rowHeight * 0.47f));
            float barHeight = Math.max(4.2f, Math.min(5.5f, rowHeight * 0.30f));

            for (int index = 0; index < items.size(); index++) {
                BarItem item = items.get(index);
                float rowY = rowAreaTop - index * rowHeight;
                String itemLabel = item.label();
                if (!item.dominantRoi().isBlank()) itemLabel += " - " + roiTitle + ": " + item.dominantRoi();
                text(fit(itemLabel, labelWidth, labelFontSize), labelFontSize,
                        x + leftPadding, rowY, false, rgb("202939"));
                textRight(perMille(item.value()), 7.9f, contributionRight, rowY, false, rgb("101828"));
                if (showConfidence) {
                    textRight(item.confidence().isBlank() ? "--" : item.confidence(), 7.7f,
                            confidenceRight, rowY, false, rgb("475467"));
                }
                float trackY = Math.max(y + bottomPadding - 1f, rowY - Math.max(8.5f, rowHeight * 0.52f));
                fillRoundRect(x + leftPadding, trackY, trackWidth, barHeight, barHeight / 2f, rgb("E2E6EB"));
                float fillWidth = (float) (trackWidth * Math.abs(item.value()) / maximum);
                if (fillWidth > 0) {
                    fillRoundRect(x + leftPadding, trackY, Math.min(trackWidth, Math.max(2f, fillWidth)),
                            barHeight, barHeight / 2f, item.value() >= 0 ? rgb("B74742") : rgb("3D6FAE"));
                }
            }
        }

        private void twoImages(byte[] first, String firstTitle, byte[] second, String secondTitle) throws IOException {
            float gap = 18f;
            float width = (PAGE_SIZE.getWidth() - LEFT - RIGHT - gap) / 2f;
            imageBox(first, firstTitle, LEFT, 70f, width, 420f);
            imageBox(second, secondTitle, LEFT + width + gap, 70f, width, 420f);
        }

        private void singleImage(byte[] image, String title) throws IOException {
            imageBox(image, title, LEFT, 62f, PAGE_SIZE.getWidth() - LEFT - RIGHT, 432f);
        }

        private void imageBox(byte[] bytes, String title, float x, float y, float width, float height) throws IOException {
            strokeRect(x, y, width, height, rgb("C7D0DC"), 0.55f);
            textCentered(title, 9.5f, x + width / 2f, y + 10f, true, rgb("101828"));
            if (bytes == null || bytes.length == 0) {
                textCentered(unicode ? "无可展示结果" : "No result available", 9.5f,
                        x + width / 2f, y + height / 2f, false, rgb("667085"));
                return;
            }
            PDImageXObject image = PDImageXObject.createFromByteArray(document, bytes, title);
            float availableWidth = width - 12f;
            float availableHeight = height - 34f;
            float scale = Math.min(availableWidth / image.getWidth(), availableHeight / image.getHeight());
            float drawWidth = image.getWidth() * scale;
            float drawHeight = image.getHeight() * scale;
            float drawX = x + (width - drawWidth) / 2f;
            float drawY = y + 25f + (availableHeight - drawHeight) / 2f;
            stream.drawImage(image, drawX, drawY, drawWidth, drawHeight);
        }

        private void infoTable(List<InfoRow> rows, float x, float top, float width) throws IOException {
            float rowHeight = 31f;
            float labelWidth = width * 0.25f;
            for (int index = 0; index < rows.size(); index++) {
                float bottom = top - (index + 1) * rowHeight;
                fillRect(x, bottom, width, rowHeight, rgb("FFFFFF"));
                strokeRect(x, bottom, width, rowHeight, rgb("D5DBE3"), 0.35f);
                line(x + labelWidth, bottom, x + labelWidth, bottom + rowHeight, rgb("DFE4EA"), 0.3f);
                text(fit(rows.get(index).label(), labelWidth - 14f, 8.5f), 8.5f, x + 8f, bottom + 11f, false, rgb("344054"));
                text(fit(rows.get(index).value(), width - labelWidth - 16f, 8.6f), 8.6f,
                        x + labelWidth + 8f, bottom + 11f, false, rgb("101828"));
            }
            strokeRect(x, top - rows.size() * rowHeight, width, rows.size() * rowHeight, rgb("C7D0DC"), 0.55f);
        }

        private void section(String value, float x, float y) throws IOException {
            text(value, 13.2f, x, y, true, rgb("101828"));
        }

        private void text(String value, float size, float x, float y, boolean bold, float[] color) throws IOException {
            stream.beginText();
            stream.setFont(font, size);
            stream.setNonStrokingColor(color[0], color[1], color[2]);
            stream.newLineAtOffset(x, y);
            stream.showText(sanitize(value));
            stream.endText();
        }

        private void textRight(String value, float size, float right, float y, boolean bold, float[] color) throws IOException {
            String safe = sanitize(value);
            float width = font.getStringWidth(safe) / 1000f * size;
            text(safe, size, right - width, y, bold, color);
        }

        private void textCentered(String value, float size, float center, float y, boolean bold, float[] color) throws IOException {
            String safe = sanitize(value);
            float width = font.getStringWidth(safe) / 1000f * size;
            text(safe, size, center - width / 2f, y, bold, color);
        }

        private String fit(String value, float maxWidth, float size) throws IOException {
            String safe = sanitize(value);
            if (font.getStringWidth(safe) / 1000f * size <= maxWidth) return safe;
            String suffix = "...";
            while (!safe.isEmpty() && font.getStringWidth(safe + suffix) / 1000f * size > maxWidth) {
                safe = safe.substring(0, safe.length() - 1);
            }
            return safe.isEmpty() ? suffix : safe + suffix;
        }

        private String perMille(double value) {
            double result = Math.abs(value) * 1000.0;
            String text = result >= 10 ? String.format(Locale.ROOT, "%.1f", result) : String.format(Locale.ROOT, "%.2f", result);
            text = text.replaceAll("0+$", "").replaceAll("\\.$", "");
            return text + (unicode ? "‰" : " per mille");
        }

        private void fillRect(float x, float y, float width, float height, float[] color) throws IOException {
            stream.setNonStrokingColor(color[0], color[1], color[2]);
            stream.addRect(x, y, width, height);
            stream.fill();
        }

        private void strokeRect(float x, float y, float width, float height, float[] color, float lineWidth) throws IOException {
            stream.setStrokingColor(color[0], color[1], color[2]);
            stream.setLineWidth(lineWidth);
            stream.addRect(x, y, width, height);
            stream.stroke();
        }

        private void fillRoundRect(float x, float y, float width, float height, float radius, float[] color) throws IOException {
            // PDFBox has no convenience rounded rectangle; a short filled rectangle with
            // round line caps produces the same restrained report style at this height.
            stream.setNonStrokingColor(color[0], color[1], color[2]);
            stream.addRect(x, y, width, height);
            stream.fill();
        }

        private void line(float x1, float y1, float x2, float y2, float[] color, float width) throws IOException {
            stream.setStrokingColor(color[0], color[1], color[2]);
            stream.setLineWidth(width);
            stream.moveTo(x1, y1);
            stream.lineTo(x2, y2);
            stream.stroke();
        }

        private float[] rgb(String hex) {
            return new float[] {
                    Integer.parseInt(hex.substring(0, 2), 16) / 255f,
                    Integer.parseInt(hex.substring(2, 4), 16) / 255f,
                    Integer.parseInt(hex.substring(4, 6), 16) / 255f
            };
        }

        private String sanitize(String value) {
            String text = value == null ? "" : value.replace("\r", " ").replace("\n", " ");
            if (unicode) return text;
            return text.chars().mapToObj(code -> code >= 32 && code <= 126 ? String.valueOf((char) code) : "?")
                    .collect(java.util.stream.Collectors.joining());
        }

        private void closeStream() throws IOException {
            if (stream != null) {
                stream.close();
                stream = null;
            }
        }

        @Override
        public void close() throws IOException {
            closeStream();
        }
    }
}
