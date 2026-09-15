package club.heiqi.qz_architect.integration;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import club.heiqi.config.ConfigException;
import club.heiqi.config.runtime.ConfigManager;
import club.heiqi.config.runtime.DraftBuffer;
import club.heiqi.config.runtime.SaveOutcome;
import club.heiqi.config.runtime.ValidationResult;
import club.heiqi.config.schema.FieldSpec;
import club.heiqi.config.schema.FieldType;
import club.heiqi.qz_architect.server.ServerBlueprintLimitRegistry;

/**
 * 服务端指令对 YAML 权威的受限事务修改入口。
 *
 * <p>白名单 = {@link QzArchitectConfigSchema#paths()} 的 12 个 {@code server.*} 键，且只接受 NUMBER：
 * YAML 里这 12 个键是数值（落盘为 double 形态），而指令参数永远是文本，因此指令侧只收十进制整数
 * ——非整数形态（小数点、科学计数法、进制前缀）、超出 long 域、超出
 * {@link QzArchitectConfigSchema#rangeOfPath(String)} 整数域都有明确中文回执，不静默失败、
 * 也不让 UILib 的 {@code Double.parseDouble} 把 {@code 16.5} 之类静默取整。写入走 UILib 的
 * {@code openDraft → setDraft → save} 事务；事务成功后调 {@link ServerPlacementConfig#reload()}
 * 刷新运行态 static 快照，新值立即生效。</p>
 */
public final class ServerConfigMutationService {

    private static final Set<String> WRITABLE_PATHS = Collections.unmodifiableSet(
            new LinkedHashSet<String>(QzArchitectConfigSchema.paths()));

    /**
     * 运行期改动不会作用于已构造实例的键。
     *
     * <p>{@code MinecraftTileEntityDataAdapter} 的无参构造在实例创建时把这两个值固化成字段，
     * 而 {@code ServerBlueprintPlacementManager} 持有的是类加载期构造的共享实例（设计稿把
     * 「每 job 新建带参适配器」列为独立的快照化改造步骤，尚未落地）。刷新 static 快照不足以让
     * 它们生效，因此回执必须说明需要重启——运维看回执做决策，回执说生效就必须真生效。</p>
     */
    private static final Set<String> RESTART_COUPLED_PATHS = Collections.unmodifiableSet(
            new LinkedHashSet<String>(Arrays.asList(
                    QzArchitectConfigSchema.path(QzArchitectConfigSchema.MAX_NBT_DEPTH),
                    QzArchitectConfigSchema.path(
                            QzArchitectConfigSchema.MAX_DECOMPRESSED_TILE_ENTITY_PAYLOAD_BYTES))));

    private final ConfigManager manager;

    /** @param manager 已启动且由 QzArchitectConfigBootstrap 持有的 Authority manager */
    public ServerConfigMutationService(ConfigManager manager) {
        if (manager == null) {
            throw new IllegalArgumentException("manager must not be null");
        }
        this.manager = manager;
    }

    /** @return 当前 QzArchitectConfigBootstrap manager 对应的生产服务 */
    public static ServerConfigMutationService fromBootstrap() {
        ConfigManager manager = QzArchitectConfigBootstrap.manager();
        if (manager == null) {
            throw new IllegalStateException("QzArchitectConfigBootstrap.manager() is null");
        }
        return new ServerConfigMutationService(manager);
    }

    /** 列出 12 个 server 键当前值，可按完整 path 前缀过滤。 */
    public Result list(String prefix) {
        String filter = prefix == null ? "" : prefix;
        List<String> lines = new ArrayList<String>();
        for (String path : WRITABLE_PATHS) {
            if (path.startsWith(filter)) {
                lines.add(formatValue(path, manager.authority().get(path)));
            }
        }
        if (lines.isEmpty()) {
            lines.add("没有匹配 \"" + filter + "\" 的键，可用 /qz_architect config list 查看全部 12 键");
        }
        return Result.success(lines);
    }

