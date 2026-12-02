package com.frank.backend.prediction;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import com.frank.backend.common.BusinessException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.io.InputStream;
import java.io.OutputStream;
import java.io.Reader;
import java.io.Writer;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

@Service
public class PredictionArtifactService {
    public static final String VISUALIZATION_ARTIFACT_VERSION = "1";
    private final ObjectMapper objectMapper;
    private final Path storageRoot;
    private final Path predictionRoot;

    public PredictionArtifactService(ObjectMapper objectMapper,
                                     @Value("${adnc.storage.root}") String storageRoot) throws Exception {
        this.objectMapper = objectMapper;
        this.storageRoot = Path.of(storageRoot).toAbsolutePath().normalize();
        this.predictionRoot = this.storageRoot.resolve("predictions").normalize();
        Files.createDirectories(this.predictionRoot);
    }

    public StoredArtifact stageVisualization(long taskId, Map<String, Object> visualization) throws Exception {
        ArtifactPaths paths = createArtifactPaths(taskId);
        try {
            try (OutputStream output = Files.newOutputStream(paths.temporary());
                 GZIPOutputStream gzip = new GZIPOutputStream(output, 128 * 1024)) {
                objectMapper.writeValue(gzip, visualization == null ? Map.of() : visualization);
            }
            return finishArtifact(paths);
        } catch (Exception exception) {
            deleteStagedPaths(paths);
            throw exception;
        }
    }

    public StoredArtifact stageVisualizationJson(long taskId, Reader source) throws Exception {
        if (source == null) throw new BusinessException("历史预测可视化载荷为空");
        ArtifactPaths paths = createArtifactPaths(taskId);
        try {
            try (OutputStream output = Files.newOutputStream(paths.temporary());
                 GZIPOutputStream gzip = new GZIPOutputStream(output, 128 * 1024);
                 Writer writer = new java.io.OutputStreamWriter(gzip, StandardCharsets.UTF_8)) {
                char[] buffer = new char[128 * 1024];
                int read;
                while ((read = source.read(buffer)) >= 0) {
                    if (read > 0) writer.write(buffer, 0, read);
                }
            }
            return finishArtifact(paths);
        } catch (Exception exception) {
            deleteStagedPaths(paths);
            throw exception;
        }
    }

    private ArtifactPaths createArtifactPaths(long taskId) throws Exception {
        Path directory = predictionRoot.resolve(String.format("task_%010d", taskId)).normalize();
        if (!directory.startsWith(predictionRoot)) {
            throw new BusinessException("预测可视化存储路径非法");
        }
        Files.createDirectories(directory);
        String fileName = "visualization_" + UUID.randomUUID().toString().replace("-", "") + ".json.gz";
        Path target = directory.resolve(fileName).normalize();
        return new ArtifactPaths(target, directory.resolve(fileName + ".part").normalize());
    }

    private StoredArtifact finishArtifact(ArtifactPaths paths) throws Exception {
        moveAtomically(paths.temporary(), paths.target());
        return new StoredArtifact(
                paths.target().toString(),
                sha256(paths.target()),
                Files.size(paths.target()),
                VISUALIZATION_ARTIFACT_VERSION
        );
    }

    private void deleteStagedPaths(ArtifactPaths paths) {
        try { Files.deleteIfExists(paths.temporary()); } catch (Exception ignored) { }
        try { Files.deleteIfExists(paths.target()); } catch (Exception ignored) { }
    }

    public Map<String, Object> readVisualization(Map<String, Object> row) {
        String artifactPath = text(row.get("visualization_artifact_path"));
        if (!artifactPath.isBlank()) {
            Path path = managedFile(artifactPath);
            if (path == null) {
                throw new BusinessException("预测可视化文件不存在或路径非法");
            }
            try (InputStream input = Files.newInputStream(path);
                 GZIPInputStream gzip = new GZIPInputStream(input, 128 * 1024)) {
                return objectMapper.readValue(gzip, new TypeReference<>() {});
            } catch (Exception exception) {
                throw new BusinessException("预测可视化文件读取失败：" + rootMessage(exception));
            }
        }
        return readJsonMap(row.get("visualization_json"));
    }

