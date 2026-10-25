package club.heiqi.qz_architect.client.config;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import club.heiqi.qz_architect.blueprint.transfer.ShardRetryPolicy;
import club.heiqi.qz_architect.client.placement.ClientPlacementSession;
import club.heiqi.qz_architect.integration.ConfigDiskRepair;
import club.heiqi.uilib.ui.config.ConfigCodec;
import club.heiqi.uilib.ui.config.ConfigCodecs;
import club.heiqi.uilib.ui.config.ConfigDocument;
import club.heiqi.uilib.ui.config.ConfigException;
import club.heiqi.uilib.ui.config.ConfigKey;
import club.heiqi.uilib.ui.config.ConfigSchema;
import club.heiqi.uilib.ui.scene.hud.SceneHudPlacement;

/**
 * 客户端独立偏好声明；固定 typed key 实例，文件绝不包含服务端限额。
 * 数值沿精确 long codec，读取越界只回落该键；提交按本类同源范围拒绝。
 * 默认步长只作用于下次开屏，合法自定义档位由 ladderWith 并入。
 */
public final class QzArchitectClientConfigSchema {

    /** 配置区块名；全路径为 {@code client.<key>}。 */
    public static final String SECTION = "client";

    /** 放置面板移动步长的默认档位键。 */
    public static final String DEFAULT_MOVE_STEP = "defaultMoveStep";
    /** 面板视角随动与蓝图包围盒线宽（像素）。 */
    public static final String FOLLOW_PLACEMENT_CAMERA = "followPlacementCamera";
    public static final String BLUEPRINT_OUTLINE_WIDTH = "blueprintOutlineWidth";
    public static final int DEFAULT_OUTLINE_WIDTH = 3;
    public static final int MIN_OUTLINE_WIDTH = 1;
    public static final int MAX_OUTLINE_WIDTH = 8;
    /** 全息模型不透明度：落盘用整数百分比，绘制时统一调制，不烘焙进模型缓存。 */
    public static final String BLUEPRINT_HOLOGRAM_OPACITY = "blueprintHologramOpacity";
    public static final int DEFAULT_HOLOGRAM_OPACITY = 70;
    /** 近处授权投影合计的详细标记格数预算；超量保留既有范围/摘要。 */
    public static final String PROJECTION_MARKER_DETAIL_CELLS = "projectionMarkerDetailCells";
    public static final int DEFAULT_MARKER_DETAIL_CELLS = 16_384;
    /** 模型内容工作集与异常标记独立；按选中优先保留，超量目标仍显示范围。 */
    public static final String PROJECTION_MODEL_CELLS = "projectionModelCells";
    public static final int DEFAULT_PROJECTION_MODEL_CELLS = 262_144;
    public static final int MAX_MARKER_DETAIL_CELLS =
        (int) club.heiqi.qz_architect.client.placement.ProjectionObservationClient.MAX_AUTHORIZED_CELLS;
    public static final int MIN_HOLOGRAM_OPACITY = 0;
    public static final int MAX_HOLOGRAM_OPACITY = 100;
    /** 放置面板视角步长的默认档位键。 */
    public static final String DEFAULT_ANGLE_STEP = "defaultAngleStep";
    /** 捕获状态 HUD 开关键。 */
    public static final String SHOW_CAPTURE_HUD = "showCaptureHud";
    /** 界面内 toast 反馈开关键。 */
    public static final String SHOW_TOASTS = "showToasts";
    /** 「一次性捕获提示已显示」持久化标记键。 */
    public static final String WELCOME_SHOWN = "welcomeShown";
    /** 客户端愿意发送的蓝图字节上限键（实际生效值还要与服务端 {@code maxQzbpBytes} 取更小者）。 */
    public static final String MAX_BLUEPRINT_BYTES = "maxBlueprintBytes";
    /**
     * 片级重传的最大尝试次数键（S7-4）。
     *
     * <p>三个片级重传键共同组成 {@link ShardRetryPolicy}：尝试次数 / 退避基数 / 单次超时。默认值直接引用
     * {@link ShardRetryPolicy} 的回落常量，避免「配置默认」与「策略默认」变成两处真源。</p>
     */
    public static final String SHARD_MAX_ATTEMPTS = "shardMaxAttempts";
    /** 片级重传的退避基数（毫秒）键；0 = 立即重试。 */
    public static final String SHARD_BACKOFF_MILLIS = "shardBackoffMillis";
    /** 片级单次超时（毫秒）键；同时是退避等待的封顶。 */
    public static final String SHARD_TIMEOUT_MILLIS = "shardTimeoutMillis";

