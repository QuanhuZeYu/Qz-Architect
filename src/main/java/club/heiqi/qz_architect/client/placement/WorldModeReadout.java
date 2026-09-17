package club.heiqi.qz_architect.client.placement;

import java.util.Locale;

/**
 * 世界内模式的读数文本构建（纯逻辑，可测；不含任何 MC / HUD 依赖）。
 *
 * <p><b>为什么单独抽出来</b>：世界内模式<b>不打开面板</b>，面板上那几行读数（原点 / 尺寸 / 层 / 姿态）
 * 在模式态里全部看不见——玩家会处在"能移动蓝图但不知道把它移到了哪"的状态。本类把这些读数
 * 收敛成一段短文本，交给 HUD 常驻显示。</p>
 *
 * <p><b>为什么文本要短</b>：HUD 是常驻一行，长文本会遮挡视野、也会在窄窗口下被裁切。因此这里只给
 * <b>模式态最需要的三项</b>：锚点坐标、蓝图尺寸、当前层。姿态与相机偏移在面板里仍有，不重复搬上 HUD。</p>
 *
 * <p><b>负坐标的写法</b>：直接给整数（含负号），不做"相对原点"或"补零"之类的美化——
 * 读数的作用是与 F3 坐标对上，改写成别的形式反而不便核对。</p>
 */
public final class WorldModeReadout {

    private WorldModeReadout() {}

    /**
     * 构建读数文本。
     *
     * @param minX       作用域 AABB 最小角 X
     * @param minY       作用域 AABB 最小角 Y
     * @param minZ       作用域 AABB 最小角 Z
     * @param sizeX      蓝图尺寸 X
     * @param sizeY      蓝图尺寸 Y
     * @param sizeZ      蓝图尺寸 Z
     * @param layerText  层读数文本（调用方经语言键拼好）；未分层时传 null 或空串（该段不显示）
     * @return 单行读数文本，形如 {@code (12, 70, -31)  16x8x16  第 2 / 8 层}
     */
    public static String build(
        int minX, int minY, int minZ,
        long sizeX, long sizeY, long sizeZ,
        String layerText) {
        if (sizeX <= 0L || sizeY <= 0L || sizeZ <= 0L) {
            throw new IllegalArgumentException("Blueprint dimensions must be positive");
        }
        StringBuilder text = new StringBuilder(48);
        text.append('(').append(minX).append(", ").append(minY).append(", ").append(minZ).append(')');
        text.append("  ").append(sizeX).append('x').append(sizeY).append('x').append(sizeZ);
        if (layerText != null && !layerText.isEmpty()) {
            text.append("  ").append(layerText);
        }
        return text.toString();
    }

    /**
     * 层读数的<b>与语言无关</b>部分：只产出 {@code 2/8} 这样的数字对。
     *
     * <p>文案（"第 N 层"之类）一律由调用方经语言键拼装——本类不产出任何面向用户的自然语言，
     * 否则中文用户会看到英文、英文用户会看到中文。面板里那条
     * {@code 第 %s / %s 层（%s 轴）} 对 HUD 太长，因此这里只给数字对，由 HUD 套短文案。</p>
     *
     * @param index 当前层下标（0 基）
     * @param count 层总数
     * @return 形如 {@code 2/8}（1 基，便于玩家理解）
     * @throws IllegalArgumentException 下标越界或层数非正
     */
    public static String layerPair(int index, int count) {
        if (count <= 0) {
            throw new IllegalArgumentException("Layer count must be positive");
        }
        if (index < 0 || index >= count) {
            throw new IllegalArgumentException("Layer index " + index + " is outside 0.." + (count - 1));
        }
        return String.format(Locale.ROOT, "%d/%d", Integer.valueOf(index + 1), Integer.valueOf(count));
    }
}
