package club.heiqi.qz_architect.client.config;

import java.io.File;
import java.io.IOException;

import club.heiqi.config.ConfigChangeEvent;
import club.heiqi.config.ConfigChangeListener;
import club.heiqi.config.ConfigException;
import club.heiqi.config.runtime.ConfigManager;
import club.heiqi.config.runtime.DraftBuffer;
import club.heiqi.config.runtime.SaveOutcome;
import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.blueprint.transfer.ShardRetryPolicy;
import club.heiqi.qz_architect.integration.ConfigDiskRepair;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;

/**
 * Qz-Architect 客户端偏好的运行时权威（客户端专属，零 MC / LWJGL / UILib UI 依赖）。
 *
 * <h3>落点：独立文件，不与服务端限额同文件</h3>
 * <p>真源是客户端 config 目录下的 {@value #YAML_FILE_NAME}，由 {@code ClientProxy.preInit} 经 Forge 的
 * {@code event.getModConfigurationDirectory()} 传入。与服务端限额文件 {@code qz_architect.yaml} 分开的理由
 * 是保存域而不是整洁度：UILib 配置页的一次保存会把整份草稿写回<b>本 manager 的那一个文件</b>，若 client 与
 * server 同文件，客户端界面上的一次「保存」就会重写 18 项服务端配置（既有契约里限额的写入口只有指令
 * {@code /qz_architect config}），联机客户端还会把本地那份对服务器无效的副本呈现成可编辑的限额；单机时
 * 集成服务端与客户端共用同一个 config 目录，分开存储同样让两侧的权威互不触碰。服务端读取语义、文件形态与
 * 18 键行为因此完全不受本次新增影响。</p>
 *
 * <h3>读值语义（与服务端 18 键同口径）</h3>
 * <p>取值范围真源是 {@link QzArchitectClientConfigSchema}：读不到、不是 INTEGER 的 {@link Long}、越界一律
 * <b>逐键</b>回落内置默认并留 WARN，不牵连同一文件里的其它键，也不把「读不到」当成 0 / false。
 * 磁盘上的非整数值（小数 / 超出 64 位域）在加载期就被 UILib 的 INTEGER 严格读挡下，不会以非法形态进入
 * Authority；那种文件的去向见 {@link QzArchitectClientConfigSchema}。</p>
 *
 * <h3>变更通道（配置 → 信号 → 面板）</h3>
 * <p>布尔偏好、步长默认值与蓝图大小上限的运行时载体是本类的 volatile 快照（{@link #showCaptureHud()} /
 * {@link #showToasts()} / {@link #welcomeShown()} / {@link #moveStepDefault()} / {@link #maxBlueprintBytes()}），
 * {@link #preferenceRevision()} 是给响应式消费方的<b>失效通道</b>：配置页保存 / 磁盘重载成功后由
 * {@link ConfigChangeListener} 同步刷新快照并推进该信号，HUD 由此重派生，既不逐帧轮询、也不在静态快照上
 * 留死值。信号只表达「变过」，不承载值——值仍以快照为准，避免调度器尚未 flush 时读到旧值。</p>
 *
 * <h3>坏文件恢复链（客户端不因偏好文件中断启动）</h3>
 * <p>加载失败先试逐键修复（{@link ConfigDiskRepair#repairInvalidIntegers}）：只有 INTEGER 键被写成
 * 小数 / 超出 64 位域 / 错型时，只把这些键换成默认值、同文件其它键原样保留（改前备份原文件）。
 * 语法错误、section 形态错等修不了的情形才走整份重建：把坏文件就地改名为
 * {@code qz_architect_client.yaml.broken-<yyyyMMdd-HHmmss>}（重名追加序号），再用默认值重建一份可读 YAML，
 * 日志给出失败原因与备份绝对路径。恢复链自身失败时只记 ERROR 并让本次运行<b>全部走内置默认</b>：偏好只是
 * UI 行为开关，不该像服务端限额那样中断启动；此时配置页会明确报告权威不可用。</p>
 */
public final class QzArchitectClientConfig {

    /** 客户端 config 目录下的唯一偏好文件名。 */
    public static final String YAML_FILE_NAME = "qz_architect_client.yaml";

    private static volatile ConfigManager manager;
    private static volatile File yamlFile;