    /** 移动步长下限（格）。 */
    public static final int MIN_MOVE_STEP = 1;
    /**
     * 移动步长上限（格）。
     *
     * <p>与 {@link ClientPlacementSession#MAX_MOVE_STEP} 同源：单轴移动是有界步长契约，超过该上界的值
     * 会被会话直接拒绝，因此配置取值域必须与它一致（编译期常量引用，不触发对方类初始化）。</p>
     */
    public static final int MAX_MOVE_STEP = ClientPlacementSession.MAX_MOVE_STEP;
    /** 视角步长下限（度）。 */
    public static final int MIN_ANGLE_STEP = 1;
    /** 视角步长上限（度）：半圈是单次点击可表达的最大有意义偏转，再大等于直接翻转朝向。 */
    public static final int MAX_ANGLE_STEP = 180;

    /**
     * 移动步长内置默认（格）：取 {@link #MOVE_STEP_LADDER} 最小档 1。
     *
     * <p>放置是精调动作，「对齐一格」是绝大多数场景，默认一步一格；需要粗调时面板内临时改档（面板仍给
     * 1/8/16 三档，本值只决定打开时选中哪一档）。档位表外的非法/越界配置值同样按它回落。</p>
     */
    public static final int DEFAULT_MOVE_STEP_VALUE = 1;
    /**
     * 视角步长内置默认（度）：取 {@link #ANGLE_STEP_LADDER} 最小档 5。
     *
     * <p>45° 是一整块方块朝向的粗粒度，放置对位常要更细的偏转；需要大角度时面板内临时改档。</p>
     */
    public static final int DEFAULT_ANGLE_STEP_VALUE = 5;

    /** 捕获状态 HUD 内置默认：开启（HUD 是捕获过程唯一的屏上状态通道）。 */
    public static final boolean DEFAULT_SHOW_CAPTURE_HUD = true;
    /** 界面内 toast 内置默认：开启；关闭后反馈回到聊天栏。 */
    public static final boolean DEFAULT_SHOW_TOASTS = true;
    /** 一次性提示标记内置默认：未提示过。 */
    public static final boolean DEFAULT_WELCOME_SHOWN = false;

    /** 蓝图字节上限下限（字节）：非正数在客户端没有意义。 */
    public static final int MIN_MAX_BLUEPRINT_BYTES = 1;
    /** 蓝图字节上限上限（字节）：与服务端 {@code maxQzbpBytes} 的 int 域一致。 */
    public static final int MAX_MAX_BLUEPRINT_BYTES = Integer.MAX_VALUE;

