package club.heiqi.qz_architect.blueprint.model;

/**
 * 蓝图定义的取值契约：头部、cell 数与按索引随机访问，不依赖平台。
 *
 * <p>本接口只定义完整 cell 的读取，不授予已验证或不可变身份；Dense 捕获可观察活来源，
 * BUILD 则依赖已经验证的不可变来源。</p>
 *
 * <p>Blueprint 提供全量物化；BUILD 使用 IndexedBlueprint，在完整输入校验之后通过分页索引
 * 与有界 cell 缓存读取。正交变换、有限组伙伴及层序访问均可能回跳，实现不得回退后从头重扫。
 * 按需来源的资源归其显式租约所有者管理；内联 QZBP 字节仍驻内存，不承诺整体内存恒定。</p>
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