    private static volatile boolean followPlacementCamera = true;
    private static volatile int blueprintOutlineWidth = QzArchitectClientConfigSchema.DEFAULT_OUTLINE_WIDTH;
    private static volatile float blueprintHologramOpacity = QzArchitectClientConfigSchema.DEFAULT_HOLOGRAM_OPACITY / 100.0F;
    private static volatile boolean showCaptureHud = QzArchitectClientConfigSchema.DEFAULT_SHOW_CAPTURE_HUD;
    private static volatile boolean showToasts = QzArchitectClientConfigSchema.DEFAULT_SHOW_TOASTS;
    private static volatile boolean welcomeShown = QzArchitectClientConfigSchema.DEFAULT_WELCOME_SHOWN;
    private static volatile int maxBlueprintBytes = QzArchitectClientConfigSchema.DEFAULT_MAX_BLUEPRINT_BYTES;

    /** 偏好变更信号（失效通道，不承载值）；见类注释「变更通道」。 */
    private static final Signal<Integer> REVISION = Signal.create(Integer.valueOf(0));

    /** 变更世代计数，仅用于日志与排查「信号晚到 / 丢失」。 */
    private static volatile int revision;

    /** 保存 / 重载成功后的回灌：只刷新快照并推进变更信号，不做任何界面重建。 */
    private static final ConfigChangeListener CHANGE_LISTENER = new ConfigChangeListener() {

        @Override
        public void onConfigChanged(ConfigChangeEvent event) {
            ConfigChangeEvent.ChangeType type = event.getType();
            if (type != ConfigChangeEvent.ChangeType.BATCH_SAVE && type != ConfigChangeEvent.ChangeType.RELOAD) {
                return;
            }
            refresh();
        }
    };

    private QzArchitectClientConfig() {}

    /**
     * 启动客户端偏好权威（{@code ClientProxy.preInit} 调用）。
     *
     * <p>幂等：同一路径重复调用直接返回既有 manager；不同路径重复初始化属编程错误，直接拒绝。
     * 本方法不抛异常：文件坏到恢复链也修不好时只记 ERROR 并返回 {@code null}，本次运行全部走内置默认。</p>
     *
     * @param configDir Forge config 目录
     * @return 已就绪的 ConfigManager；权威不可用时为 null
     */
    public static synchronized ConfigManager bootstrap(File configDir) {
        if (configDir == null) {
            throw new IllegalArgumentException("configDir must not be null");
        }
        File targetYaml = new File(configDir, YAML_FILE_NAME);
        if (manager != null) {
            if (yamlFile != null && samePath(yamlFile, targetYaml)) {
                return manager;
            }
            throw new IllegalStateException("QzArchitectClientConfig already initialized for "
                    + yamlFile + "; cannot re-bootstrap for " + targetYaml);
        }
        if (!configDir.exists() && !configDir.mkdirs()) {
            QzArchitect.LOG.error("Client preference config directory is unavailable: {}",
                    configDir.getAbsolutePath());
            return null;
        }

        ConfigManager created;
        try {
            created = ConfigManager.bootstrap(targetYaml, QzArchitectClientConfigSchema.create());
        } catch (ConfigException e) {
            created = recoverFromBrokenYaml(targetYaml, e);
        }
        if (created == null) {
            return null;
        }
        if (!isNonEmptyFile(targetYaml) && !persistDefaults(created, targetYaml)) {
            return null;
        }
        created.eventBus().subscribe(CHANGE_LISTENER);
        yamlFile = targetYaml;
        manager = created;
        refresh();
        QzArchitect.LOG.info("Loaded client preference config: {}", targetYaml.getAbsolutePath());
        return manager;
    }

    /** @return 当前 ConfigManager；未初始化或权威不可用返回 null */
    public static ConfigManager manager() {
        return manager;
    }

    /** @return 当前偏好 YAML 文件；未初始化返回 null */
    public static File yamlFile() {
        return yamlFile;
    }

    /**
     * 偏好变更信号（失效通道）。
     *
     * <p>响应式消费方在派生体里读一次即可建立依赖边；信号值本身无语义。</p>
     *
     * @return 进程级唯一只读信号
     */
    public static ReadableSignal<Integer> preferenceRevision() {
        return REVISION;
    }

    public static boolean followPlacementCamera() {
        return followPlacementCamera;
    }

    public static int blueprintOutlineWidth() {
        return blueprintOutlineWidth;
    }

    /** 渲染侧只读归一化快照；由保存/重载事件刷新，不要求重建模型或显示列表。 */
    public static float blueprintHologramOpacity() {
        return blueprintHologramOpacity;
    }

