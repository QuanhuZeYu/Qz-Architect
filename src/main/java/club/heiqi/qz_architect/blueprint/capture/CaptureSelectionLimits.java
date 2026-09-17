package club.heiqi.qz_architect.blueprint.capture;

import java.util.Objects;

import club.heiqi.qz_architect.blueprint.io.BlueprintDecodePolicy;
import club.heiqi.qz_architect.blueprint.model.CubicCell;

/**
 * 捕获选区的受理期预检：按给定解码策略判断「这份蓝图将来能不能被接受」。
 *
 * <p>捕获侧此前没有任何尺寸 / 体积约束——解码限额只存在于读入侧（{@code QzbpBinaryCodec}）。于是一个
 * 超大选区可以照常进入预览、命名、采样、落盘，产出的蓝图在放置时必定被服务端按
 * {@code BLUEPRINT_TOO_LARGE} 拒绝：用户白等一轮采样，磁盘上还留一份永远放不下的文件。</p>
 *
 * <p>判定口径与解码侧同源：单轴尺寸对 {@code maxDimension}，派生 cell 数（16³ 单元计数，末列不足 16
 * 也算一个单元）对 {@code maxCellCount}。</p>
 */
public final class CaptureSelectionLimits {

    /** 选区与解码策略的关系。 */
    public enum Verdict {
        /** 通过：按该策略可以被解码。 */
        ACCEPTED,
        /** 单轴尺寸超出上限。 */
        TOO_LARGE_DIMENSION,
        /** 派生 cell 数超出上限。 */
        TOO_MANY_CELLS,
        /** 字节下界超出上限。 */
        TOO_MANY_BYTES
    }

    /**
     * 每个 16³ 单元至少需要的字节数。
     *
     * <p>qzbp 不压缩，每个单元固定写 {@link CubicCell#VOLUME} 个 palette id，每个 id 的 VarInt 至少
     * 1 字节——因此这是**下界**：下界就超限时必然超限，可以安全拒绝。</p>
     */
    public static final long MIN_BYTES_PER_CELL = CubicCell.VOLUME;

    private CaptureSelectionLimits() {}

    /**
     * @param sizeX        选区 X 尺寸（格）
     * @param sizeY        选区 Y 尺寸（格）
     * @param sizeZ        选区 Z 尺寸（格）
     * @param maxQzbpBytes 字节上限；{@code <= 0} 表示「上限未知 / 不可用」，此时不判字节
     * @param policy       判定所用的解码策略；{@link BlueprintDecodePolicy#permissive()} 表示
     *                     「尺寸与单元上限未知」——只判字节
     * @return 判定结果；先报尺寸、再报单元数、最后报字节
     */
    public static Verdict check(
        long sizeX, long sizeY, long sizeZ, long maxQzbpBytes, BlueprintDecodePolicy policy) {
        Objects.requireNonNull(policy, "policy");
        if (sizeX <= 0L || sizeY <= 0L || sizeZ <= 0L) {
            throw new IllegalArgumentException("Capture selection dimensions must be positive");
        }
        long maxDimension = policy.getMaxDimension();
        if (sizeX > maxDimension || sizeY > maxDimension || sizeZ > maxDimension) {
            return Verdict.TOO_LARGE_DIMENSION;
        }
        long cells = cellCount(sizeX, sizeY, sizeZ);
        if (cells > policy.getMaxCellCount()) {
            return Verdict.TOO_MANY_CELLS;
        }
        // 字节上限与尺寸 / 单元上限来自**不同的键**，彼此可能矛盾：默认 16 MiB 恰好等于 4096 个单元
        // 的字节下界，再叠加 header / palette / TE 必然越界。所以单元数过关后仍要按字节再判一次，
        // 否则预检放行的选区照样会被放置受理拒掉——「白采样」只解决了一半。
        return maxQzbpBytes > 0L && minimumBytes(cells) > maxQzbpBytes
            ? Verdict.TOO_MANY_BYTES
            : Verdict.ACCEPTED;
    }

    /** @return 该单元数对应的 qzbp 字节下界（溢出饱和） */
    public static long minimumBytes(long cells) {
        try {
            return Math.multiplyExact(cells, MIN_BYTES_PER_CELL);
        } catch (ArithmeticException overflow) {
            return Long.MAX_VALUE;
        }
    }

    /** @return 三轴中最大的尺寸（用于把超限值报给用户） */
    public static long largestDimension(long sizeX, long sizeY, long sizeZ) {
        return Math.max(sizeX, Math.max(sizeY, sizeZ));
    }

    /**
     * @return 派生 cell 数，与 {@code BlueprintHeader} 同口径（末列不足 16 也算一个单元）；
     *         放宽上限后可能溢出，溢出按「超限」处理
     */
    public static long cellCount(long sizeX, long sizeY, long sizeZ) {
        try {
            return Math.multiplyExact(
                Math.multiplyExact(cells(sizeX), cells(sizeY)), cells(sizeZ));
        } catch (ArithmeticException overflow) {
            return Long.MAX_VALUE;
        }
    }

    private static long cells(long size) {
        return (size - 1L) / CubicCell.EDGE + 1L;
    }
}
