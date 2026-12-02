package com.frank.backend.ai;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

final class AiDoctorFeatureDictionary {
    private static final Map<String, String> FEATURE_NAMES = Map.ofEntries(
            Map.entry("vol_rel_WMH", "脑白质高信号相对体积"),
            Map.entry("surf_TSA", "皮层厚度"),
            Map.entry("vol_rel_csf", "脑脊液相对体积"),
            Map.entry("vol_rel_gm", "灰质相对体积"),
            Map.entry("vol_rel_wm", "白质相对体积"),
            Map.entry("dist_thickness_1", "全局皮层厚度均值"),
            Map.entry("dist_thickness_2", "全局皮层厚度标准差"),
            Map.entry("ptau_csf", "脑脊液 pTau181"),
            Map.entry("ptau/ab42_csf", "脑脊液 pTau181/Aβ42 比值"),
            Map.entry("PTAU", "脑脊液 pTau181"),
            Map.entry("PTAU/Aβ42", "脑脊液 pTau181/Aβ42 比值")
    );

    private static final Map<String, String> CATEGORY_NAMES = Map.ofEntries(
            Map.entry("Cortical thickness", "皮层厚度"),
            Map.entry("White matter hyperintensity", "脑白质高信号"),
            Map.entry("Relative gray matter volume", "灰质相对体积"),
            Map.entry("Relative white matter volume", "白质相对体积"),
            Map.entry("Relative CSF volume", "脑脊液相对体积"),
            Map.entry("Total surface area", "皮层厚度"),
            Map.entry("CSF p-tau181", "脑脊液 pTau181"),
            Map.entry("CSF p-tau181/Aβ42", "脑脊液 pTau181/Aβ42 比值"),
            Map.entry("Gray matter by ROIs", "ROI 灰质体积"),
            Map.entry("White matter by ROIs", "ROI 白质体积")
    );

    private static final Map<String, String> ROI_NAMES = Map.ofEntries(
            Map.entry("SupFroG", "额上回"), Map.entry("MidFroG", "额中回"),
            Map.entry("InfFroG", "额下回"), Map.entry("PrcG", "中央前回"),
            Map.entry("MidOrbG", "眶额中回"), Map.entry("LatOrbG", "眶额外侧回"),
            Map.entry("RecG", "直回"), Map.entry("PoCG", "中央后回"),
            Map.entry("SupParG", "顶上回"), Map.entry("SupMarG", "缘上回"),
            Map.entry("AngG", "角回"), Map.entry("PCu", "楔前叶"),
            Map.entry("SupOccG", "枕上回"), Map.entry("MidOccG", "枕中回"),
            Map.entry("InfOccG", "枕下回"), Map.entry("Cun", "楔叶"),
            Map.entry("SupTemG", "颞上回"), Map.entry("MidTemG", "颞中回"),
            Map.entry("InfTemG", "颞下回"), Map.entry("ParHipG", "海马旁回"),
            Map.entry("LinG", "舌回"), Map.entry("FusG", "梭状回"),
            Map.entry("Ins", "岛叶"), Map.entry("CinG", "扣带回"),
            Map.entry("Cau", "尾状核"), Map.entry("Put", "壳核"),
            Map.entry("Hip", "海马"), Map.entry("CBeL", "小脑"),
            Map.entry("Bst", "脑干")
    );

    private static final Map<String, String> FEATURE_HINTS = Map.ofEntries(
            Map.entry("vol_rel_WMH", "反映脑白质高信号负荷，可能与脑小血管病、血管性损伤及认知下降相关，但缺乏疾病特异性。"),
            Map.entry("surf_TSA", "本项目将该字段定义为皮层厚度；整体降低可与皮层变薄相关，仍需结合区域分布与参考人群。"),
            Map.entry("vol_rel_csf", "相对脑脊液空间增加可能伴随脑组织体积减少，单项不能确认萎缩。"),
            Map.entry("vol_rel_gm", "反映宏观灰质体积水平，变化的意义取决于受累分布与参考人群。"),
            Map.entry("vol_rel_wm", "反映宏观白质体积，不能直接推断纤维束完整性或白质微结构。"),
            Map.entry("dist_thickness_1", "描述全部有效皮层采样点厚度分布的总体中心；没有参考人群时不根据绝对值判断异常。"),
            Map.entry("dist_thickness_2", "描述全局皮层厚度分布宽度和不均一程度；较大表示更分散，不等于萎缩更严重。"),
            Map.entry("ptau_csf", "脑脊液苏氨酸181位点磷酸化 tau，可支持对 AD 相关 tau 病理的判断，需结合检测平台和参考范围。"),
            Map.entry("ptau/ab42_csf", "综合反映 tau 与淀粉样蛋白相关变化，需结合检测平台、参考范围及其他生物标志物。"),
            Map.entry("PTAU", "脑脊液苏氨酸181位点磷酸化 tau，可支持对 AD 相关 tau 病理的判断，需结合检测平台和参考范围。"),
            Map.entry("PTAU/Aβ42", "综合反映 tau 与淀粉样蛋白相关变化，需结合检测平台、参考范围及其他生物标志物。")
    );

