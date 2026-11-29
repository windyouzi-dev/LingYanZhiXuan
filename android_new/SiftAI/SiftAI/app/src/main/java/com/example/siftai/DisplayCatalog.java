package com.example.siftai;

import java.util.Locale;

/** 集中维护识别标签在首页、分类页、说明页和明细页中的统一称呼。 */
public final class DisplayCatalog {

    public enum Category {
        SCREW,
        NUT,
        PLASTIC,
        UNKNOWN
    }

    private DisplayCatalog() {
    }

    /** 将协议标签转换为用户看到的名称，兼容合格与 _x 不合格两种写法。 */
    public static String friendlyLabel(String rawLabel) {
        String label = normalize(rawLabel);
        switch (label) {
            case "M8_m": return "M8 螺丝";
            case "M10_m": return "M10 螺丝";
            case "M8_f": return "M8 螺母";
            case "M10_f": return "M10 螺母";
            case "P_R": return "红色注塑件";
            case "P_B": return "蓝色注塑件";
            case "P_Y": return "黄色注塑件";
            case "UNKNOWN": return "未知类别";
            default: return label.isEmpty() ? "未知类别" : label;
        }
    }

    /** 返回去掉不合格后缀后的协议基础标签，用于跨 14 类聚合。 */
    public static String normalize(String rawLabel) {
        if (rawLabel == null) return "UNKNOWN";
        String label = rawLabel.trim();
        if (label.isEmpty()) return "UNKNOWN";
        if (label.endsWith("_x")) label = label.substring(0, label.length() - 2);

        // 空标签、占位符和 "Unknown" 都归入未知类别，避免界面出现英文占位。
        if (label.isEmpty() || "-".equals(label) || "UNKNOWN".equalsIgnoreCase(label)) {
            return "UNKNOWN";
        }

        // 兼容模型原始类名，避免旧历史记录被归入未知类别。
        switch (label) {
            case "M8_fx": return "M8_f";
            case "M10_fx": return "M10_f";
            case "M8_mx": return "M8_m";
            case "M10_mx": return "M10_m";
            case "P_Rx": return "P_R";
            case "P_Bx": return "P_B";
            case "P_Yx": return "P_Y";
            case "pu_m8": return "M8_f";
            case "pu_m10": return "M10_f";
            case "pu_m_m8": return "M8_m";
            case "pu_m_m10": return "M10_m";
            case "g_red": return "P_R";
            case "g_blue": return "P_B";
            case "g_yellow": return "P_Y";
            default: return label;
        }
    }

    public static Category categoryOf(String rawLabel) {
        String label = normalize(rawLabel);
        if (label.equals("M8_m") || label.equals("M10_m")) return Category.SCREW;
        if (label.equals("M8_f") || label.equals("M10_f")) return Category.NUT;
        if (label.startsWith("P_")) return Category.PLASTIC;
        return Category.UNKNOWN;
    }

    /** 生成分类说明页正文，顺序与 14 类模型标签保持一致。 */
    public static String descriptionText() {
        StringBuilder text = new StringBuilder();
        text.append("【螺母类】\n");
        appendLabel(text, "M8_f", "M8 螺母", "推杆 1");
        appendLabel(text, "M10_f", "M10 螺母", "推杆 2");

        text.append("\n【螺丝类】\n");
        appendLabel(text, "M8_m", "M8 螺丝", "推杆 1");
        appendLabel(text, "M10_m", "M10 螺丝", "推杆 2");

        text.append("\n【注塑件类】\n");
        appendLabel(text, "P_R", "红色注塑件", "推杆 1");
        appendLabel(text, "P_B", "蓝色注塑件", "推杆 2");
        appendLabel(text, "P_Y", "黄色注塑件", "直行不动作");

        text.append("\n【标识规则】\n");
        text.append("  结尾 _x：该件尺寸不合格；无 _x：尺寸合格。\n");
        text.append("  OK / NG：识别结果中的合格判定。\n");
        text.append("  同一基础标签的合格与不合格件都会计入该分类总数。");
        return text.toString();
    }

    private static void appendLabel(StringBuilder text, String code, String name, String route) {
        text.append(String.format(Locale.CHINA,
                "  %-6s  %s（合格） / %s_x（不合格） · %s\n",
                code, name, code, route));
    }
}