    /** 片级重传尝试次数范围：至少 1 次（不重试），至多 16 次。 */
    public static final int MIN_SHARD_MAX_ATTEMPTS = 1;
    public static final int MAX_SHARD_MAX_ATTEMPTS = 16;
    /** 片级退避基数范围（毫秒）：0 = 立即重试。 */
    public static final int MIN_SHARD_BACKOFF_MILLIS = 0;
    public static final int MAX_SHARD_BACKOFF_MILLIS = 60_000;
    /** 片级单次超时范围（毫秒）。 */
    public static final int MIN_SHARD_TIMEOUT_MILLIS = 1_000;
    public static final int MAX_SHARD_TIMEOUT_MILLIS = 600_000;
    /**
     * 蓝图字节上限内置默认（字节）：int 域上限，与服务端默认同源。
     *
     * <p>「本机愿意发送」的默认不该比服务端默认更严，否则引入本键后，原本能放置的蓝图会在客户端被
     * 新默认拦下——默认值必须保持与「只受服务端上限约束」时一致的行为。用户 2026-09-19 裁定「默认下
     * 可创建大小 == 可放置大小，且都是几乎无上限水平」，两侧因此同步取值域上限。</p>
     */
    public static final int DEFAULT_MAX_BLUEPRINT_BYTES = Integer.MAX_VALUE;

    /** 放置面板的移动步长档位表（格），保序；配置值不在表内时由 {@link #ladderWith} 并入。 */
    public static final List<String> MOVE_STEP_LADDER =
        Collections.unmodifiableList(Arrays.asList("1", "8", "16"));
    /** 放置面板的视角步长档位表（度），保序。 */
    public static final List<String> ANGLE_STEP_LADDER =
        Collections.unmodifiableList(Arrays.asList("5", "45", "90"));

    /** 配置键名（保序）；{@link #paths()} 与配置页覆盖集合以此为准。 */
    private static final List<String> KEYS = Collections.unmodifiableList(Arrays.asList(
        FOLLOW_PLACEMENT_CAMERA,
        BLUEPRINT_OUTLINE_WIDTH,
        BLUEPRINT_HOLOGRAM_OPACITY,
        PROJECTION_MARKER_DETAIL_CELLS,
        PROJECTION_MODEL_CELLS,
        DEFAULT_MOVE_STEP,
        DEFAULT_ANGLE_STEP,
        SHOW_CAPTURE_HUD,
        SHOW_TOASTS,
        WELCOME_SHOWN,
        MAX_BLUEPRINT_BYTES,
        SHARD_MAX_ATTEMPTS,
        SHARD_BACKOFF_MILLIS,
        SHARD_TIMEOUT_MILLIS));

    private QzArchitectClientConfigSchema() {}

    public static final ConfigKey<Boolean> FOLLOW_PLACEMENT_CAMERA_KEY =
        new ConfigKey<Boolean>(path(FOLLOW_PLACEMENT_CAMERA), ConfigCodecs.BOOLEAN, Boolean.TRUE)
            .withComment("打开投影放置面板时，视角跟随蓝图中心");

    public static final ConfigKey<Long> BLUEPRINT_OUTLINE_WIDTH_KEY =
        new ConfigKey<Long>(path(BLUEPRINT_OUTLINE_WIDTH), ConfigDiskRepair.INTEGER, Long.valueOf(DEFAULT_OUTLINE_WIDTH))
            .withComment("蓝图包围盒与扫描线的宽度（像素）");

    public static final ConfigKey<Long> BLUEPRINT_HOLOGRAM_OPACITY_KEY =
        new ConfigKey<Long>(path(BLUEPRINT_HOLOGRAM_OPACITY), ConfigDiskRepair.INTEGER, Long.valueOf(DEFAULT_HOLOGRAM_OPACITY))
            .withComment("蓝图全息模型不透明度（0–100%，默认 70%）；保存后生效，0 隐藏模型，范围框与冲突提示不受影响");

    public static final ConfigKey<Long> PROJECTION_MODEL_CELLS_KEY =
        new ConfigKey<Long>(path(PROJECTION_MODEL_CELLS), ConfigDiskRepair.INTEGER,
            Long.valueOf(DEFAULT_PROJECTION_MODEL_CELLS))
            .withComment("持久投影模型的合计格数预算，选中优先；超量目标保留范围框，0 关闭模型，与异常标记独立");

