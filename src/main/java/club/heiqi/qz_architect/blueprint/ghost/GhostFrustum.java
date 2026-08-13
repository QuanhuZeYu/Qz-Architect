package club.heiqi.qz_architect.blueprint.ghost;

/** 从 column-major model-view/projection matrix 提取的纯数据六平面视锥。 */
public final class GhostFrustum {

    private final float[][] planes = new float[6][4];
    private final float[] clip = new float[16];

    private GhostFrustum() {}

    public static GhostFrustum from(float[] modelView, float[] projection) {
        return new GhostFrustum().update(modelView, projection);
    }

    public GhostFrustum update(float[] modelView, float[] projection) {
        requireMatrix(modelView, "modelView");
        requireMatrix(projection, "projection");
        for (int column = 0; column < 4; column++) {
            for (int row = 0; row < 4; row++) {
                clip[column * 4 + row] = projection[row] * modelView[column * 4]
                    + projection[4 + row] * modelView[column * 4 + 1]
                    + projection[8 + row] * modelView[column * 4 + 2]
                    + projection[12 + row] * modelView[column * 4 + 3];
            }
        }
        set(0, clip[3] - clip[0], clip[7] - clip[4], clip[11] - clip[8], clip[15] - clip[12]);
        set(1, clip[3] + clip[0], clip[7] + clip[4], clip[11] + clip[8], clip[15] + clip[12]);
        set(2, clip[3] + clip[1], clip[7] + clip[5], clip[11] + clip[9], clip[15] + clip[13]);
        set(3, clip[3] - clip[1], clip[7] - clip[5], clip[11] - clip[9], clip[15] - clip[13]);
        set(4, clip[3] - clip[2], clip[7] - clip[6], clip[11] - clip[10], clip[15] - clip[14]);
        set(5, clip[3] + clip[2], clip[7] + clip[6], clip[11] + clip[10], clip[15] + clip[14]);
        return this;
    }

    public boolean intersects(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        if (minX > maxX || minY > maxY || minZ > maxZ) {
            throw new IllegalArgumentException("Ghost AABB minimum must not exceed maximum");
        }
        for (float[] plane : planes) {
            double x = plane[0] >= 0.0F ? maxX : minX;
            double y = plane[1] >= 0.0F ? maxY : minY;
            double z = plane[2] >= 0.0F ? maxZ : minZ;
            if (plane[0] * x + plane[1] * y + plane[2] * z + plane[3] < 0.0D) {
                return false;
            }
        }
        return true;
    }

    private void set(int index, float a, float b, float c, float d) {
        float length = (float) Math.sqrt(a * a + b * b + c * c);
        if (length == 0.0F) {
            throw new IllegalArgumentException("Ghost frustum contains a degenerate plane");
        }
        planes[index][0] = a / length;
        planes[index][1] = b / length;
        planes[index][2] = c / length;
        planes[index][3] = d / length;
    }

    private static void requireMatrix(float[] matrix, String name) {
        if (matrix == null || matrix.length != 16) {
            throw new IllegalArgumentException(name + " must contain 16 floats");
        }
    }
}