    private AiDoctorFeatureDictionary() {
    }

    static String featureDisplayName(String key) {
        String known = FEATURE_NAMES.get(key);
        if (known != null) {
            return known;
        }
        String clusterName = clusterDisplayName(key);
        if (clusterName != null) {
            return clusterName;
        }
        String roiName = roiFeatureDisplayName(key);
        return roiName == null ? key : roiName;
    }

    static String featureHint(String key) {
        String known = FEATURE_HINTS.get(key);
        if (known != null) {
            return known;
        }
        String clusterHint = clusterHint(key);
        if (clusterHint != null) {
            return clusterHint;
        }
        return roiFeatureHint(key);
    }

    static String categoryDisplayName(String value) {
        return CATEGORY_NAMES.getOrDefault(value, value);
    }

    static String categoryHint(String value) {
        return switch (value) {
            case "Cortical thickness" -> "汇总皮层厚度相关特征对当前分类的整体归因，不提供具体脑区定位。";
            case "White matter hyperintensity" -> "汇总脑白质高信号相关特征的归因，可能涉及血管性损伤，但缺乏 AD 特异性。";
            case "Relative gray matter volume" -> "汇总全局灰质相对体积的归因，属于宏观结构指标。";
            case "Relative white matter volume" -> "汇总全局白质相对体积的归因，不能直接推断白质微结构。";
            case "Relative CSF volume" -> "汇总脑脊液相对体积的归因，可能与脑组织体积变化相关。";
            case "Total surface area" -> "本项目将 surf_TSA 定义为皮层厚度，该项按皮层厚度解释。";
            case "CSF p-tau181", "CSF p-tau181/Aβ42" -> "属于 AD 相关脑脊液生物标志物，解释需结合检测平台和参考范围。";
            case "Gray matter by ROIs" -> "汇总 LPBA40 脑区灰质体积归因，具体意义取决于主要受累脑区。";
            case "White matter by ROIs" -> "汇总 LPBA40 脑区白质体积归因，不能直接推断纤维连接或微结构。";
            default -> "该项为当前页面展示的全脑类别归因，应结合方向和具体成员理解。";
        };
    }

    static String roiHint(String name, Object tissueValue) {
        String tissue = String.valueOf(tissueValue == null ? "" : tissueValue);
        String prefix = "white_matter".equals(tissue)
                ? "反映该区域宏观白质体积，不能直接推断纤维束完整性。"
                : "反映该区域宏观灰质体积。";
        return prefix + networkHint(name);
    }

    static String clusterHintForRois(String roiNames) {
        if (roiNames == null || roiNames.isBlank()) {
            return "体素簇归因汇总一组显著节点的影响；聚类预测和自信只描述该簇的相似性分析结果。";
        }
        return "该体素簇主要涉及“" + roiNames + "”。" + networkHint(roiNames)
                + "体素簇归因不能等同于影像上已确认的局灶病变。";
    }

    private static String clusterDisplayName(String key) {
        ClusterField field = parseClusterField(key);
        if (field == null) {
            return null;
        }
        String group = field.outer ? (field.group == 1 ? "低厚度尾部" : "高厚度尾部")
                : switch (field.group) {
                    case 1 -> "主分布低厚度带";
                    case 2 -> "主分布中厚度带";
                    default -> "主分布高厚度带";
                };
        String metric = switch (field.metric) {
            case 1 -> "平均厚度";
            case 2 -> "组内标准差";
            default -> field.outer ? "尾部内部条件占比" : "主分布条件占比";
        };
        return group + metric;
    }

    private static String clusterHint(String key) {
        ClusterField field = parseClusterField(key);
        if (field == null) {
            return null;
        }
        if (field.outer) {
            return switch (field.metric) {
                case 1 -> "描述皮层厚度主分布之外相应尾部的中心位置；低尾不等于已确认萎缩，高尾不等于保护性区域。";
                case 2 -> "描述相应厚度尾部内部的分散程度，可能同时受到真实结构差异和分割、表面重建质量影响。";
                default -> "仅表示低、高两个尾部之间归一化后的条件占比，不是该尾部占全部皮层采样点的比例，不能据此判断全皮层异常负荷。";
            };
        }
        String band = switch (field.group) {
            case 1 -> "相对较薄";
            case 2 -> "中间";
            default -> "相对较厚";
        };
        return switch (field.metric) {
            case 1 -> "描述皮层厚度主分布中" + band + "厚度带的中心位置；低中高仅是当前分布内部的相对排序。";
            case 2 -> "描述该厚度带内部的分散程度，不代表疾病严重度。";
            default -> "表示该厚度带在皮层厚度主分布中的条件占比；分布组成变化不等于萎缩面积或疾病分级。";
        };
    }