    public static final ConfigKey<Long> PROJECTION_MARKER_DETAIL_CELLS_KEY =
        new ConfigKey<Long>(path(PROJECTION_MARKER_DETAIL_CELLS), ConfigDiskRepair.INTEGER,
            Long.valueOf(DEFAULT_MARKER_DETAIL_CELLS))
            .withComment("近处投影合计的详细标记格数预算；超过时只画范围框，0 关闭详细标记；不改变状态或建造");

    public static final ConfigKey<Long> DEFAULT_MOVE_STEP_KEY =
        new ConfigKey<Long>(path(DEFAULT_MOVE_STEP), ConfigDiskRepair.INTEGER, Long.valueOf(DEFAULT_MOVE_STEP_VALUE))
            .withComment("放置面板「移动步长」的默认档位（格，" + MIN_MOVE_STEP + ".." + MAX_MOVE_STEP
                            + "）。只决定下次打开面板时选中哪一档，面板内仍可临时改档；"
                            + "档位表外的合法值会作为额外一段并入档位表");

    public static final ConfigKey<Long> DEFAULT_ANGLE_STEP_KEY =
        new ConfigKey<Long>(path(DEFAULT_ANGLE_STEP), ConfigDiskRepair.INTEGER, Long.valueOf(DEFAULT_ANGLE_STEP_VALUE))
            .withComment("放置面板「视角步长」的默认档位（度，" + MIN_ANGLE_STEP + ".." + MAX_ANGLE_STEP
                            + "）。只决定下次打开面板时选中哪一档，面板内仍可临时改档");

    public static final ConfigKey<Boolean> SHOW_CAPTURE_HUD_KEY =
        new ConfigKey<Boolean>(path(SHOW_CAPTURE_HUD), ConfigCodecs.BOOLEAN, Boolean.valueOf(DEFAULT_SHOW_CAPTURE_HUD))
            .withComment("关闭后不再显示捕获状态 HUD；捕获流程本身与其聊天栏反馈不受影响");

    public static final ConfigKey<Boolean> SHOW_TOASTS_KEY =
        new ConfigKey<Boolean>(path(SHOW_TOASTS), ConfigCodecs.BOOLEAN, Boolean.valueOf(DEFAULT_SHOW_TOASTS))
            .withComment("关闭后放置 / 重命名等反馈不再走界面内 toast，改为聊天栏消息");

    public static final ConfigKey<Boolean> WELCOME_SHOWN_KEY =
        new ConfigKey<Boolean>(path(WELCOME_SHOWN), ConfigCodecs.BOOLEAN, Boolean.valueOf(DEFAULT_WELCOME_SHOWN))
            .withComment("一次性捕获提示是否已经显示过；取消勾选可在下次进入世界时再看一次");

    public static final ConfigKey<Long> MAX_BLUEPRINT_BYTES_KEY =
        new ConfigKey<Long>(path(MAX_BLUEPRINT_BYTES), ConfigDiskRepair.INTEGER, Long.valueOf(DEFAULT_MAX_BLUEPRINT_BYTES))
            .withComment("本机愿意发送给服务端的蓝图字节上限（" + MIN_MAX_BLUEPRINT_BYTES + "..）。"
                            + "实际生效值取它与服务端 maxQzbpBytes 的更小者，由服务端夹取后回发；"
                            + "服务端上限本身仍只能用 /qz_architect config 修改");

    public static final ConfigKey<Long> SHARD_MAX_ATTEMPTS_KEY =
        new ConfigKey<Long>(path(SHARD_MAX_ATTEMPTS), ConfigDiskRepair.INTEGER, Long.valueOf(ShardRetryPolicy.DEFAULT_MAX_ATTEMPTS))
            .withComment("捕获传输的片级重传上限（" + MIN_SHARD_MAX_ATTEMPTS + ".." + MAX_SHARD_MAX_ATTEMPTS
                            + "，默认 " + ShardRetryPolicy.DEFAULT_MAX_ATTEMPTS
                            + "）；用尽仍失败则本次捕获以网络失败收口");

