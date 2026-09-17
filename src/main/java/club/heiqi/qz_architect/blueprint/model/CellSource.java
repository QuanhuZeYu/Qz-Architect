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
 * 源 cell 的<b>非顺序</b>次序，因此实现不能假设"只会顺序问"。允许实现为此付出"重扫"代价，
 * 但必须自己保证内存有界。</p>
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
