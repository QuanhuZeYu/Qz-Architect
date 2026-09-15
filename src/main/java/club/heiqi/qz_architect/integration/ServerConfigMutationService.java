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
import club.heiqi.config.schema.IntegerCodec;
import club.heiqi.qz_architect.server.ServerBlueprintLimitRegistry;

/**
 * 服务端指令对 YAML 权威的受限事务修改入口。
 *
 * <p>白名单 = {@link QzArchitectConfigSchema#paths()} 的 12 个 {@code server.*} 键，且只接受 INTEGER：
 * YAML 里这 12 个键是十进制整数，而指令参数永远是文本，因此指令侧用 UILib 的 {@link IntegerCodec#parse}
 * 把文本读成 {@link Long}——小数、科学计数法、进制前缀、超出 64 位域一律判读失败，不会静默取整；
 * 判读失败与超出 {@link QzArchitectConfigSchema#rangeOfPath(String)} 整数域都有明确中文回执，
 * 不静默失败。写入走 UILib 的 {@code openDraft → setDraft → save} 事务；事务成功后调
 * {@link ServerPlacementConfig#reload()} 刷新运行态 static 快照，新值立即生效。</p>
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

    /** 指令文本先按十进制整数解析并经 {@link QzArchitectConfigSchema.Range} 校验，再以 {@link Long} 提交 UILib draft/save 事务；成功后立即刷新运行态快照。 */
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
                path + "：" + IntegerCodec.textOf(previous) + " → " + IntegerCodec.textOf(current),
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
        if (field.type() != FieldType.INTEGER) {
            return "该键不是 INTEGER 类型（整数计数），已拒绝写入：" + path;
        }
        return null;
    }

    /**
     * 指令参数文本 → {@link Long}：只收 64 位十进制整数，且落在
     * {@link QzArchitectConfigSchema#rangeOfPath(String)} 内。
     *
     * <p>形态判定交给 UILib 的 {@link IntegerCodec#parse}——字段类型既已是 INTEGER，「什么算十进制整数」
     * 就该只有 UILib 一个判读点：小数、科学计数法、进制前缀、超出 64 位域都返回 {@code null}。
     * 本仓旧实现自己逐字符判形态、再单独兜一次 long 溢出，那两段判据已随类型切换删除。
     * 带符号的负值形态合格，交给 {@link QzArchitectConfigSchema.Range#contains(long)} 按「越界」拒绝，
     * 回执才能说明是超出下限而不是格式写错。</p>
     */
    private static ParseResult parseDecimalInteger(FieldSpec field, String rawValue) {
        if (rawValue == null || rawValue.trim().isEmpty()) {
            return ParseResult.failure("值不能为空");
        }
        QzArchitectConfigSchema.Range range = QzArchitectConfigSchema.rangeOfPath(field.path());
        if (range == null) {
            return ParseResult.failure("schema 未声明该键的整数取值域：" + field.path());
        }
        Long parsed = IntegerCodec.parse(rawValue);
        if (parsed == null) {
            return ParseResult.failure("该键只接受 64 位十进制整数（不接受小数点、科学计数法、进制前缀，"
                    + "也不接受超出 64 位整数域的值）：" + rawValue);
        }
        if (!range.contains(parsed.longValue())) {
            return ParseResult.failure(field.path() + " 的数值 " + parsed + " 超出允许范围 ["
                    + range.min() + ", " + range.max() + "]");
        }
        return ParseResult.success(parsed);
    }

    private static String describe(SaveOutcome outcome) {
        if (outcome.validation() != null) {
            ValidationResult validation = outcome.validation();
            return "保存 " + outcome.status() + "：" + validation.errors();
        }
        return "保存 " + outcome.status() + "：" + outcome.errorMessage();
    }

    /** 读值展示：回显整数形态（{@link IntegerCodec#textOf}，与手改 YAML 时的写法一致）；越界或非整数值明确标注运行态回落内置默认。 */
    private static String formatValue(String path, Object value) {
        String text = IntegerCodec.textOf(value);
        return isEffective(path, value)
                ? path + " = " + text
                : path + " = " + text + "（非法值，运行态回落内置默认）";
    }

    /** 值能解释为整数且落在该键取值域内时为 true。 */
    private static boolean isEffective(String path, Object value) {
        QzArchitectConfigSchema.Range range = QzArchitectConfigSchema.rangeOfPath(path);
        Long parsed = value instanceof Long ? (Long) value : null;
        return range != null && parsed != null && range.contains(parsed.longValue());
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