    public static final ConfigKey<Long> SHARD_BACKOFF_MILLIS_KEY =
        new ConfigKey<Long>(path(SHARD_BACKOFF_MILLIS), ConfigDiskRepair.INTEGER, Long.valueOf(ShardRetryPolicy.DEFAULT_BACKOFF_BASE_MILLIS))
            .withComment("片级重传的退避基数（毫秒，默认 " + ShardRetryPolicy.DEFAULT_BACKOFF_BASE_MILLIS
                            + "）：第 n 次重试等待 base×2^(n-1)，并封顶在单次超时；0 = 立即重试");

    public static final ConfigKey<Long> SHARD_TIMEOUT_MILLIS_KEY =
        new ConfigKey<Long>(path(SHARD_TIMEOUT_MILLIS), ConfigDiskRepair.INTEGER, Long.valueOf(ShardRetryPolicy.DEFAULT_TIMEOUT_MILLIS))
            .withComment("片级单次超时（毫秒，默认 " + ShardRetryPolicy.DEFAULT_TIMEOUT_MILLIS
                            + "），同时是退避等待的封顶");

    /** 专用 HUD 编辑器的唯一布局文档键；常规偏好 paths() 不包含此复合字段。 */
    public static final String HUD_PLACEMENTS = "hudPlacements";
    public static final Map<String, SceneHudPlacement> DEFAULT_HUD_PLACEMENTS = defaultHudPlacements();

    private static Map<String, SceneHudPlacement> defaultHudPlacements() {
        Map<String, SceneHudPlacement> defaults = new LinkedHashMap<String, SceneHudPlacement>();
        defaults.put("qz_architect:task_card", new SceneHudPlacement(SceneHudPlacement.Anchor.CENTER_RIGHT, -8D, 0D, 1F));
        defaults.put("qz_architect:operation_hint", new SceneHudPlacement(SceneHudPlacement.Anchor.BOTTOM_LEFT, 8D, -8D, 1F));
        return Collections.unmodifiableMap(defaults);
    }

    private static final ConfigCodec<SceneHudPlacement> HUD_PLACEMENT_CODEC = ConfigCodecs.<SceneHudPlacement>object()
        .requiredField("anchor", ConfigCodecs.STRING, value -> value.anchor.name())
        .field("offsetX", ConfigCodecs.DOUBLE, Double.valueOf(0D), value -> Double.valueOf(value.offsetX))
        .field("offsetY", ConfigCodecs.DOUBLE, Double.valueOf(0D), value -> Double.valueOf(value.offsetY))
        .field("scale", ConfigCodecs.DOUBLE, Double.valueOf(1D), value -> Double.valueOf(value.scale))
        .build(values -> new SceneHudPlacement(SceneHudPlacement.Anchor.valueOf((String) values.get("anchor")),
            ((Double) values.get("offsetX")).doubleValue(), ((Double) values.get("offsetY")).doubleValue(),
            ((Double) values.get("scale")).floatValue()));

    private static final ConfigCodec<Map<String, SceneHudPlacement>> HUD_LAYOUT_CODEC =
        new ConfigCodec<Map<String, SceneHudPlacement>>() {
            private final ConfigCodec<Map<String, SceneHudPlacement>> entries = ConfigCodecs.mapOf(HUD_PLACEMENT_CODEC);

            @Override
            public Map<String, SceneHudPlacement> read(Object value, String path) {
                if (value instanceof Map) {
                    for (Object id : ((Map<?, ?>) value).keySet()) {
                        requireKnownHud(id, path);
                    }
                }
                return normalizeHudPlacements(entries.read(value, path), path);
            }

            @Override
            public Object write(Map<String, SceneHudPlacement> value) {
                return entries.write(snapshot(value));
            }

            @Override
            public Map<String, SceneHudPlacement> snapshot(Map<String, SceneHudPlacement> value) {
                return entries.snapshot(normalizeHudPlacements(value, path(HUD_PLACEMENTS)));
            }
        };