    public String manifestJson(StoredArtifact artifact, Map<String, Object> visualization) throws Exception {
        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("storage", "gzip-json-file");
        manifest.put("artifactVersion", artifact.version());
        manifest.put("artifactSize", artifact.size());
        manifest.put("artifactSha256", artifact.sha256());
        Map<String, Object> nativePayload = mapValue(visualization == null ? null : visualization.get("native"));
        if (nativePayload.get("shape") != null) {
            manifest.put("native", Map.of("shape", nativePayload.get("shape")));
        }
        List<Map<String, Object>> clusterSummary = new ArrayList<>();
        Object clustersValue = visualization == null ? null : visualization.get("clusters");
        if (clustersValue instanceof List<?> clusters) {
            for (Object item : clusters) {
                if (!(item instanceof Map<?, ?> raw)) continue;
                Map<String, Object> cluster = mapValue(raw);
                Map<String, Object> summary = new LinkedHashMap<>();
                for (String key : List.of(
                        "cluster_id", "cluster_index", "node_count", "score_alpha", "scoreAlpha",
                        "cluster_predicted_confidence", "similarity_analysis", "dominant_roi_name",
                        "top_roi_names", "top_rois")) {
                    if (cluster.containsKey(key)) summary.put(key, cluster.get(key));
                }
                clusterSummary.add(summary);
            }
        }
        clusterSummary.sort(Comparator.comparingDouble(this::clusterMagnitude).reversed());
        manifest.put("clusters", clusterSummary.stream().limit(8).toList());
        return objectMapper.writeValueAsString(manifest);
    }

    public void completeReplacement(String previousPath, StoredArtifact staged) {
        Runnable commitCleanup = () -> deleteManagedFile(previousPath, staged.path());
        Runnable rollbackCleanup = () -> deleteManagedFile(staged.path(), null);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    if (status == TransactionSynchronization.STATUS_COMMITTED) {
                        commitCleanup.run();
                    } else {
                        rollbackCleanup.run();
                    }
                }
            });
        } else {
            commitCleanup.run();
        }
    }

    public void discard(StoredArtifact artifact) {
        if (artifact != null) {
            deleteManagedFile(artifact.path(), null);
        }
    }

    public Path managedFile(String rawPath) {
        if (rawPath == null || rawPath.isBlank()) return null;
        try {
            Path path = Path.of(rawPath).toAbsolutePath().normalize();
            return path.startsWith(predictionRoot) && Files.isRegularFile(path) ? path : null;
        } catch (Exception ignored) {
            return null;
        }
    }

    private void deleteManagedFile(String rawPath, String keepPath) {
        if (rawPath == null || rawPath.isBlank() || rawPath.equals(keepPath)) return;
        try {
            Path path = Path.of(rawPath).toAbsolutePath().normalize();
            if (!path.startsWith(predictionRoot)) return;
            Files.deleteIfExists(path);
            cleanupEmptyParents(path.getParent());
        } catch (Exception ignored) {
        }
    }

    private void cleanupEmptyParents(Path directory) {
        Path current = directory;
        while (current != null && current.startsWith(predictionRoot) && !current.equals(predictionRoot)) {
            try (var entries = Files.list(current)) {
                if (entries.findAny().isPresent()) return;
            } catch (Exception exception) {
                return;
            }
            try {
                Files.deleteIfExists(current);
            } catch (Exception exception) {
                return;
            }
            current = current.getParent();
        }
    }

    private Map<String, Object> readJsonMap(Object value) {
        if (value == null || String.valueOf(value).isBlank()) return new LinkedHashMap<>();
        try {
            return objectMapper.readValue(String.valueOf(value), new TypeReference<>() {});
        } catch (Exception exception) {
            return new LinkedHashMap<>();
        }
    }


    @SuppressWarnings("unchecked")
    private Map<String, Object> mapValue(Object value) {
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
    }

    private double clusterMagnitude(Map<String, Object> cluster) {
        for (String key : List.of("scoreAlpha", "score_alpha")) {
            Object value = cluster.get(key);
            if (value instanceof Number number) return Math.abs(number.doubleValue());
            try {
                if (value != null) return Math.abs(Double.parseDouble(String.valueOf(value)));
            } catch (Exception ignored) {
            }
        }
        return 0.0;
    }

    private void moveAtomically(Path source, Path target) throws Exception {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException exception) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private String sha256(Path path) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream input = Files.newInputStream(path)) {
            byte[] buffer = new byte[128 * 1024];
            int read;
            while ((read = input.read(buffer)) >= 0) {
                if (read > 0) digest.update(buffer, 0, read);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private String text(Object value) {
        return String.valueOf(value == null ? "" : value).trim();
    }

    private String rootMessage(Throwable throwable) {
        Throwable current = throwable;
        while (current.getCause() != null && current.getCause() != current) current = current.getCause();
        String message = current.getMessage();
        return message == null || message.isBlank() ? current.getClass().getSimpleName() : message;
    }

    private record ArtifactPaths(Path target, Path temporary) {}

    public record StoredArtifact(String path, String sha256, long size, String version) {}
}
