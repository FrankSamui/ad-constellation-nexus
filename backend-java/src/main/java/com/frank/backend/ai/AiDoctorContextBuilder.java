package com.frank.backend.ai;

import com.frank.backend.common.BusinessException;
import com.frank.backend.common.ClassificationTargetSupport;
import com.frank.backend.prediction.PredictionService;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

@Component
final class AiDoctorContextBuilder {
    private static final Set<String> COVARIATE_NAMES = Set.of(
            "vol_TIV", "sex", "age", "education", "mri_field_str"
    );

    private final PredictionService predictionService;

    AiDoctorContextBuilder(PredictionService predictionService) {
        this.predictionService = predictionService;
    }

    Map<String, Object> build(long taskId) {
        Map<String, Object> task = predictionService.detail(taskId);
        if (!"SUCCEEDED".equals(String.valueOf(task.get("status")))) {
            throw new BusinessException("仅执行成功的预测记录可以使用 AI 医生");
        }

        Map<String, Object> snapshot = map(task.get("inputSnapshot"));
        Map<String, Object> result = map(task.get("result"));
        Map<String, Object> explanation = map(task.get("explanation"));
        Map<String, Object> visualization = map(task.get("visualization"));
        String target = ClassificationTargetSupport.normalize(
                snapshot.getOrDefault("predictionTarget", task.get("prediction_target"))
        );
        String predictedLabel = text(result.get("predictedLabel"));
        double confidence = clamp01(number(result.get("confidence")));
        boolean predictedPositive = ClassificationTargetSupport.positiveLabel(target).equalsIgnoreCase(predictedLabel);

        Map<String, Object> context = new LinkedHashMap<>();
        context.put("classificationTask", target);
        context.put("predictedLabel", predictedLabel);
        context.put("confidenceText", confidenceText(confidence));
        context.put("confidenceValue", String.format(Locale.ROOT, "%.3f", confidence));
        context.put("scopeNote", "仅包含当前网页柱状图展示的项目，不包含图像、患者身份信息或未展示的全量归因数据。");
        context.put("tabularAttributions", tabularItems(explanation, result, snapshot, predictedPositive));
        context.put("roiAttributions", roiItems(explanation, predictedPositive));
        context.put("wholeBrainAttributions", categoryItems(explanation, predictedPositive));
        context.put("constellationAttributions", clusterItems(visualization, predictedPositive));
        return context;
    }

    private List<Map<String, Object>> tabularItems(Map<String, Object> explanation,
                                                    Map<String, Object> result,
                                                    Map<String, Object> snapshot,
                                                    boolean predictedPositive) {
        List<Map<String, Object>> source = maps(explanation.get("featureItems"));
        if (source.isEmpty()) {
            source = fallbackFeatureItems(explanation, result, snapshot);
        }
        Map<String, Object> values = map(snapshot.get("features"));
        return source.stream()
                .filter(item -> !Boolean.FALSE.equals(item.get("significant")))
                .filter(item -> !COVARIATE_NAMES.contains(featureKey(item)))
                .sorted(byMagnitude())
                .limit(18)
                .map(item -> {
                    String key = featureKey(item);
                    double score = attributionValue(item);
                    Map<String, Object> output = attributionBase(
                            key,
                            AiDoctorFeatureDictionary.featureDisplayName(key),
                            score,
                            predictedPositive,
                            "表格特征归因"
                    );
                    if (values.containsKey(key)) {
                        output.put("valueText", formatValue(values.get(key)));
                    }
                    output.put("interpretationHint", AiDoctorFeatureDictionary.featureHint(key));
                    return output;
                })
                .toList();
    }

