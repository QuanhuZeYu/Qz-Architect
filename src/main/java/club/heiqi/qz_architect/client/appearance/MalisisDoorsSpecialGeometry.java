package club.heiqi.qz_architect.client.appearance;

import net.minecraft.util.IIcon;

/** 特殊模型的数值几何操作，输入由调用方提供，输出写入独立网格。 */
final class MalisisDoorsSpecialGeometry {

    private MalisisDoorsSpecialGeometry() {}

    /** 与 Malisis Shape 一样按调用顺序右乘，旋转中心由调用方显式给出。 */
    static final class Matrix {

        final double[] values = { 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0 };

        Matrix translate(double x, double y, double z) {
            for (int row = 0; row < 3; row++) {
                int i = row * 4;
                values[i + 3] += values[i] * x + values[i + 1] * y + values[i + 2] * z;
            }
            return this;
        }

        Matrix rotateY(double degrees) {
            double angle = Math.toRadians(degrees), c = Math.cos(angle), s = Math.sin(angle);
            for (int row = 0; row < 3; row++) {
                int i = row * 4;
                double x = values[i], z = values[i + 2];
                values[i] = x * c - z * s;
                values[i + 2] = x * s + z * c;
            }
            return this;
        }

        Matrix rotateZ(double degrees) {
            double angle = Math.toRadians(degrees), c = Math.cos(angle), s = Math.sin(angle);
            for (int row = 0; row < 3; row++) {
                int i = row * 4;
                double x = values[i], y = values[i + 1];
                values[i] = x * c + y * s;
                values[i + 1] = -x * s + y * c;
            }
            return this;
        }

        Matrix scale(double factor) {
            for (int row = 0; row < 3; row++) for (int col = 0; col < 3; col++) values[row * 4 + col] *= factor;
            return this;
        }
    }

    static AppearanceMesh alpha(AppearanceMesh mesh, double alpha) {
        AppearanceMesh.Builder out = AppearanceMesh.builder();
        for (int v = 0; v < mesh.getVertexCount(); v++) {
            out.vertex(
                mesh.get(v, 0),
                mesh.get(v, 1),
                mesh.get(v, 2),
                mesh.get(v, 3),
                mesh.get(v, 4),
                mesh.get(v, 5),
                mesh.get(v, 6),
                mesh.get(v, 7),
                (float) (mesh.get(v, 8) * alpha));
        }
        return out.build();
    }

    /** 力场按当前格切片，每格最多一个双面平面，纹理周期跨格连续。 */
    static void forcefield(AppearanceMesh.Builder out, IIcon icon, int axis, double fixed, double u0, double v0,
        double u1, double v1, double textureU0, double textureV0, double textureU1, double textureV1,
        boolean rotateTexture) {
        double[] us = { u0, u1, u1, u0 }, vs = { v0, v0, v1, v1 };
        double[] tu = { textureU0, textureU1, textureU1, textureU0 };
        double[] tv = { textureV0, textureV0, textureV1, textureV1 };
        double shiftU = Math.floor((rotateTexture ? -textureV0 - textureV1 : textureU0 + textureU1) / 2);
        double shiftV = Math.floor((rotateTexture ? textureU0 + textureU1 : textureV0 + textureV1) / 2);
        for (int back = 0; back < 2; back++) for (int corner = 0; corner < 4; corner++) {
            int i = back == 0 ? corner : 3 - corner;
            double x = axis == 0 ? fixed : us[i];
            double y = axis == 1 ? fixed : vs[i];
            double z = axis == 2 ? fixed : axis == 0 ? us[i] : vs[i];
            double u = (rotateTexture ? -tv[i] : tu[i]) - shiftU;
            double v = (rotateTexture ? tu[i] : tv[i]) - shiftV;
            out.vertex(
                (float) x,
                (float) y,
                (float) z,
                icon.getInterpolatedU(u * 16),
                icon.getInterpolatedV(v * 16),
                1,
                1,
                1,
                50F / 255F);
        }
    }
}
