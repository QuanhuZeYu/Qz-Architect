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
        TOO_MANY_CELLS
    }

    private CaptureSelectionLimits() {}

    /**
     * @param sizeX  选区 X 尺寸（格）
     * @param sizeY  选区 Y 尺寸（格）
     * @param sizeZ  选区 Z 尺寸（格）
     * @param policy 判定所用的解码策略（单人集成服务器时即服务端策略）
     * @return 判定结果；尺寸超限优先于单元数超限（先报更直观的那个）
     */
    public static Verdict check(long sizeX, long sizeY, long sizeZ, BlueprintDecodePolicy policy) {
        Objects.requireNonNull(policy, "policy");
        if (sizeX <= 0L || sizeY <= 0L || sizeZ <= 0L) {
            throw new IllegalArgumentException("Capture selection dimensions must be positive");
        }
        long maxDimension = policy.getMaxDimension();
        if (sizeX > maxDimension || sizeY > maxDimension || sizeZ > maxDimension) {
            return Verdict.TOO_LARGE_DIMENSION;
        }
        return cellCount(sizeX, sizeY, sizeZ) > policy.getMaxCellCount()
            ? Verdict.TOO_MANY_CELLS
            : Verdict.ACCEPTED;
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
