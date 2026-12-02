package com.frank.backend.report;

import com.frank.backend.common.BusinessException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class ReportSnapshotService {
    public static final String RENDER_VERSION = "vtkjs-report-0.0.4.12-1";
    private static final long MAX_IMAGE_BYTES = 32L * 1024L * 1024L;
    private static final int MAX_IMAGE_EDGE = 4096;
    private final JdbcTemplate jdbcTemplate;
    private final Path storageRoot;
    private final Path snapshotRoot;

    public ReportSnapshotService(JdbcTemplate jdbcTemplate,
                                 @Value("${adnc.storage.root}") String storageRoot) throws Exception {
        this.jdbcTemplate = jdbcTemplate;
        this.storageRoot = Path.of(storageRoot).toAbsolutePath().normalize();
        this.snapshotRoot = this.storageRoot.resolve("report-snapshots").normalize();
        Files.createDirectories(this.snapshotRoot);
    }

    public Map<String, Object> status(long taskId) {
        String sourceDigest = sourceDigest(taskId);
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT * FROM report_snapshot WHERE prediction_task_id=?", taskId);
        if (rows.isEmpty()) {
            return Map.of(
                    "cached", false,
                    "renderVersion", RENDER_VERSION,
                    "sourceDigest", sourceDigest
            );
        }
        Map<String, Object> row = rows.getFirst();
        boolean valid = RENDER_VERSION.equals(text(row.get("render_version")))
                && sourceDigest.equals(text(row.get("source_digest")))
                && imagePath(row.get("axial_path")) != null
                && imagePath(row.get("coronal_path")) != null
                && imagePath(row.get("sagittal_path")) != null;
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("cached", valid);
        result.put("renderVersion", RENDER_VERSION);
        result.put("sourceDigest", sourceDigest);
        if (valid) {
            result.put("imageWidth", row.get("image_width"));
            result.put("imageHeight", row.get("image_height"));
            result.put("updatedAt", row.get("updated_at"));
        }
        return result;
    }

    @Transactional
    public Map<String, Object> store(long taskId, String expectedSourceDigest,
                                     MultipartFile axial, MultipartFile coronal,
                                     MultipartFile sagittal) throws Exception {
        List<Long> locked = jdbcTemplate.queryForList(
                "SELECT id FROM prediction_task WHERE id=? FOR UPDATE", Long.class, taskId);
        if (locked.isEmpty()) throw new BusinessException("预测记录不存在");
        String sourceDigest = sourceDigest(taskId);
        if (expectedSourceDigest == null || !sourceDigest.equals(expectedSourceDigest.trim())) {
            throw new BusinessException("预测可视化已更新，请重新准备报告截图");
        }
        ImagePayload axialImage = validatePng("轴位", axial);
        ImagePayload coronalImage = validatePng("冠状位", coronal);
        ImagePayload sagittalImage = validatePng("矢状位", sagittal);
        if (axialImage.width() != coronalImage.width() || axialImage.width() != sagittalImage.width()
                || axialImage.height() != coronalImage.height() || axialImage.height() != sagittalImage.height()) {
            throw new BusinessException("三张报告截图尺寸必须一致");
        }

        Path directory = snapshotRoot.resolve(String.format("task_%010d", taskId)).normalize();
        if (!directory.startsWith(snapshotRoot)) throw new BusinessException("报告截图存储路径非法");
        Files.createDirectories(directory);
        String suffix = sourceDigest.substring(0, 16) + "_" + UUID.randomUUID().toString().substring(0, 8);
        List<String> stagedPaths = new ArrayList<>();
        List<String> previousPaths = currentPaths(taskId);
        try {
            Path newAxial = writeAtomic(directory.resolve("axial_" + suffix + ".png"), axialImage.bytes());
            stagedPaths.add(newAxial.toString());
            Path newCoronal = writeAtomic(directory.resolve("coronal_" + suffix + ".png"), coronalImage.bytes());
            stagedPaths.add(newCoronal.toString());
            Path newSagittal = writeAtomic(directory.resolve("sagittal_" + suffix + ".png"), sagittalImage.bytes());
            stagedPaths.add(newSagittal.toString());
            jdbcTemplate.update(
                    "INSERT INTO report_snapshot(prediction_task_id,render_version,source_digest,axial_path,coronal_path," +
                            "sagittal_path,image_width,image_height) VALUES(?,?,?,?,?,?,?,?) " +
                            "ON DUPLICATE KEY UPDATE render_version=VALUES(render_version),source_digest=VALUES(source_digest)," +
                            "axial_path=VALUES(axial_path),coronal_path=VALUES(coronal_path),sagittal_path=VALUES(sagittal_path)," +
                            "image_width=VALUES(image_width),image_height=VALUES(image_height),updated_at=CURRENT_TIMESTAMP",
                    taskId, RENDER_VERSION, sourceDigest, newAxial.toString(), newCoronal.toString(), newSagittal.toString(),
                    axialImage.width(), axialImage.height());
            registerReplacementCleanup(previousPaths, List.copyOf(stagedPaths));
        } catch (Exception exception) {
            deletePaths(stagedPaths);
            throw exception;
        }
        return status(taskId);
    }

    public Map<String, byte[]> requireImages(long taskId) throws Exception {
        String sourceDigest = sourceDigest(taskId);
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT * FROM report_snapshot WHERE prediction_task_id=?", taskId);
        if (rows.isEmpty()) throw new BusinessException("报告截图尚未准备，请重新生成报告");
        Map<String, Object> row = rows.getFirst();
        if (!RENDER_VERSION.equals(text(row.get("render_version")))
                || !sourceDigest.equals(text(row.get("source_digest")))) {
            throw new BusinessException("报告截图已失效，请重新生成报告");
        }
        Map<String, byte[]> images = new LinkedHashMap<>();
        images.put("axialScreenshot", Files.readAllBytes(requiredImage(row.get("axial_path"))));
        images.put("coronalScreenshot", Files.readAllBytes(requiredImage(row.get("coronal_path"))));
        images.put("sagittalScreenshot", Files.readAllBytes(requiredImage(row.get("sagittal_path"))));
        return images;
    }

    public List<String> pathsForPrediction(long taskId) {
        return currentPaths(taskId);
    }

    private String sourceDigest(long taskId) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT t.status,COALESCE(t.visualization_artifact_sha256,SHA2(COALESCE(t.visualization_json,''),256)) visualization_sha," +
                        "f.sha256 original_sha FROM prediction_task t JOIN mri_file f " +
                        "ON f.exam_id=t.mri_exam_id AND f.file_role='ORIGINAL' WHERE t.id=?", taskId);
        if (rows.isEmpty()) throw new BusinessException("预测记录或原始 MRI 不存在");
        Map<String, Object> row = rows.getFirst();
        if (!"SUCCEEDED".equals(text(row.get("status")))) {
            throw new BusinessException("仅执行成功的预测记录可以准备报告截图");
        }
        String visualizationDigest = text(row.get("visualization_sha"));
        String source = RENDER_VERSION + "\n" + text(row.get("original_sha")) + "\n" + visualizationDigest;
        return sha256(source.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private ImagePayload validatePng(String name, MultipartFile file) throws Exception {
        if (file == null || file.isEmpty()) throw new BusinessException(name + "截图为空");
        if (file.getSize() > MAX_IMAGE_BYTES) throw new BusinessException(name + "截图超过 32 MB");
        byte[] bytes = file.getBytes();
        if (bytes.length < 8 || bytes[0] != (byte) 0x89 || bytes[1] != 0x50 || bytes[2] != 0x4E
                || bytes[3] != 0x47 || bytes[4] != 0x0D || bytes[5] != 0x0A || bytes[6] != 0x1A || bytes[7] != 0x0A) {
            throw new BusinessException(name + "截图不是有效 PNG 文件");
        }
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(bytes));
        if (image == null || image.getWidth() < 320 || image.getHeight() < 240
                || image.getWidth() > MAX_IMAGE_EDGE || image.getHeight() > MAX_IMAGE_EDGE) {
            throw new BusinessException(name + "截图尺寸无效");
        }
        return new ImagePayload(bytes, image.getWidth(), image.getHeight());
    }

    private Path writeAtomic(Path target, byte[] bytes) throws Exception {
        Path normalized = target.toAbsolutePath().normalize();
        if (!normalized.startsWith(snapshotRoot)) throw new BusinessException("报告截图存储路径非法");
        Path temporary = normalized.resolveSibling(normalized.getFileName() + ".part");
        try {
            Files.write(temporary, bytes);
            try {
                Files.move(temporary, normalized, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException exception) {
                Files.move(temporary, normalized, StandardCopyOption.REPLACE_EXISTING);
            }
            return normalized;
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private List<String> currentPaths(long taskId) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT axial_path,coronal_path,sagittal_path FROM report_snapshot WHERE prediction_task_id=?", taskId);
        if (rows.isEmpty()) return List.of();
        Map<String, Object> row = rows.getFirst();
        List<String> paths = new ArrayList<>();
        for (String key : List.of("axial_path", "coronal_path", "sagittal_path")) {
            String value = text(row.get(key));
            if (!value.isBlank()) paths.add(value);
        }
        return paths;
    }

    private void registerReplacementCleanup(List<String> previousPaths, List<String> stagedPaths) {
        Runnable committed = () -> deletePaths(previousPaths.stream().filter(path -> !stagedPaths.contains(path)).toList());
        Runnable rolledBack = () -> deletePaths(stagedPaths);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    if (status == TransactionSynchronization.STATUS_COMMITTED) committed.run();
                    else rolledBack.run();
                }
            });
        } else committed.run();
    }

    private Path requiredImage(Object rawPath) {
        Path path = imagePath(rawPath);
        if (path == null) throw new BusinessException("报告截图文件不存在或路径非法");
        return path;
    }

    private Path imagePath(Object rawPath) {
        try {
            Path path = Path.of(text(rawPath)).toAbsolutePath().normalize();
            return path.startsWith(snapshotRoot) && Files.isRegularFile(path) ? path : null;
        } catch (Exception ignored) {
            return null;
        }
    }


    private void deletePaths(List<String> paths) {
        for (String rawPath : paths) {
            try {
                Path path = Path.of(rawPath).toAbsolutePath().normalize();
                if (path.startsWith(snapshotRoot)) Files.deleteIfExists(path);
            } catch (Exception ignored) {
            }
        }
    }

    private String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception exception) {
            throw new IllegalStateException("SHA-256 不可用", exception);
        }
    }

    private String text(Object value) {
        return String.valueOf(value == null ? "" : value).trim();
    }

    private record ImagePayload(byte[] bytes, int width, int height) {}
}