    private static ClusterField parseClusterField(String key) {
        String innerPrefix = "dist_thickness_kmeans_inner3_";
        String outerPrefix = "dist_thickness_kmeans_outer2_";
        boolean outer;
        String suffix;
        if (key.startsWith(innerPrefix)) {
            outer = false;
            suffix = key.substring(innerPrefix.length());
        } else if (key.startsWith(outerPrefix)) {
            outer = true;
            suffix = key.substring(outerPrefix.length());
        } else {
            return null;
        }
        try {
            int index = Integer.parseInt(suffix);
            int maximum = outer ? 6 : 9;
            if (index < 1 || index > maximum) {
                return null;
            }
            return new ClusterField(outer, (index - 1) / 3 + 1, (index - 1) % 3 + 1);
        } catch (NumberFormatException exception) {
            return null;
        }
    }

    private static String roiFeatureDisplayName(String key) {
        if (key == null || key.length() < 6) {
            return null;
        }
        String tissue;
        if (key.startsWith("Vgm")) {
            tissue = "灰质体积";
        } else if (key.startsWith("Vwm")) {
            tissue = "白质体积";
        } else {
            return null;
        }
        char sideCode = Character.toLowerCase(key.charAt(3));
        String side = switch (sideCode) {
            case 'l' -> "左侧";
            case 'r' -> "右侧";
            case 'b' -> "双侧";
            default -> "";
        };
        String regionCode = key.substring(4);
        String region = ROI_NAMES.get(regionCode);
        return region == null ? null : side + region + tissue;
    }

    private static String roiFeatureHint(String key) {
        String display = roiFeatureDisplayName(key);
        if (display == null) {
            return "平台未提供该特征的固定医学释义，应根据显示名称、数值和归因方向谨慎解释。";
        }
        boolean whiteMatter = key.startsWith("Vwm");
        String prefix = whiteMatter
                ? "反映相应 LPBA40 区域的宏观白质体积，不能直接推断纤维束完整性。"
                : "反映相应 LPBA40 区域的宏观灰质体积。";
        return prefix + networkHint(display);
    }

    private static String networkHint(String value) {
        String text = String.valueOf(value == null ? "" : value).toLowerCase(Locale.ROOT);
        Map<String, String> hints = new LinkedHashMap<>();
        hints.put("海马", "海马及海马旁区域与记忆编码和提取密切相关，但单项归因不能确认 AD 病理。");
        hints.put("颞", "颞叶与记忆、语言和语义加工相关。");
        hints.put("楔前", "楔前叶参与默认模式网络、记忆和信息整合。");
        hints.put("角回", "角回参与语义、记忆网络及多模态信息整合。");
        hints.put("顶", "顶叶参与注意、视空间和信息整合。");
        hints.put("额", "额叶与执行功能、注意控制和行为调节相关。");
        hints.put("扣带", "扣带回参与认知控制、情绪和默认模式网络。");
        hints.put("岛", "岛叶参与显著性网络、内感受和认知控制。");
        hints.put("枕", "枕叶主要参与视觉加工，通常缺乏 AD 特异性。");
        hints.put("楔叶", "楔叶主要参与视觉加工，通常缺乏 AD 特异性。");
        hints.put("舌回", "舌回参与视觉加工及视觉记忆。");
        hints.put("梭状", "梭状回参与高级视觉识别和语义加工。");
        hints.put("尾状", "尾状核参与皮层—纹状体环路、执行和运动调节。");
        hints.put("壳核", "壳核参与皮层—纹状体环路和运动调节。");
        hints.put("小脑", "小脑参与运动及部分认知环路，但不能直接视为典型 AD 核心标志。");
        hints.put("脑干", "脑干指标缺乏 AD 特异性，需谨慎结合整体结果解释。");
        hints.put("hip", "海马及海马旁区域与记忆编码和提取密切相关，但单项归因不能确认 AD 病理。");
        hints.put("temporal", "颞叶与记忆、语言和语义加工相关。");
        hints.put("precune", "楔前叶参与默认模式网络、记忆和信息整合。");
        hints.put("frontal", "额叶与执行功能、注意控制和行为调节相关。");
        for (Map.Entry<String, String> entry : hints.entrySet()) {
            if (text.contains(entry.getKey().toLowerCase(Locale.ROOT))) {
                return entry.getValue();
            }
        }
        return "该脑区功能具有网络性和非特异性，不能根据单项归因确认症状或诊断。";
    }

    private record ClusterField(boolean outer, int group, int metric) {
    }
}