    private List<Map<String, Object>> roiItems(Map<String, Object> explanation, boolean predictedPositive) {
        return maps(explanation.get("roiItems")).stream()
                .sorted(byMagnitude())
                .limit(8)
                .map(item -> {
                    String name = firstText(item, "name", "roi_name", "label");
                    Object tissue = item.get("dominant_tissue");
                    String tissueText = "white_matter".equals(String.valueOf(tissue)) ? "白质" : "灰质";
                    String displayName = name.isBlank() ? "未命名 ROI" : name + "（" + tissueText + "）";
                    Map<String, Object> output = attributionBase(
                            name,
                            displayName,
                            attributionValue(item),
                            predictedPositive,
                            "LPBA40 ROI 归因"
                    );
                    output.put("interpretationHint", AiDoctorFeatureDictionary.roiHint(name, tissue));
                    return output;
                })
                .toList();
    }

    private List<Map<String, Object>> categoryItems(Map<String, Object> explanation, boolean predictedPositive) {
        return maps(explanation.get("categoryItems")).stream()
                .sorted(byMagnitude())
                .limit(8)
                .map(item -> {
                    String category = firstText(item, "category", "name", "label");
                    Map<String, Object> output = attributionBase(
                            category,
                            AiDoctorFeatureDictionary.categoryDisplayName(category),
                            attributionValue(item),
                            predictedPositive,
                            "全脑类别归因"
                    );
                    output.put("interpretationHint", AiDoctorFeatureDictionary.categoryHint(category));
                    return output;
                })
                .toList();
    }

    private List<Map<String, Object>> clusterItems(Map<String, Object> visualization, boolean predictedPositive) {
        Map<String, Object> config = map(visualization.get("clusterConfig"));
        int minimum = (int) Math.max(1, number(config.getOrDefault("minClusterNodes", 5)));
        List<Map<String, Object>> clusters = maps(visualization.get("clusters")).stream()
                .filter(item -> nodeCount(item) >= minimum)
                .sorted(byMagnitude())
                .limit(8)
                .toList();
        List<Map<String, Object>> output = new ArrayList<>();
        int fallbackIndex = 1;
        for (Map<String, Object> item : clusters) {
            Object clusterId = item.getOrDefault("cluster_id", item.getOrDefault("cluster_index", fallbackIndex));
            String label = "体素簇 " + clusterId;
            Map<String, Object> row = attributionBase(
                    String.valueOf(clusterId),
                    label,
                    attributionValue(item),
                    predictedPositive,
                    "星宿归因"
            );
            row.put("nodeCount", nodeCount(item));
            List<String> roiNames = stringList(item.get("top_roi_names"));
            if (roiNames.isEmpty()) {
                roiNames = stringList(item.get("top_rois"));
            }
            if (!roiNames.isEmpty()) {
                row.put("mainRois", roiNames);
            }
            if ("available".equals(String.valueOf(item.get("similarity_analysis")))) {
                row.put("clusterPredictedLabel", text(item.get("cluster_predicted_label")));
                row.put("clusterConfidence", formatConfidence(item.get("cluster_predicted_confidence")));
            }
            row.put("interpretationHint", AiDoctorFeatureDictionary.clusterHintForRois(String.join("、", roiNames)));
            output.add(row);
            fallbackIndex++;
        }
        return output;
    }

    private List<Map<String, Object>> fallbackFeatureItems(Map<String, Object> explanation,
                                                            Map<String, Object> result,
                                                            Map<String, Object> snapshot) {
        List<String> columns = stringList(explanation.get("featureColumns"));
        if (columns.isEmpty()) {
            columns = new ArrayList<>(map(result.getOrDefault("featureFrame", snapshot.get("features"))).keySet());
        }
        List<Object> values = list(explanation.get("tabAttributions"));
        List<Object> mask = list(explanation.get("tabSignificanceMask"));
        double denominator = number(explanation.get("tabAlphaDenominator"));
        if (denominator <= 1e-12) {
            denominator = values.stream().mapToDouble(value -> Math.abs(number(value))).sum();
        }
        List<Map<String, Object>> items = new ArrayList<>();
        for (int index = 0; index < columns.size() && index < values.size(); index++) {
            if (index < mask.size() && !truthy(mask.get(index))) {
                continue;
            }
            double signed = number(values.get(index));
            if (!Double.isFinite(signed) || denominator <= 1e-12) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("feature_name", columns.get(index));
            item.put("score_alpha", clamp(signed / denominator));
            item.put("significant", true);
            items.add(item);
        }
        return items;
    }