    /** 读取白名单字段。 */
    public Result get(String path) {
        String error = validatePath(path);
        if (error != null) {
            return Result.failure(error);
        }
        return Result.success(Collections.singletonList(formatValue(path, manager.authority().get(path))));
    }

    /** 指令文本先按十进制整数解析并经 {@link QzArchitectConfigSchema.Range} 校验，再以 NUMBER 值提交 UILib draft/save 事务；成功后立即刷新运行态快照。 */
    public Result set(String path, String rawValue) {
        String error = validatePath(path);
        if (error != null) {
            return Result.failure(error);
        }
        FieldSpec field = manager.schema().field(path);
        ParseResult parsed = parseDecimalInteger(field, rawValue);
        if (!parsed.success) {
            return Result.failure(parsed.error);
        }

        Object previous = manager.authority().get(path);
        DraftBuffer draft = manager.openDraft();
        draft.setDraft(path, parsed.value);
        SaveOutcome outcome = manager.save(draft);
        if (!outcome.isSuccess()) {
            return Result.failure(describe(outcome));
        }
        Object current = manager.authority().get(path);
        applyToRuntime();
        return Result.success(Arrays.asList(
                path + "：" + display(previous) + " → " + display(current),
                RESTART_COUPLED_PATHS.contains(path)
                        ? "已写入 config/" + QzArchitectConfigBootstrap.YAML_FILE_NAME
                                + "；该键作用于已构造的 NBT 校验器，需重启服务端后生效"
                        : "已写入 config/" + QzArchitectConfigBootstrap.YAML_FILE_NAME + " 并立即生效"));
    }

    /** 从磁盘执行 UILib 三阶段 reload；失败时 Authority 与运行态均不推进。 */
    public Result reload() {
        try {
            manager.reloadDraftFromDisk();
        } catch (ConfigException e) {
            return Result.failure("重载失败：" + message(e));
        } catch (RuntimeException e) {
            return Result.failure("重载失败：" + message(e));
        }
        applyToRuntime();
        return Result.success(Arrays.asList(
                "已从 config/" + QzArchitectConfigBootstrap.YAML_FILE_NAME + " 重载全部限额并刷新运行态",
                "注意：" + String.join("、", RESTART_COUPLED_PATHS)
                        + " 作用于已构造的 NBT 校验器，需重启服务端后生效"));
    }

    /**
     * 让新值立即生效：全量重读配置层刷新 {@link ServerPlacementConfig} 的 static 快照，随后对在线玩家
     * 重夹蓝图字节上限（第三条夹取，对齐 Qz-Miner 的 {@code revalidateOnlineAccepted}：只重算运行态并
     * 重新下发，不写任何一侧的配置文件）。
     *
     * <p>set 与 reload 的成功路径共用本入口，因此「上限下调 → 在线生效值立即收紧」不需要额外指令；
     * 失败路径不调用本方法，Authority 与运行态都不推进。</p>
     */
    private static void applyToRuntime() {
        ServerPlacementConfig.reload();
        ServerBlueprintLimitRegistry.getInstance().revalidateOnline();
    }

    private String validatePath(String path) {
        if (path == null || !WRITABLE_PATHS.contains(path)) {
            return "不是可写的服务端限额键：" + path + "，可用 /qz_architect config list 查看全部 12 键";
        }
        FieldSpec field = manager.schema().field(path);
        if (field == null) {
            return "schema 中不存在该键：" + path;
        }
        if (field.type() != FieldType.NUMBER) {
            return "该键不是 NUMBER 类型（整数计数），已拒绝写入：" + path;
        }
        return null;
    }