    /** 保存成功才改变运行态，写盘失败保持原值。 */
    public static boolean setFollowPlacementCamera(boolean enabled) {
        ConfigManager current = manager;
        if (current == null) {
            return false;
        }
        try {
            DraftBuffer draft = current.openDraft();
            draft.setDraft(QzArchitectClientConfigSchema.path(
                QzArchitectClientConfigSchema.FOLLOW_PLACEMENT_CAMERA), Boolean.valueOf(enabled));
            return current.save(draft).isSuccess();
        } catch (RuntimeException failure) {
            QzArchitect.LOG.warn("Could not persist placement camera preference", failure);
            return false;
        }
    }

    /** @return 捕获状态 HUD 是否显示（读不到回落内置默认） */
    public static boolean showCaptureHud() {
        return showCaptureHud;
    }

    /** @return 界面内反馈是否走 toast（false = 回落聊天栏） */
    public static boolean showToasts() {
        return showToasts;
    }

    /** @return 一次性捕获提示是否已经显示过 */
    public static boolean welcomeShown() {
        return welcomeShown;
    }

    /** @return 放置面板移动步长的默认档位值（格） */
    public static int moveStepDefault() {
        return intOrDefault(QzArchitectClientConfigSchema.DEFAULT_MOVE_STEP,
                QzArchitectClientConfigSchema.MIN_MOVE_STEP,
                QzArchitectClientConfigSchema.MAX_MOVE_STEP,
                QzArchitectClientConfigSchema.DEFAULT_MOVE_STEP_VALUE);
    }

    /** @return 放置面板视角步长的默认档位值（度） */
    public static int angleStepDefault() {
        return intOrDefault(QzArchitectClientConfigSchema.DEFAULT_ANGLE_STEP,
                QzArchitectClientConfigSchema.MIN_ANGLE_STEP,
                QzArchitectClientConfigSchema.MAX_ANGLE_STEP,
                QzArchitectClientConfigSchema.DEFAULT_ANGLE_STEP_VALUE);
    }

    /**
     * 本机愿意发送的蓝图字节上限（读不到回落内置默认）。
     *
     * <p>这只是客户端意愿，不是生效值：服务端受理时夹到 {@code server.maxQzbpBytes} 以内并回发，
     * 客户端预检与界面展示都用回发值（见 {@code ClientBlueprintLimitSync}）。</p>
     *
     * @return 客户端意愿上限（字节）
     */
    public static int maxBlueprintBytes() {
        return intOrDefault(QzArchitectClientConfigSchema.MAX_BLUEPRINT_BYTES,
                QzArchitectClientConfigSchema.MIN_MAX_BLUEPRINT_BYTES,
                QzArchitectClientConfigSchema.MAX_MAX_BLUEPRINT_BYTES,
                QzArchitectClientConfigSchema.DEFAULT_MAX_BLUEPRINT_BYTES);
    }

    /**
     * 片级重传策略（S7-4）：尝试次数 / 退避基数 / 单次超时。
     *
     * <p>三个键各自独立回落 {@link ShardRetryPolicy} 的默认值：一个键写坏不牵连另外两个。策略对象按次读取
     * 重建——本类不缓存它（配置的正确形态是运行内存为权威，见类注释），调用方也不得把它存成长期字段。</p>
     *
     * @return 片级重传策略
     */
    public static ShardRetryPolicy shardRetryPolicy() {
        return ShardRetryPolicy.of(
            intOrDefault(QzArchitectClientConfigSchema.SHARD_MAX_ATTEMPTS,
                QzArchitectClientConfigSchema.MIN_SHARD_MAX_ATTEMPTS,
                QzArchitectClientConfigSchema.MAX_SHARD_MAX_ATTEMPTS,
                ShardRetryPolicy.DEFAULT_MAX_ATTEMPTS),
            intOrDefault(QzArchitectClientConfigSchema.SHARD_BACKOFF_MILLIS,
                QzArchitectClientConfigSchema.MIN_SHARD_BACKOFF_MILLIS,
                QzArchitectClientConfigSchema.MAX_SHARD_BACKOFF_MILLIS,
                (int) ShardRetryPolicy.DEFAULT_BACKOFF_BASE_MILLIS),
            intOrDefault(QzArchitectClientConfigSchema.SHARD_TIMEOUT_MILLIS,
                QzArchitectClientConfigSchema.MIN_SHARD_TIMEOUT_MILLIS,
                QzArchitectClientConfigSchema.MAX_SHARD_TIMEOUT_MILLIS,
                (int) ShardRetryPolicy.DEFAULT_TIMEOUT_MILLIS));
    }

