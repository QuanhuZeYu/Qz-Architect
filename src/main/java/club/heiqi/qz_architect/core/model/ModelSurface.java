package club.heiqi.qz_architect.core.model;

/** 在宿主线程采集相对地表，随后只读。超出实际采样范围时拒绝猜测高度。 */
public final class ModelSurface implements ModelField {
    private final int x0, z0, width, depth;
    private final int[] heights;

    public ModelSurface(int x0, int z0, int width, int depth, int[] heights) {
        if (width <= 0 || depth <= 0 || (long) width * depth != heights.length) {
            throw new IllegalArgumentException("地表采样尺寸无效");
        }
        this.x0 = x0;
        this.z0 = z0;
        this.width = width;
        this.depth = depth;
        this.heights = heights.clone();
    }

    @Override
    public double value(int x, int y, int z, long index) {
        long dx = (long) x - x0;
        long dz = (long) z - z0;
        if (dx < 0 || dz < 0 || dx >= width || dz >= depth) {
            throw new IllegalArgumentException("格位超出地表采样区：" + x + ", " + z);
        }
        return heights[(int) (dz * width + dx)];
    }
}