    private Map<String, Object> attributionBase(String key, String displayName, double score,
                                                boolean predictedPositive, String source) {
        Map<String, Object> output = new LinkedHashMap<>();
        output.put("key", key);
        output.put("displayName", displayName);
        output.put("attributionText", formatPerMille(score));
        output.put("directionText", directionText(score, predictedPositive));
        output.put("source", source);
        return output;
    }

    private String directionText(double score, boolean predictedPositive) {
        if (Math.abs(score) <= 1e-12) {
            return "影响方向不明显";
        }
        boolean supportsPositive = score > 0;
        return supportsPositive == predictedPositive ? "支持当前预测" : "削弱当前预测";
    }

    private Comparator<Map<String, Object>> byMagnitude() {
        return Comparator.comparingDouble((Map<String, Object> item) -> Math.abs(attributionValue(item))).reversed();
    }

    private double attributionValue(Map<String, Object> item) {
        for (String key : List.of("scoreAlpha", "score_alpha", "alpha", "value")) {
            if (item.containsKey(key)) {
                return clamp(number(item.get(key)));
            }
        }
        return 0;
    }

    private String featureKey(Map<String, Object> item) {
        return firstText(item, "feature_name", "featureName", "label", "name");
    }

    private int nodeCount(Map<String, Object> item) {
        double declared = number(item.getOrDefault("node_count", 0));
        if (declared > 0) {
            return (int) declared;
        }
        return list(item.get("nodes")).size();
    }

    private String confidenceText(double value) {
        if (value > 0.9) return "很高";
        if (value > 0.8) return "较高";
        if (value > 0.7) return "中等";
        if (value > 0.6) return "犹豫";
        return "非常犹豫";
    }

    private String formatConfidence(Object value) {
        double numeric = clamp01(number(value));
        return String.format(Locale.ROOT, "%.3f", numeric);
    }

    private String formatPerMille(double value) {
        double perMille = Math.abs(value) * 1000.0;
        String text = perMille >= 10
                ? String.format(Locale.ROOT, "%.1f", perMille)
                : String.format(Locale.ROOT, "%.2f", perMille);
        text = text.replaceAll("0+$", "").replaceAll("\\.$", "");
        return text + "‰";
    }

    private String formatValue(Object value) {
        if (value instanceof Number number) {
            return String.format(Locale.ROOT, "%.6g", number.doubleValue());
        }
        return text(value);
    }

    private String firstText(Map<String, Object> map, String... keys) {
        for (String key : keys) {
            String value = text(map.get(key));
            if (!value.isBlank()) {
                return value;
            }
        }
        return "";
    }

    private boolean truthy(Object value) {
        if (value instanceof Boolean bool) return bool;
        if (value instanceof Number number) return number.doubleValue() != 0;
        return Boolean.parseBoolean(text(value));
    }

    private double clamp(double value) {
        if (!Double.isFinite(value)) return 0;
        return Math.max(-1, Math.min(1, value));
    }

    private double clamp01(double value) {
        if (!Double.isFinite(value)) return 0;
        return Math.max(0, Math.min(1, value));
    }

    private double number(Object value) {
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        try {
            return value == null ? 0 : Double.parseDouble(String.valueOf(value));
        } catch (NumberFormatException exception) {
            return 0;
        }
    }

    private String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> map(Object value) {
        return value instanceof Map<?, ?> raw ? (Map<String, Object>) raw : Map.of();
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> maps(Object value) {
        if (!(value instanceof List<?> list)) return List.of();
        return list.stream().filter(Map.class::isInstance).map(item -> (Map<String, Object>) item).toList();
    }

    @SuppressWarnings("unchecked")
    private List<Object> list(Object value) {
        return value instanceof List<?> list ? (List<Object>) list : List.of();
    }

    private List<String> stringList(Object value) {
        return list(value).stream().map(this::text).filter(item -> !item.isBlank()).toList();
    }
}
