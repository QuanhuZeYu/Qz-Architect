package club.heiqi.qz_architect.blueprint.ghost;

import java.util.BitSet;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.model.CubicCell;

/** 从 cell-local 体素掩码生成诊断或冲突表面。 */
public final class VoxelSurfaceMesher {

    private VoxelSurfaceMesher() {}

    public static GhostMesh mesh(BitSet mask, int validX, int validY, int validZ, int rgb, float alpha) {
        Objects.requireNonNull(mask, "mask");
        requireSize(validX, "x");
        requireSize(validY, "y");
        requireSize(validZ, "z");
        float red = (rgb >> 16 & 255) / 255.0F;
        float green = (rgb >> 8 & 255) / 255.0F;
        float blue = (rgb & 255) / 255.0F;
        GhostMesh.Builder output = GhostMesh.builder();
        for (int y = 0; y < validY; y++) {
            for (int z = 0; z < validZ; z++) {
                for (int x = 0; x < validX; x++) {
                    if (!occupied(mask, x, y, z, validX, validY, validZ)) {
                        continue;
                    }
                    if (!occupied(mask, x, y - 1, z, validX, validY, validZ)) {
                        faceY(output, x, y, z, false, red, green, blue, alpha);
                    }
                    if (!occupied(mask, x, y + 1, z, validX, validY, validZ)) {
                        faceY(output, x, y + 1, z, true, red, green, blue, alpha);
                    }
                    if (!occupied(mask, x, y, z - 1, validX, validY, validZ)) {
                        faceZ(output, x, y, z, false, red, green, blue, alpha);
                    }
                    if (!occupied(mask, x, y, z + 1, validX, validY, validZ)) {
                        faceZ(output, x, y, z + 1, true, red, green, blue, alpha);
                    }
                    if (!occupied(mask, x - 1, y, z, validX, validY, validZ)) {
                        faceX(output, x, y, z, false, red, green, blue, alpha);
                    }
                    if (!occupied(mask, x + 1, y, z, validX, validY, validZ)) {
                        faceX(output, x + 1, y, z, true, red, green, blue, alpha);
                    }
                }
            }
        }
        return output.build();
    }

    private static boolean occupied(BitSet mask, int x, int y, int z, int validX, int validY, int validZ) {
        return x >= 0 && x < validX && y >= 0 && y < validY && z >= 0 && z < validZ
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