    public static final ConfigKey<Map<String, SceneHudPlacement>> HUD_PLACEMENTS_KEY =
        new ConfigKey<Map<String, SceneHudPlacement>>(path(HUD_PLACEMENTS), HUD_LAYOUT_CODEC, DEFAULT_HUD_PLACEMENTS)
            .withComment("HUD 布局：锚点、framebuffer 像素偏移与内容缩放；仅 HUD 编辑器整批保存，未知 HUD 标识拒绝");

    private static Map<String, SceneHudPlacement> normalizeHudPlacements(Map<String, SceneHudPlacement> value, String path) {
        if (value == null) {
            throw new ConfigException(path, "HUD 布局不能为空");
        }
        Map<String, SceneHudPlacement> normalized = new LinkedHashMap<String, SceneHudPlacement>(DEFAULT_HUD_PLACEMENTS);
        for (Map.Entry<String, SceneHudPlacement> entry : value.entrySet()) {
            requireKnownHud(entry.getKey(), path);
            if (entry.getValue() == null) {
                throw new ConfigException(path + "." + entry.getKey(), "HUD 位置不能为空");
            }
            normalized.put(entry.getKey(), entry.getValue());
        }
        return Collections.unmodifiableMap(normalized);
    }

    private static void requireKnownHud(Object id, String path) {
        if (!DEFAULT_HUD_PLACEMENTS.containsKey(id)) {
            throw new ConfigException(path + "." + id, "未知 HUD 标识：" + id);
        }
    }

    public static final ConfigSchema SCHEMA = ConfigSchema.of(
        FOLLOW_PLACEMENT_CAMERA_KEY,
        BLUEPRINT_OUTLINE_WIDTH_KEY,
        BLUEPRINT_HOLOGRAM_OPACITY_KEY,
        PROJECTION_MARKER_DETAIL_CELLS_KEY,
        PROJECTION_MODEL_CELLS_KEY,
        DEFAULT_MOVE_STEP_KEY,
        DEFAULT_ANGLE_STEP_KEY,
        SHOW_CAPTURE_HUD_KEY,
        SHOW_TOASTS_KEY,
        WELCOME_SHOWN_KEY,
        MAX_BLUEPRINT_BYTES_KEY,
        SHARD_MAX_ATTEMPTS_KEY,
        SHARD_BACKOFF_MILLIS_KEY,
        SHARD_TIMEOUT_MILLIS_KEY,
        HUD_PLACEMENTS_KEY);
    private static final Map<String, ConfigKey<?>> DECLARATIONS = declarations();
    private static final Map<String, Range> RANGES = ranges();

    private static Map<String, ConfigKey<?>> declarations() {
        Map<String, ConfigKey<?>> result = new LinkedHashMap<String, ConfigKey<?>>();
        for (ConfigKey<?> key : SCHEMA.keys()) {
            result.put(key.name(), key);
        }
        return Collections.unmodifiableMap(result);
    }

