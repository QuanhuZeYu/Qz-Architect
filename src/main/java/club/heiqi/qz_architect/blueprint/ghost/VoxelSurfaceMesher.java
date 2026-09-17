package club.heiqi.qz_architect.blueprint.ghost;

import java.util.BitSet;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.model.CellRange;
import club.heiqi.qz_architect.blueprint.model.CubicCell;

/** 从 cell-local 体素掩码生成诊断或冲突表面。 */
public final class VoxelSurfaceMesher {

    private VoxelSurfaceMesher() {}

    public static GhostMesh mesh(BitSet mask, int validX, int validY, int validZ, int rgb, float alpha) {
        requireSize(validX, "x");
        requireSize(validY, "y");
        requireSize(validZ, "z");
        return mesh(mask, CellRange.of(0, 0, 0, validX, validY, validZ), rgb, alpha);
    }

    /**
     * 只在给定 cell-local 范围内生成表面。
     *
     * <p>范围来自放置作用域（见 {@link club.heiqi.qz_architect.blueprint.placement.ScopedCellRanges}）。
     * 掩码本身仍是整个 cell 的 16³ 位图，范围只决定遍历范围与「相邻格」的判定边界——因此域边界会作为
     * 表面的一部分被画出来，而不是被当成 cell 的实心边界。</p>
     *
     * @param mask  整个 cell 的体素掩码（cell-local 索引）
     * @param range 遍历范围（半开）
     * @param rgb   面色
     * @param alpha 面透明度
     * @return 网格
     */
    public static GhostMesh mesh(BitSet mask, CellRange range, int rgb, float alpha) {
        Objects.requireNonNull(mask, "mask");
        Objects.requireNonNull(range, "range");
        float red = (rgb >> 16 & 255) / 255.0F;
        float green = (rgb >> 8 & 255) / 255.0F;
        float blue = (rgb & 255) / 255.0F;
        GhostMesh.Builder output = GhostMesh.builder();
        for (int y = range.minY(); y < range.maxY(); y++) {
            for (int z = range.minZ(); z < range.maxZ(); z++) {
                for (int x = range.minX(); x < range.maxX(); x++) {
                    if (!occupied(mask, x, y, z, range)) {
                        continue;
                    }
                    if (!occupied(mask, x, y - 1, z, range)) {
                        faceY(output, x, y, z, false, red, green, blue, alpha);
                    }
                    if (!occupied(mask, x, y + 1, z, range)) {
                        faceY(output, x, y + 1, z, true, red, green, blue, alpha);
                    }
                    if (!occupied(mask, x, y, z - 1, range)) {
                        faceZ(output, x, y, z, false, red, green, blue, alpha);
                    }
                    if (!occupied(mask, x, y, z + 1, range)) {
                        faceZ(output, x, y, z + 1, true, red, green, blue, alpha);
                    }
                    if (!occupied(mask, x - 1, y, z, range)) {
                        faceX(output, x, y, z, false, red, green, blue, alpha);
                    }
                    if (!occupied(mask, x + 1, y, z, range)) {
                        faceX(output, x + 1, y, z, true, red, green, blue, alpha);
                    }
                }
            }
        }
        return output.build();
    }

    private static boolean occupied(BitSet mask, int x, int y, int z, CellRange range) {
        return x >= range.minX() && x < range.maxX()
            && y >= range.minY() && y < range.maxY()
            && z >= range.minZ() && z < range.maxZ()
            && mask.get(CubicCell.localIndex(x, y, z));
    }

    private static void faceY(GhostMesh.Builder out, float x, float y, float z, boolean top, float r, float g, float b, float a) {
        if (top) {
            quad(out, x, y, z, x, y, z + 1, x + 1, y, z + 1, x + 1, y, z, r, g, b, a);
        } else {
            quad(out, x, y, z, x + 1, y, z, x + 1, y, z + 1, x, y, z + 1, r, g, b, a);
        }
    }

    private static void faceZ(GhostMesh.Builder out, float x, float y, float z, boolean south, float r, float g, float b, float a) {
        if (south) {
            quad(out, x, y, z, x + 1, y, z, x + 1, y + 1, z, x, y + 1, z, r, g, b, a);
        } else {
            quad(out, x, y, z, x, y + 1, z, x + 1, y + 1, z, x + 1, y, z, r, g, b, a);
        }
    }

    private static void faceX(GhostMesh.Builder out, float x, float y, float z, boolean east, float r, float g, float b, float a) {
        if (east) {
            quad(out, x, y, z, x, y + 1, z, x, y + 1, z + 1, x, y, z + 1, r, g, b, a);
        } else {
            quad(out, x, y, z, x, y, z + 1, x, y + 1, z + 1, x, y + 1, z, r, g, b, a);
        }
    }

    private static void quad(
        GhostMesh.Builder out,
        float x1, float y1, float z1,
        float x2, float y2, float z2,
        float x3, float y3, float z3,
        float x4, float y4, float z4,
        float r, float g, float b, float a) {
        out.vertex(x1, y1, z1, 0, 0, r, g, b, a)
            .vertex(x2, y2, z2, 0, 0, r, g, b, a)
            .vertex(x3, y3, z3, 0, 0, r, g, b, a)
            .vertex(x4, y4, z4, 0, 0, r, g, b, a);
    }

    private static void requireSize(int size, String axis) {
        if (size < 1 || size > CubicCell.EDGE) {
            throw new IllegalArgumentException("Cell " + axis + " size must be between 1 and 16");
        }
    }
}
