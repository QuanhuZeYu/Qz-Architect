package club.heiqi.qz_architect.client;

import java.nio.FloatBuffer;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;

/** 自有 backend 的可见性判断；每帧读取宿主当前矩阵，坐标与分区绘制同为相机相对空间。 */
final class PreviewFrustum {

    private final FloatBuffer projection = BufferUtils.createFloatBuffer(16),
        modelview = BufferUtils.createFloatBuffer(16);
    private final double[] clip = new double[16], planes = new double[24];
    boolean ready;

    void capture() {
        ready = true;
        projection.clear();
        modelview.clear();
        GL11.glGetFloat(GL11.GL_PROJECTION_MATRIX, projection);
        GL11.glGetFloat(GL11.GL_MODELVIEW_MATRIX, modelview);
        // OpenGL列主序：先应用modelview，再应用projection。
        for (int column = 0; column < 4; column++) for (int row = 0; row < 4; row++) {
            double value = 0;
            for (int k = 0; k < 4; k++) value += (double) projection.get(k * 4 + row) * modelview.get(column * 4 + k);
            clip[column * 4 + row] = value;
        }
        for (int axis = 0; axis < 3; axis++) for (int side = 0; side < 2; side++)
            for (int column = 0; column < 4; column++) planes[(axis * 2 + side) * 4 + column] = clip[column * 4 + 3]
                + (side == 0 ? 1 : -1) * clip[column * 4 + axis];
    }

    boolean intersects(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        for (int plane = 0; plane < 6; plane++) {
            int i = plane * 4;
            double a = planes[i], b = planes[i + 1], c = planes[i + 2], d = planes[i + 3];
            double value = a * (a < 0 ? minX : maxX) + b * (b < 0 ? minY : maxY) + c * (c < 0 ? minZ : maxZ) + d;
            // 矩阵来自 float；边界容差随平面系数缩放，稳定视锥边缘裁决。
            double tolerance = (Math.abs(a) + Math.abs(b) + Math.abs(c) + Math.abs(d)) * 1e-6;
            if (value < -tolerance) return false;
        }
        return true;
    }
}