    /**
     * 持久化「一次性提示已显示」标记。
     *
     * <p>先把进程内快照置为已显示再写盘：调用点在客户端 tick 内，写盘失败只应让<b>下一次启动</b>再提示一次，
     * 不该在同一会话里反复提示，也不该打断游戏（本方法不抛异常）。</p>
     */
    public static void markWelcomeShown() {
        if (welcomeShown) {
            return;
        }
        welcomeShown = true;
        ConfigManager current = manager;
        if (current == null) {
            return;
        }
        try {
            DraftBuffer draft = current.openDraft();
            draft.setDraft(QzArchitectClientConfigSchema.path(QzArchitectClientConfigSchema.WELCOME_SHOWN),
                    Boolean.TRUE);
            SaveOutcome outcome = current.save(draft);
            if (!outcome.isSuccess()) {
                QzArchitect.LOG.warn("Could not persist the one-shot capture hint flag into {}: {} {}",
                        yamlFile, outcome.status(), outcome.errorMessage());
            }
        } catch (RuntimeException e) {
            QzArchitect.LOG.warn("Could not persist the one-shot capture hint flag into {}", yamlFile, e);
        }
    }

    /**
     * 从 Authority 重读全部偏好快照并推进变更信号。
     *
     * <p>唯一调用方是 {@link #CHANGE_LISTENER}（保存 / 重载成功）与 {@link #bootstrap}。</p>
     */
    static synchronized void refresh() {
        ConfigManager current = manager;
        if (current == null) {
            return;
        }
        followPlacementCamera = booleanOrDefault(current,
            QzArchitectClientConfigSchema.FOLLOW_PLACEMENT_CAMERA, true);
        blueprintOutlineWidth = intOrDefault(QzArchitectClientConfigSchema.BLUEPRINT_OUTLINE_WIDTH,
            QzArchitectClientConfigSchema.MIN_OUTLINE_WIDTH, QzArchitectClientConfigSchema.MAX_OUTLINE_WIDTH,
            QzArchitectClientConfigSchema.DEFAULT_OUTLINE_WIDTH);
        blueprintHologramOpacity = intOrDefault(QzArchitectClientConfigSchema.BLUEPRINT_HOLOGRAM_OPACITY,
            QzArchitectClientConfigSchema.MIN_HOLOGRAM_OPACITY, QzArchitectClientConfigSchema.MAX_HOLOGRAM_OPACITY,
            QzArchitectClientConfigSchema.DEFAULT_HOLOGRAM_OPACITY) / 100.0F;
        showCaptureHud = booleanOrDefault(current, QzArchitectClientConfigSchema.SHOW_CAPTURE_HUD,
                QzArchitectClientConfigSchema.DEFAULT_SHOW_CAPTURE_HUD);
        showToasts = booleanOrDefault(current, QzArchitectClientConfigSchema.SHOW_TOASTS,
                QzArchitectClientConfigSchema.DEFAULT_SHOW_TOASTS);
        welcomeShown = booleanOrDefault(current, QzArchitectClientConfigSchema.WELCOME_SHOWN,
                QzArchitectClientConfigSchema.DEFAULT_WELCOME_SHOWN);
        maxBlueprintBytes = intOrDefault(QzArchitectClientConfigSchema.MAX_BLUEPRINT_BYTES,
                QzArchitectClientConfigSchema.MIN_MAX_BLUEPRINT_BYTES,
                QzArchitectClientConfigSchema.MAX_MAX_BLUEPRINT_BYTES,
                QzArchitectClientConfigSchema.DEFAULT_MAX_BLUEPRINT_BYTES);
        revision++;
        REVISION.set(Integer.valueOf(revision));
    }

    /** 读一个 BOOLEAN 键；非布尔值逐键回落内置默认并留 WARN。 */
    private static boolean booleanOrDefault(ConfigManager current, String key, boolean fallback) {
        Object value = read(current, QzArchitectClientConfigSchema.path(key));
        if (value instanceof Boolean) {
            return ((Boolean) value).booleanValue();
        }
        QzArchitect.LOG.warn("Client preference {} value {} is not a boolean; falling back to {}",
                QzArchitectClientConfigSchema.path(key), value, Boolean.valueOf(fallback));
        return fallback;
    }

