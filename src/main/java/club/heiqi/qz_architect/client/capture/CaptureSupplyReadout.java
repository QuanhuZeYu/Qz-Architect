package club.heiqi.qz_architect.client.capture;

import club.heiqi.qz_architect.network.BlueprintCaptureProtocol.SupplyProgress;
import club.heiqi.qz_architect.network.BlueprintCaptureProtocol.SupplyStage;

/**
 * 区块供给读数的 HUD 文本构建（纯逻辑，可测；不含任何 MC / HUD 依赖）。
 *
 * <p><b>为什么要单独一个类</b>：读数段与占位符参数顺序是<b>四组一一对应</b>的关系
 * （已加载→ready、未加载→waiting、正在加载→loading、共→total），写反一位在屏上只是数字看起来
 * 「有点怪」——玩家不会报 bug，只会以为模组算错了。而这段代码住在 MC 依赖里就永远测不到
 * （第 78 路 F78-6 的同类教训：四条文案键全改成错的值，全仓 643 例零反应）。把语言键与参数顺序
 * 收进本类、经 {@link Text} 端口注入格式化器，纯 JVM 用例即可逐字断言最终文本。</p>
 *
 * <p><b>为什么用端口而不是直接调 {@code I18n}</b>：{@code I18n} 是客户端类，引它就把本类拖回 MC
 * 依赖；端口只有一行，换来的是「参数顺序也被用例钉住」。</p>
 *
 * <p><b>为什么「已生成」与「预计剩余」会整段消失</b>：读数段越多，HUD 那一行越长。没有新生成地形时
 * 「已生成 0 块」是纯噪声，样本不足时「预计剩余 --」只会让人怀疑模组坏了。两段都由本类按条件省略，
 * 而不是由调用方拼一个占位符上去。</p>
 */
public final class CaptureSupplyReadout {

    /** 段落分隔符（与 HUD 既有文案同款：{@code qz_architect.hud.corner1} 用的就是这个）。 */
    private static final String SEPARATOR = " · ";

    private static final String STAGE_READING = "qz_architect.hud.supply_stage.reading";
    private static final String STAGE_GENERATING = "qz_architect.hud.supply_stage.generating";
    private static final String COUNTS = "qz_architect.hud.supply_counts";
    private static final String GENERATED = "qz_architect.hud.supply_generated";
    private static final String ETA = "qz_architect.hud.supply_eta";

    /**
     * 预计剩余所需的最小样本：已推进格数下限与已耗时下限。
     *
     * <p>两者都不满足就不给读数——前几格里「已读 1 格用了 0.2 秒」外推出来的剩余时间在 GTNH 上
     * 会离谱到荒谬（首个区块要生成、后面多是读盘），给一个错数比不给更糟。</p>
     */
    private static final long ETA_MIN_CELLS = 8L;
    private static final long ETA_MIN_ELAPSED_MILLIS = 2000L;

    private CaptureSupplyReadout() {}

    /**
     * 语言键格式化端口（生产实现是 {@code ClientFeedback::describe}——全仓唯一的 {@code I18n.format}
     * 调用点，见该类注释；用例注入记录器）。
     */
    public interface Text {

        /**
         * @param key       语言键
         * @param arguments 占位符参数（顺序即文案里的 {@code %s} 顺序）
         * @return 已本地化的文本
         */
        String format(String key, Object... arguments);
    }

    /**
     * 构建 HUD 读数行。
     *
     * @param progress      供给进度
     * @param elapsedMillis 本次捕获已耗时（毫秒，用于预计剩余）
     * @param text          语言键格式化端口
     * @return 单行读数文本
     */
    public static String line(SupplyProgress progress, long elapsedMillis, Text text) {
        if (progress == null) {
            throw new IllegalArgumentException("Supply progress must not be null");
        }
        if (text == null) {
            throw new IllegalArgumentException("Text port must not be null");
        }
        StringBuilder line = new StringBuilder(96);
        append(line, text.format(stageKey(progress.getStage())));
        append(line, text.format(
            COUNTS,
            Long.valueOf(progress.getReady()),
            Long.valueOf(progress.getWaiting()),
            Long.valueOf(progress.getLoading()),
            Long.valueOf(progress.getTotal())));
        if (progress.getGeneratedChunks() > 0L) {
            append(line, text.format(GENERATED, Long.valueOf(progress.getGeneratedChunks())));
        }
        long etaSeconds = etaSeconds(elapsedMillis, progress.getCellsDone(), progress.getCellsTotal());
        if (etaSeconds >= 0L) {
            append(line, text.format(ETA, Long.valueOf(etaSeconds)));
        }
        return line.toString();
    }

    /**
     * 阶段读数 → 语言键。
     *
     * <p>逐个列全而不是 default 兜底：新增阶段时编译器不会提醒，但这条 switch 会让审查与用例看得见。</p>
     *
     * @param stage 阶段
     * @return 语言键
     */
    public static String stageKey(SupplyStage stage) {
        switch (stage) {
            case READING_EXISTING:
                return STAGE_READING;
            case GENERATING:
                return STAGE_GENERATING;
            default:
                throw new IllegalArgumentException("Unhandled capture supply stage: " + stage);
        }
    }

    /**
     * 预计剩余秒数。
     *
     * <p>口径是<b>按已读格数的平均速率外推</b>，不是按区块列数：格数是唯一单调且与耗时同量纲的读数
     * （区块列会因 Y 层回访而重复加载，拿它算速率会高估速度）。</p>
     *
     * <p><b>不足一秒也返回 -1（整段省略）</b>：第 79 路 F79-7 实测，旧实现在剩余不足 1000 ms 时返回 0，
     * 于是最后一格附近 HUD 会连续几秒显示「预计剩余 0 秒」——一个又长又没信息量的读数，比不显示更糟。</p>
     *
     * @param elapsedMillis 已耗时
     * @param cellsDone     已编码格数
     * @param cellsTotal    总格数
     * @return 预计剩余秒数（≥ 1）；样本不足、已经读完或不足一秒时为 -1（调用方据此整段省略）
     */
    public static long etaSeconds(long elapsedMillis, long cellsDone, long cellsTotal) {
        if (cellsDone < ETA_MIN_CELLS
            || elapsedMillis < ETA_MIN_ELAPSED_MILLIS
            || cellsTotal <= cellsDone) {
            return -1L;
        }
        long remainingCells = cellsTotal - cellsDone;
        // 先乘后除：毫秒 × 格数在 long 里到不了溢出量级（世界体积上限 ~10^15），而先除会把速率抹成 0
        long remainingMillis = (long) Math.ceil((double) remainingCells * (double) elapsedMillis / (double) cellsDone);
        long seconds = remainingMillis / 1000L;
        return seconds <= 0L ? -1L : seconds;
    }

    /** 段落为空则整段省略——分隔符不得落在行首或行尾。 */
    private static void append(StringBuilder line, String segment) {
        if (segment == null || segment.isEmpty()) {
            return;
        }
        if (line.length() > 0) {
            line.append(SEPARATOR);
        }
        line.append(segment);
    }
}
