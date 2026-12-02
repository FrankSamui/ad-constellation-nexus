package com.frank.backend.common;

import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class ClassificationTargetSupport {
    public static final String PMCI_SMCI = "pMCI/sMCI";
    public static final String AD_MCI = "AD/MCI";

    private ClassificationTargetSupport() { }

    public static String normalize(Object value) {
        String text = String.valueOf(value == null ? "" : value).trim()
                .replace('\\', '/')
                .replace('_', '/');
        String folded = text.toLowerCase(Locale.ROOT);
        if ("pmci/smci".equals(folded)) {
            return PMCI_SMCI;
        }
        if ("ad/mci".equals(folded)) {
            return AD_MCI;
        }
        throw new BusinessException("不支持的分类目标：" + text);
    }

    public static String positiveLabel(String target) {
        return AD_MCI.equals(normalize(target)) ? "AD" : "pMCI";
    }

    public static String negativeLabel(String target) {
        return AD_MCI.equals(normalize(target)) ? "MCI" : "sMCI";
    }

    public static void normalizeSnapshot(Map<String, Object> snapshot, Object fallbackTarget) {
        String target = normalize(snapshot.getOrDefault("predictionTarget", fallbackTarget));
        snapshot.put("predictionTarget", target);
    }

    public static void normalizeResult(Map<String, Object> result, String target, Object fallbackThreshold) {
        String canonicalTarget = normalize(target);
        result.put("classificationTarget", canonicalTarget);
        Boolean positive = positiveClass(result.get("probability"),
                result.getOrDefault("decisionThreshold", fallbackThreshold));
        if (positive == null) {
            positive = binaryLabel(result.get("predictedLabel"));
        }
        if (positive != null) {
            result.put("predictedLabel", positive ? positiveLabel(canonicalTarget) : negativeLabel(canonicalTarget));
        }
    }

    public static void normalizeVisualization(Map<String, Object> visualization, String target) {
        Object clustersValue = visualization.get("clusters");
        if (!(clustersValue instanceof List<?> clusters)) {
            return;
        }
        String canonicalTarget = normalize(target);
        for (Object value : clusters) {
            if (!(value instanceof Map<?, ?> raw)) {
                continue;
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> cluster = (Map<String, Object>) raw;
            Boolean positive = positiveClass(cluster.get("cluster_positive_probability"),
                    cluster.getOrDefault("cluster_classification_threshold", 0.5));
            if (positive == null) {
                positive = binaryLabel(cluster.getOrDefault(
                        "cluster_predicted_label_raw",
                        cluster.get("cluster_predicted_label")));
            }
            if (positive != null) {
                cluster.put("cluster_predicted_label",
                        positive ? positiveLabel(canonicalTarget) : negativeLabel(canonicalTarget));
            }
        }
    }

    private static Boolean positiveClass(Object probabilityValue, Object thresholdValue) {
        Double probability = number(probabilityValue);
        if (probability == null) {
            return null;
        }
        Double threshold = number(thresholdValue);
        return probability >= (threshold == null ? 0.5 : threshold);
    }

    private static Boolean binaryLabel(Object value) {
        String text = String.valueOf(value == null ? "" : value).trim().toLowerCase(Locale.ROOT);
        if (List.of("1", "pmci", "ad", "positive", "true", "yes").contains(text)) {
            return true;
        }
        if (List.of("0", "smci", "mci", "negative", "false", "no").contains(text)) {
            return false;
        }
        return null;
    }

    private static Double number(Object value) {
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        try {
            return value == null ? null : Double.parseDouble(String.valueOf(value));
        } catch (NumberFormatException exception) {
            return null;
        }
    }
}