    /** 读一个整数键；读不到 / 不是 Long / 越界逐键回落内置默认并留 WARN。 */
    private static int intOrDefault(String key, int min, int max, int fallback) {
        ConfigManager current = manager;
        if (current == null) {
            return fallback;
        }
        // INTEGER 字段的合法内存形态就是 Long（UILib 契约）；不是 Long 即非法值，按「读不到」回落
        Object raw = read(current, QzArchitectClientConfigSchema.path(key));
        Long parsed = raw instanceof Long ? (Long) raw : null;
        if (parsed == null || parsed.longValue() < min || parsed.longValue() > max) {
            QzArchitect.LOG.warn("Client preference {} value is not an integer within [{}, {}]; "
                    + "falling back to {}", QzArchitectClientConfigSchema.path(key),
                    Integer.valueOf(min), Integer.valueOf(max), Integer.valueOf(fallback));
            return fallback;
        }
        return parsed.intValue();
    }

    /** 读 Authority 值；manager 为空或读异常一律返回 null（调用方按「读不到」回落）。 */
    private static Object read(ConfigManager current, String path) {
        try {
            return current.authority().get(path);
        } catch (RuntimeException e) {
            QzArchitect.LOG.warn("Failed to read client preference {}, falling back to built-in default", path, e);
            return null;
        }
    }

    /**
     * 坏文件恢复链：备份坏文件 → 用默认值重建可读 YAML。
     *
     * <p>任一步失败都只记 ERROR 并返回 null（客户端照常启动，偏好全走内置默认）；备份失败时坏文件原地保留，
     * 不会被默认值覆盖。</p>
     *
     * @param yaml  加载失败的偏好文件
     * @param cause 加载失败原因
     * @return 已按默认值重建的 manager；恢复失败时为 null
     */
    private static ConfigManager recoverFromBrokenYaml(File yaml, ConfigException cause) {
        // 先试逐键修复：只有 INTEGER 键的整数值形态问题可修，其它失败原因一律返回 null 走整份恢复链
        ConfigManager repaired =
                ConfigDiskRepair.repairInvalidIntegers(yaml, QzArchitectClientConfigSchema.create());
        if (repaired != null) {
            return repaired;
        }
        String reason = message(cause);
        File backup = null;
        try {
            backup = ConfigDiskRepair.backup(yaml);
        } catch (IOException e) {
            QzArchitect.LOG.error("Client preference config {} failed to load ({}) and backing it up also failed",
                    yaml.getAbsolutePath(), reason, e);
        }
        try {
            ConfigManager rebuilt = ConfigManager.bootstrap(yaml, QzArchitectClientConfigSchema.create());
            if (!isNonEmptyFile(yaml) && !persistDefaults(rebuilt, yaml)) {
                return null;
            }
            QzArchitect.LOG.error("Client preference config {} failed to load ({}); backed it up to {} and "
                    + "rebuilt defaults", yaml.getAbsolutePath(), reason,
                    backup == null ? "<backup failed>" : backup.getAbsolutePath());
            return rebuilt;
        } catch (ConfigException e) {
            QzArchitect.LOG.error("Rebuilding default client preference config {} after load failure ({}) "
                    + "also failed; this run uses built-in defaults", yaml.getAbsolutePath(), reason, e);
            return null;
        } catch (RuntimeException e) {
            QzArchitect.LOG.error("Rebuilding default client preference config {} after load failure ({}) "
                    + "also failed; this run uses built-in defaults", yaml.getAbsolutePath(), reason, e);
            return null;
        }
    }

    /** 首启落默认：显式整表 save，并复验文件确实非空；失败只记 ERROR（偏好可丢，客户端不可不起）。 */
    private static boolean persistDefaults(ConfigManager created, File yaml) {
        SaveOutcome outcome = created.save(created.openDraft());
        if (!outcome.isSuccess() || !isNonEmptyFile(yaml)) {
            QzArchitect.LOG.error("Failed to persist default client preference config {}: {} {}",
                    yaml.getAbsolutePath(), outcome.status(), outcome.errorMessage());
            return false;
        }
        QzArchitect.LOG.info("Persisted default client preference config: {}", yaml.getAbsolutePath());
        return true;
    }

    private static String message(Throwable error) {
        String value = error.getMessage();
        return value == null || value.isEmpty() ? error.getClass().getSimpleName() : value;
    }

    private static boolean isNonEmptyFile(File file) {
        return file != null && file.isFile() && file.length() > 0;
    }

    private static boolean samePath(File first, File second) {
        try {
            return first.getCanonicalFile().equals(second.getCanonicalFile());
        } catch (IOException e) {
            return first.getAbsolutePath().equals(second.getAbsolutePath());
        }
    }
}
