package club.heiqi.qz_architect.client.config;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import club.heiqi.config.schema.ConfigSchema;
import club.heiqi.qz_architect.blueprint.transfer.ShardRetryPolicy;
import club.heiqi.qz_architect.client.placement.ClientPlacementSession;

/**
 * Qz-Architect 客户端偏好 Schema（纯配置层，零 MC / LWJGL / UILib UI 依赖）。
 *
 * <p>配置键同属 {@value #SECTION} 区块，全路径为 {@code client.<key>}。落点是<b>独立文件</b>
 * {@code config/qz_architect_client.yaml}，与承载 13 项服务端解码限额的 {@code config/qz_architect.yaml}
 * 分开存储：配置页的保存是「整份草稿写回本文件」，若两个区块同文件，客户端界面的一次保存就会重写服务端
 * 限额文件，既与「运维写入口只有指令 /qz_architect config」的既有契约冲突，也会在联机客户端上把本地那份
 * 无效副本呈现成可编辑的服务端限额；单机时集成服务端与客户端共用同一个 config 目录，分开存储同样更干净
 * （服务端只读自己的文件，客户端偏好改动不触碰限额文件）。理由的完整版见 {@link QzArchitectClientConfig}。</p>
 *
 * <p><b>键类型为什么是 INTEGER / BOOLEAN</b>：三个数值键的语义都是整数（格 / 度 / 字节），
 * UILib 的 INTEGER 落盘就是十进制整数字面量（{@code 8}，不是历史 NUMBER 形态的 {@code 8.0}），与键语义同形。
 * 不选 STRING / CHOICE 的原因：UILib 的 disk 路径按字段类型做严格 NodeType 检查——STRING / CHOICE 键在手改
 * YAML 时漏写引号（{@code defaultMoveStep: 1}）会被判为类型错误并触发整份文件的坏文件恢复链（服务端 18 键
 * 与这里同规）。「是不是整数值」由 UILib 的 {@code IntegerCodec} 判读：整数值形态（{@code 8} / {@code 8.0}，
 * 历史 NUMBER 落盘留下的旧形态）读成同一 {@link Long}，小数 / 超 64 位域判读失败。
 * 面板的档位表由 {@link #ladderWith} 把配置值
 * 并入 {@link #MOVE_STEP_LADDER} / {@link #ANGLE_STEP_LADDER} 得到，因此配置了档位表外的合法步长（例如 4 格）
 * 也不会被静默改写成别的档位。</p>
 *
 * <p>label 用键名本身、helper 写人类可读说明：UILib 配置层没有 label/helper 的语言表通道（label/helper 是
 * 字面量），因此界面上的中英文本由 {@link QzArchitectConfigLocalization} 以代理渲染器覆盖，这里的字面量是
 * 语言键缺失时的兜底。</p>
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

    /** 配置键名（保序）；{@link #paths()} 与代理渲染器的覆盖集合以此为准。 */
    private static final List<String> KEYS = Collections.unmodifiableList(Arrays.asList(
        FOLLOW_PLACEMENT_CAMERA,
        BLUEPRINT_OUTLINE_WIDTH,
        BLUEPRINT_HOLOGRAM_OPACITY,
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

    /**
     * 构建不可变配置 Schema。
     *
     * <p>三个数值键声明 {@code range}：本文件的读取路径没有服务端那种「整表 reload 校验」，range 只被配置页
     * 的草稿校验消费（输入越界即时可见），读取路径另有同源的越界回落（{@link QzArchitectClientConfig}），
     * 两条路径的边界值都取自本类常量。界都远小于 2^53，INTEGER 以 double 承载 range 不丢精度。</p>
     *
     * @return ConfigSchema
     */
    public static ConfigSchema create() {
        return ConfigSchema.builder("qz_architect")
            .title("Qz Architect 客户端偏好")
            .section(SECTION)
                .title("客户端")
                .bool(FOLLOW_PLACEMENT_CAMERA)
                    .defaultValue(Boolean.TRUE)
                    .label(FOLLOW_PLACEMENT_CAMERA)
                    .helper("打开投影放置面板时，视角跟随蓝图中心")
                    .build()
                .integer(BLUEPRINT_OUTLINE_WIDTH)
                    .defaultValue(Long.valueOf(DEFAULT_OUTLINE_WIDTH))
                    .range(MIN_OUTLINE_WIDTH, MAX_OUTLINE_WIDTH)
                    .label(BLUEPRINT_OUTLINE_WIDTH)
                    .helper("蓝图包围盒与扫描线的宽度（像素）")
                    .build()
                .integer(BLUEPRINT_HOLOGRAM_OPACITY)
                    .defaultValue(Long.valueOf(DEFAULT_HOLOGRAM_OPACITY))
                    .range(MIN_HOLOGRAM_OPACITY, MAX_HOLOGRAM_OPACITY)
                    .label(BLUEPRINT_HOLOGRAM_OPACITY)
                    .helper("蓝图全息模型不透明度（0–100%，默认 70%）；保存后生效，0 隐藏模型，范围框与冲突提示不受影响")
                    .build()
                .integer(DEFAULT_MOVE_STEP)
                    .defaultValue(Long.valueOf(DEFAULT_MOVE_STEP_VALUE))
                    .range(MIN_MOVE_STEP, MAX_MOVE_STEP)
                    .label(DEFAULT_MOVE_STEP)
                    .helper("放置面板「移动步长」的默认档位（格，" + MIN_MOVE_STEP + ".." + MAX_MOVE_STEP
                            + "）。只决定下次打开面板时选中哪一档，面板内仍可临时改档；"
                            + "档位表外的合法值会作为额外一段并入档位表")
                    .build()
                .integer(DEFAULT_ANGLE_STEP)
                    .defaultValue(Long.valueOf(DEFAULT_ANGLE_STEP_VALUE))
                    .range(MIN_ANGLE_STEP, MAX_ANGLE_STEP)
                    .label(DEFAULT_ANGLE_STEP)
                    .helper("放置面板「视角步长」的默认档位（度，" + MIN_ANGLE_STEP + ".." + MAX_ANGLE_STEP
                            + "）。只决定下次打开面板时选中哪一档，面板内仍可临时改档")
                    .build()
                .bool(SHOW_CAPTURE_HUD)
                    .defaultValue(Boolean.valueOf(DEFAULT_SHOW_CAPTURE_HUD))
                    .label(SHOW_CAPTURE_HUD)
                    .helper("关闭后不再显示捕获状态 HUD；捕获流程本身与其聊天栏反馈不受影响")
                    .build()
                .bool(SHOW_TOASTS)
                    .defaultValue(Boolean.valueOf(DEFAULT_SHOW_TOASTS))
                    .label(SHOW_TOASTS)
                    .helper("关闭后放置 / 重命名等反馈不再走界面内 toast，改为聊天栏消息")
                    .build()
                .bool(WELCOME_SHOWN)
                    .defaultValue(Boolean.valueOf(DEFAULT_WELCOME_SHOWN))
                    .label(WELCOME_SHOWN)
                    .helper("一次性捕获提示是否已经显示过；取消勾选可在下次进入世界时再看一次")
                    .build()
                .integer(MAX_BLUEPRINT_BYTES)
                    .defaultValue(Long.valueOf(DEFAULT_MAX_BLUEPRINT_BYTES))
                    .range(MIN_MAX_BLUEPRINT_BYTES, MAX_MAX_BLUEPRINT_BYTES)
                    .label(MAX_BLUEPRINT_BYTES)
                    .helper("本机愿意发送给服务端的蓝图字节上限（" + MIN_MAX_BLUEPRINT_BYTES + "..）。"
                            + "实际生效值取它与服务端 maxQzbpBytes 的更小者，由服务端夹取后回发；"
                            + "服务端上限本身仍只能用 /qz_architect config 修改")
                    .build()
                .integer(SHARD_MAX_ATTEMPTS)
                    .defaultValue(Long.valueOf(ShardRetryPolicy.DEFAULT_MAX_ATTEMPTS))
                    .range(MIN_SHARD_MAX_ATTEMPTS, MAX_SHARD_MAX_ATTEMPTS)
                    .label(SHARD_MAX_ATTEMPTS)
                    .helper("捕获传输的片级重传上限（" + MIN_SHARD_MAX_ATTEMPTS + ".." + MAX_SHARD_MAX_ATTEMPTS
                            + "，默认 " + ShardRetryPolicy.DEFAULT_MAX_ATTEMPTS
                            + "）；用尽仍失败则本次捕获以网络失败收口")
                    .build()
                .integer(SHARD_BACKOFF_MILLIS)
                    .defaultValue(Long.valueOf(ShardRetryPolicy.DEFAULT_BACKOFF_BASE_MILLIS))
                    .range(MIN_SHARD_BACKOFF_MILLIS, MAX_SHARD_BACKOFF_MILLIS)
                    .label(SHARD_BACKOFF_MILLIS)
                    .helper("片级重传的退避基数（毫秒，默认 " + ShardRetryPolicy.DEFAULT_BACKOFF_BASE_MILLIS
                            + "）：第 n 次重试等待 base×2^(n-1)，并封顶在单次超时；0 = 立即重试")
                    .build()
                .integer(SHARD_TIMEOUT_MILLIS)
                    .defaultValue(Long.valueOf(ShardRetryPolicy.DEFAULT_TIMEOUT_MILLIS))
                    .range(MIN_SHARD_TIMEOUT_MILLIS, MAX_SHARD_TIMEOUT_MILLIS)
                    .label(SHARD_TIMEOUT_MILLIS)
                    .helper("片级单次超时（毫秒，默认 " + ShardRetryPolicy.DEFAULT_TIMEOUT_MILLIS
                            + "），同时是退避等待的封顶")
                    .build()
            .endSection()
            .build();
    }

    /**
     * 配置键的全路径（保序，{@code client.<key>}）。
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