    private static Map<String, Range> ranges() {
        Map<String, Range> result = new LinkedHashMap<String, Range>();
        result.put(path(BLUEPRINT_OUTLINE_WIDTH), new Range(MIN_OUTLINE_WIDTH, MAX_OUTLINE_WIDTH));
        result.put(path(BLUEPRINT_HOLOGRAM_OPACITY), new Range(MIN_HOLOGRAM_OPACITY, MAX_HOLOGRAM_OPACITY));
        result.put(path(PROJECTION_MARKER_DETAIL_CELLS), new Range(0, MAX_MARKER_DETAIL_CELLS));
        result.put(path(PROJECTION_MODEL_CELLS), new Range(0, MAX_MARKER_DETAIL_CELLS));
        result.put(path(DEFAULT_MOVE_STEP), new Range(MIN_MOVE_STEP, MAX_MOVE_STEP));
        result.put(path(DEFAULT_ANGLE_STEP), new Range(MIN_ANGLE_STEP, MAX_ANGLE_STEP));
        result.put(path(MAX_BLUEPRINT_BYTES), new Range(MIN_MAX_BLUEPRINT_BYTES, MAX_MAX_BLUEPRINT_BYTES));
        result.put(path(SHARD_MAX_ATTEMPTS), new Range(MIN_SHARD_MAX_ATTEMPTS, MAX_SHARD_MAX_ATTEMPTS));
        result.put(path(SHARD_BACKOFF_MILLIS), new Range(MIN_SHARD_BACKOFF_MILLIS, MAX_SHARD_BACKOFF_MILLIS));
        result.put(path(SHARD_TIMEOUT_MILLIS), new Range(MIN_SHARD_TIMEOUT_MILLIS, MAX_SHARD_TIMEOUT_MILLIS));
        return Collections.unmodifiableMap(result);
    }

    public static ConfigSchema create() {
        return SCHEMA;
    }

    public static ConfigKey<?> keyOfPath(String path) {
        return DECLARATIONS.get(path);
    }

    @SuppressWarnings("unchecked")
    public static ConfigKey<Long> integerKeyOfPath(String path) {
        ConfigKey<?> key = keyOfPath(path);
        return key != null && key.codec() == ConfigDiskRepair.INTEGER ? (ConfigKey<Long>) key : null;
    }

    /** 布尔/未知键返回 null；页面可以据此选择整数控件及展示范围。 */
    public static Range rangeOfPath(String path) {
        return RANGES.get(path);
    }

    /** 仅校验此次写入的键；其它手改越界键继续各自运行态回落，不牵连合法偏好。 */
    public static void validateUpdates(ConfigDocument candidate, Iterable<ConfigKey<?>> keys) {
        for (ConfigKey<?> key : keys) {
            Range range = rangeOfPath(key.name());
            if (range != null) {
                Long value = candidate.get(integerKeyOfPath(key.name()));
                if (!range.contains(value.longValue())) {
                    throw new ConfigException(key.name(), "数值 " + value + " 超出允许范围 ["
                        + range.min() + ", " + range.max() + "]");
                }
            }
        }
    }

    public static final class Range {
        private final int min;
        private final int max;

        private Range(int min, int max) {
            this.min = min;
            this.max = max;
        }

        public int min() { return min; }
        public int max() { return max; }
        public boolean contains(long value) { return value >= min && value <= max; }
    }

    /**
     * 常规偏好配置页的全路径（保序，{@code client.<key>}），不含专用 HUD 布局字段。
     *
     * @return 不可变全路径列表
     */
    public static List<String> paths() {
        List<String> paths = new ArrayList<String>(KEYS.size());
        for (String key : KEYS) {
            paths.add(path(key));
        }
        return Collections.unmodifiableList(paths);
    }

    /**
     * 键名转全路径。
     *
     * @param key 配置键之一
     * @return {@code client.<key>}
     */
    public static String path(String key) {
        return SECTION + "." + key;
    }

    /**
     * 把配置里的步长值并入档位表：已存在则原样返回，不存在则按升序插入，保证该值一定有一段可选中。
     *
     * @param ladder 现成档位表（升序十进制整数文本）
     * @param value  配置值
     * @return 不可变档位表（含 value）
     */
    public static List<String> ladderWith(List<String> ladder, int value) {
        List<String> merged = new ArrayList<String>(ladder.size() + 1);
        boolean inserted = false;
        for (String option : ladder) {
            int current = Integer.parseInt(option);
            if (current == value) {
                inserted = true;
            } else if (!inserted && value < current) {
                merged.add(Integer.toString(value));
                inserted = true;
            }
            merged.add(option);
        }
        if (!inserted) {
            merged.add(Integer.toString(value));
        }
        return Collections.unmodifiableList(merged);
    }
}
