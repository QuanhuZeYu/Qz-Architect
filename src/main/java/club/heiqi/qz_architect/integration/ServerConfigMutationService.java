package club.heiqi.qz_architect.integration;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import club.heiqi.qz_architect.server.ServerBlueprintLimitRegistry;
import club.heiqi.uilib.ui.config.ConfigDocument;
import club.heiqi.uilib.ui.config.ConfigKey;

/**
 * 权限等级 4 的原版指令调用此限额修改入口；权限判定仍归原有命令边界。
 * 解析/范围校验 → 文档候选 → 原子写盘 → 文档发布 → 运行态刷新，落盘失败不得推进运行态。
 */
public final class ServerConfigMutationService {
    private static final Set<String> WRITABLE_PATHS = Collections.unmodifiableSet(
        new LinkedHashSet<String>(QzArchitectConfigSchema.paths()));
    private static final String KEY_COUNT = Integer.toString(WRITABLE_PATHS.size());

    private ServerConfigMutationService() {}

    public static ServerConfigMutationService fromBootstrap() {
        if (QzArchitectConfigBootstrap.document() == null) {
            throw new IllegalStateException("服务端配置尚未初始化");
        }
        return new ServerConfigMutationService();
    }

    public Result list(String prefix) {
        String filter = prefix == null ? "" : prefix;
        ConfigDocument document = QzArchitectConfigBootstrap.document();
        List<String> lines = new ArrayList<String>();
        for (String path : WRITABLE_PATHS) {
            if (path.startsWith(filter)) {
                lines.add(formatValue(document, path));
            }
        }
        if (lines.isEmpty()) {
            lines.add("没有匹配 \"" + filter + "\" 的键，可用 /qz_architect config list 查看全部 " + KEY_COUNT + " 键");
        }
        return Result.success(lines);
    }

    public Result get(String path) {
        String error = validatePath(path);
        if (error != null) {
            return Result.failure(error);
        }
        return Result.success(Collections.singletonList(formatValue(QzArchitectConfigBootstrap.document(), path)));
    }

    /** 指令只接受十进制 long 文本；指数/小数形态仅在 YAML 读取中按精确数值合同处理。 */
    public Result set(String path, String rawValue) {
        String error = validatePath(path);
        if (error != null) {
            return Result.failure(error);
        }
        if (rawValue == null || rawValue.trim().isEmpty()) {
            return Result.failure("值不能为空");
        }
        Long value;
        try {
            String text = rawValue.trim();
            if (!text.matches("[+-]?[0-9]+")) {
                throw new NumberFormatException("需要十进制整数");
            }
            value = Long.valueOf(text);
        } catch (NumberFormatException failure) {
            return Result.failure("该键只接受 64 位十进制整数（不接受小数点、科学计数法、进制前缀，"
                + "也不接受超出 64 位整数域的值）：" + rawValue);
        }
        QzArchitectConfigSchema.Range range = QzArchitectConfigSchema.rangeOfPath(path);
        if (!range.contains(value.longValue())) {
            return Result.failure(path + " 的数值 " + value + " 超出允许范围 ["
                + range.min() + ", " + range.max() + "]");
        }
        ConfigKey<Long> key = QzArchitectConfigSchema.keyOfPath(path);
        ConfigDocument previous = QzArchitectConfigBootstrap.document();
        ConfigDocument committed;
        try {
            committed = QzArchitectConfigBootstrap.commit(previous,
                Collections.<ConfigKey<?>, Object>singletonMap(key, value));
        } catch (IOException | RuntimeException failure) {
            return Result.failure("保存失败：" + message(failure));
        }
        // 运行态刷新异常不能伪装成保存失败或已生效；保留原调用链的上抛语义。
        applyToRuntime();
        return Result.success(Arrays.asList(
            path + "：" + previous.get(key) + " → " + committed.get(key),
            "已写入 config/" + QzArchitectConfigBootstrap.YAML_FILE_NAME + " 并立即生效"));
    }

    public Result reload() {
        try {
            QzArchitectConfigBootstrap.reload();
        } catch (IOException | RuntimeException failure) {
            return Result.failure("重载失败：" + message(failure));
        }
        applyToRuntime();
        return Result.success(Arrays.asList(
            "已从 config/" + QzArchitectConfigBootstrap.YAML_FILE_NAME + " 重载全部限额并刷新运行态",
            KEY_COUNT + " 个键全部立即生效（无重启耦合键；在线玩家的每玩家生效值已尽力重夹）"));
    }

    private static void applyToRuntime() {
        ServerPlacementConfig.reload();
        ServerBlueprintLimitRegistry.getInstance().revalidateOnline();
    }

    private static String validatePath(String path) {
        if (path == null || !WRITABLE_PATHS.contains(path)) {
            return "不是可写的服务端限额键：" + path + "，可用 /qz_architect config list 查看全部 " + KEY_COUNT + " 键";
        }
        return null;
    }

    private static String formatValue(ConfigDocument document, String path) {
        ConfigKey<Long> key = QzArchitectConfigSchema.keyOfPath(path);
        Long value = document == null ? null : document.get(key);
        QzArchitectConfigSchema.Range range = QzArchitectConfigSchema.rangeOfPath(path);
        boolean effective = value != null && range.contains(value.longValue());
        return path + " = " + value + (effective ? "" : "（非法值，运行态回落内置默认）");
    }

    private static String message(Throwable error) {
        String value = error.getMessage();
        return value == null || value.isEmpty() ? error.getClass().getSimpleName() : value;
    }

    /** 命令层可直接呈现的不可变操作结果。 */
    public static final class Result {
        private final boolean success;
        private final List<String> lines;

        private Result(boolean success, List<String> lines) {
            this.success = success;
            this.lines = Collections.unmodifiableList(new ArrayList<String>(lines));
        }

        /** @return 成功时 true */
        public boolean isSuccess() {
            return success;
        }

        /** @return 面向命令发送者的输出行 */
        public List<String> lines() {
            return lines;
        }

        private static Result success(List<String> lines) {
            return new Result(true, lines);
        }

        private static Result failure(String message) {
            return new Result(false, Collections.singletonList(message));
        }

        /** 命令语法失败工厂，避免命令层伪造提交结果。 */
        public static Result commandFailure(String message) {
            return failure(message);
        }
    }
}
