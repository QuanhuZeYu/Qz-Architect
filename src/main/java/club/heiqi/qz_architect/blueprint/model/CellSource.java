package club.heiqi.qz_architect.blueprint.model;

/**
 * 蓝图 cell 的<b>取值契约</b>：有头部、有 cell 数、能按索引取一个 cell。
 *
 * <p><b>存在的理由（内存）</b>：{@link Blueprint} 是<b>全量物化</b>实现——解码时把每个 cell 都建出来
 * 常驻内存（每 cell 4–8 KiB，上限约 16–32 MiB）。而放置与预览的访问是<b>顺序</b>的
 * （线性 positionIndex 推进，复合方块最多看 ±1 格），完全不需要"全部同时在内存"。
 * 把消费方从 {@code Blueprint} 改为本接口之后，就可以换成有界缓存的<b>流式实现</b>
 * （见 {@code blueprint.io.LazyBlueprint}），峰值内存不再随蓝图总体积线性增长。</p>
 *
 * <p><b>访问语义</b>：{@link #getCell(long)} 必须支持随机访问——正交变换会把目标线性序映射回
 * 源 cell 的<b>非顺序</b>次序，因此实现不能假设"只会顺序问"。</p>
 *
 * <p><b>实现必须与访问模式同构（强制）</b>：放置的五阶段各自按「变换后线性序」整体遍历一遍，
 * 而 cell 的存储序与之不同构。**任何"只向前扫、回退就重来"的惰性实现都不适用于放置路径**——
 * 已实测其代价：256×32×256 从 65 ms 放大到 102.5 s/次遍历，纯算术模型复算的扫描格数放大
 * 25 万×–209 万×（详见设计稿 2.9.1「访问模式决定数据结构」）。
 * 换言之：本接口允许随机访问是**为将来按段顺序消费留的**（那时的访问模式是段内顺序、
 * 跨段按需）；在段划分落地之前，放置路径必须用整份物化的 {@link Blueprint}。</p>
 */
public interface CellSource {

    /** @return 蓝图头部（含尺寸与原点） */
    BlueprintHeader getHeader();

    /** @return cell 总数（由头部尺寸派生） */
    long getCellCount();

    /**
     * 取一个 cell。
     *
     * @param cellIndex 0 ≤ index &lt; {@link #getCellCount()}
     * @return 该 cell
     * @throws IndexOutOfBoundsException 索引越界
     * @throws java.io.IOException       实现可能在按需读取时失败（如来源不可读）
     */
    CubicCell getCell(long cellIndex) throws java.io.IOException;
}
