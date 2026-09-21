package club.heiqi.qz_architect.blueprint.placement;

import java.io.IOException;

/**
 * <b>有限装配组端口</b>（与 {@link PlacementCursorSource} 同族，零平台类型）：向核心提供「该格在目标
 * （变换后）局部坐标下的伙伴偏移」，以及「该格是否是规范锚点」。
 *
 * <p>实现落在 {@code integration.minecraft.TransformedPlacementCursor}——它是唯一同时掌握源配对信息、
 * 正交变换与目标坐标的一方。核心不写 MC 方块类名单（Q14 的显式 kind 白名单在平台侧完成）。</p>
 *
 * <p><b>裁域后完整性不由本端口判</b>：端口只回答偏移；「伙伴是否落在 {@link PlacementScope} 内」由
 * {@link ScopedPlacementCursor} 判定（它掌握作用域与域内映射）。</p>
 */
public interface PlacementGroupSource {

    /**
     * @param targetLinearIndex 变换后（目标）全量线性序下标，即 {@link PlacementCursorSource} 的索引
     * @return 该格在目标局部坐标下相对其伙伴的偏移；不是有限装配组成员时返回 null
     * @throws IOException 源蓝图读取或状态解析失败
     */
    int[] targetPartnerOffset(long targetLinearIndex) throws IOException;

    /**
     * @param targetLinearIndex 变换后（目标）全量线性序下标
     * @return 该格是否是所在有限组的规范锚点（下半 / 脚部，{@code metadata & 8 == 0}）
     * @throws IOException 源蓝图读取或状态解析失败
     */
    boolean isCanonicalAnchor(long targetLinearIndex) throws IOException;
}
