package club.heiqi.qz_architect.client.config;

import club.heiqi.qz_architect.client.ClientFeedback;
import club.heiqi.uilib.ui.config.ConfigKey;

/** 配置页即时解析当前语言；typed key 的 comment 是 tooltip 兜底，不再代理旧字段渲染器。 */
public final class QzArchitectConfigLocalization {
    public static final String KEY_PREFIX = "config.qz_architect.";
    public static final String KEY_SUFFIX_TOOLTIP = ".tooltip";
    public static final String KEY_SUFFIX_LABEL = ".label";

    private QzArchitectConfigLocalization() {}

    public static String tooltipKey(String path) {
        return languageKey(path, KEY_SUFFIX_TOOLTIP);
    }

    public static String labelKey(String path) {
        return languageKey(path, KEY_SUFFIX_LABEL);
    }

    public static String label(ConfigKey<?> key) {
        String text = resolveOrNull(labelKey(key.name()));
        return text == null ? leaf(key.name()) : text;
    }

    public static String tooltip(ConfigKey<?> key) {
        String text = resolveOrNull(tooltipKey(key.name()));
        if (text != null) {
            return text;
        }
        return key.comment() == null ? "" : key.comment();
    }

    public static String label(String path) {
        ConfigKey<?> key = QzArchitectClientConfigSchema.keyOfPath(path);
        if (key != null) {
            return label(key);
        }
        String text = resolveOrNull(labelKey(path));
        return text == null ? leaf(path) : text;
    }

    public static String tooltip(String path) {
        ConfigKey<?> key = QzArchitectClientConfigSchema.keyOfPath(path);
        if (key != null) {
            return tooltip(key);
        }
        String text = resolveOrNull(tooltipKey(path));
        return text == null ? "" : text;
    }

    private static String languageKey(String path, String suffix) {
        return KEY_PREFIX + leaf(path) + suffix;
    }

    private static String leaf(String path) {
        if (path == null) {
            throw new IllegalArgumentException("path must not be null");
        }
        return path.substring(path.lastIndexOf('.') + 1);
    }

    private static String resolveOrNull(String key) {
        String text = ClientFeedback.describe(key);
        return text == null || text.isEmpty() || key.equals(text) ? null : text;
    }
}