    /**
     * 指令参数文本 → NUMBER 值：只收十进制整数，且落在
     * {@link QzArchitectConfigSchema#rangeOfPath(String)} 内。
     *
     * <p>字段类型是 NUMBER，但指令参数永远是文本，所以这里必须自己做一次形态判定：
     * 若直接把文本交给 UILib，它按 {@code Double.parseDouble} 收下 {@code 1e7}、{@code 16.5}
     * 而不报格式错，运维写的小数会被静默取整或丢精度。写回草稿的是 {@link Double}，
     * 与 schema 类型和落盘/回读形态一致；非整数形态、超出 long 域、越界各自给出明确中文回执。</p>
     */
    private static ParseResult parseDecimalInteger(FieldSpec field, String rawValue) {
        if (rawValue == null) {
            return ParseResult.failure("值不能为空");
        }
        String text = rawValue.trim();
        if (text.isEmpty()) {
            return ParseResult.failure("值不能为空");
        }
        QzArchitectConfigSchema.Range range = QzArchitectConfigSchema.rangeOfPath(field.path());
        if (range == null) {
            return ParseResult.failure("schema 未声明该键的整数取值域：" + field.path());
        }
        if (!isDecimalInteger(text)) {
            return ParseResult.failure("该键只接受十进制整数（不接受小数点、科学计数法或进制前缀）：" + rawValue);
        }
        Long parsed;
        try {
            parsed = Long.valueOf(text);
        } catch (NumberFormatException e) {
            return ParseResult.failure("数值超出 64 位整数域：" + rawValue);
        }
        if (!range.contains(parsed.longValue())) {
            return ParseResult.failure(field.path() + " 的数值 " + text + " 超出允许范围 ["
                    + range.min() + ", " + range.max() + "]");
        }
        return ParseResult.success(Double.valueOf(parsed.doubleValue()));
    }

    /**
     * 十进制整数字面量形态判定：可选 {@code +} / {@code -} 号 + 至少一位十进制数字（调用前已 trim）。
     *
     * <p>带符号的负值算合格形态，交给 {@link QzArchitectConfigSchema.Range#contains(long)}
     * 按「越界」拒绝，回执才能准确说明是超出下限而不是格式写错。</p>
     */
    private static boolean isDecimalInteger(String text) {
        int start = text.charAt(0) == '+' || text.charAt(0) == '-' ? 1 : 0;
        if (start == text.length()) {
            return false;
        }
        for (int index = start; index < text.length(); index++) {
            char digit = text.charAt(index);
            if (digit < '0' || digit > '9') {
                return false;
            }
        }
        return true;
    }

    private static String describe(SaveOutcome outcome) {
        if (outcome.validation() != null) {
            ValidationResult validation = outcome.validation();
            return "保存 " + outcome.status() + "：" + validation.errors();
        }
        return "保存 " + outcome.status() + "：" + outcome.errorMessage();
    }

    /** 读值展示：回显数值；不能精确解释为合法整数时明确标注运行态回落内置默认。 */
    private static String formatValue(String path, Object value) {
        String text = display(value);
        return isEffective(path, value)
                ? path + " = " + text
                : path + " = " + text + "（非法值，运行态回落内置默认）";
    }

    /** 值能精确解释为整数且落在该键取值域内时为 true。 */
    private static boolean isEffective(String path, Object value) {
        QzArchitectConfigSchema.Range range = QzArchitectConfigSchema.rangeOfPath(path);
        Long parsed = QzArchitectConfigSchema.exactInteger(value);
        return range != null && parsed != null && range.contains(parsed.longValue());
    }

    /**
     * 数值展示：整数计数回显十进制整数形态（{@code 16777216}），而不是 double 的
     * {@code 1.6777216E7}——回执给运维看，写法要跟手改 YAML 时用的一致；非数值按原样回显。
     */
    private static String display(Object value) {
        Long integer = QzArchitectConfigSchema.exactInteger(value);
        if (integer != null) {
            return integer.toString();
        }
        return value == null ? "" : String.valueOf(value).trim();
    }

    private static String message(Throwable error) {
        String value = error.getMessage();
        return value == null || value.isEmpty() ? error.getClass().getSimpleName() : value;
    }

    private static final class ParseResult {
        private final boolean success;
        private final Object value;
        private final String error;

        private ParseResult(boolean success, Object value, String error) {
            this.success = success;
            this.value = value;
            this.error = error;
        }

        private static ParseResult success(Object value) {
            return new ParseResult(true, value, null);
        }

        private static ParseResult failure(String error) {
            return new ParseResult(false, null, error);
        }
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
