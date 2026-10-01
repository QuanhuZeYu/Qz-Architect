package club.heiqi.qz_architect.blueprint.placement;

import java.io.IOException;

import club.heiqi.qz_architect.blueprint.transform.TransformedDimensions;

/**
 * 放置游标的<b>核心契约</b>：按变换后的线性序给出一格，并给出坐标映射与体积。
 *
 * <p><b>为什么要有它</b>：{@link ScopedPlacementCursor} 是核心类，此前却直接依赖平台实现
 * {@code integration.minecraft.TransformedPlacementCursor}——核心目录里唯一一条「核心 → 平台」依赖。
 * 把契约上提到核心后：① 依赖方向归位（平台实现该接口，而不是核心 import 平台）；② 放置流水线可以用
 * 一个不碰方块注册表的游标驱动，于是「写入 → 校验 → 通知 → 成功」以及回滚、停机这些路径第一次能在
 * 纯 JVM 用例里被驱动（独立审查实测：这些路径上的十余条真实回归此前无任何仓内防线）。</p>
 */
public interface PlacementCursorSource {

    /** @return 变换后的体积（由平台侧语义变换决定） */
    TransformedDimensions getDimensions();

    /** @return 线性序总格数 */
    long getVolume();

    /** 原蓝图索引；未变换的实现天然同构。 */
    default long originalIndex(long linearIndex) { return linearIndex; }

    /** @param linearIndex 线性序下标
     *  @return 该格在本地区域内的 X 坐标 */
    long localX(long linearIndex);

    /** @param linearIndex 线性序下标
     *  @return 该格在本地区域内的 Y 坐标 */
    long localY(long linearIndex);

    /** @param linearIndex 线性序下标
     *  @return 该格在本地区域内的 Z 坐标 */
    long localZ(long linearIndex);

    /**
     * @param linearIndex 线性序下标
     * @return 该格的目标内容
     * @throws IOException 变换或状态解析失败
     */
    PlacementSlot get(long linearIndex) throws IOException;

    /**
     * 读取变换后坐标对应的静态空气事实，不解析内容、组件或平台状态。
     *
     * @param linearIndex 线性序下标
     * @return 蓝图格是否为空
     * @throws IOException 蓝图读取失败
     */
    boolean isEmpty(long linearIndex) throws IOException;
}