package club.heiqi.qz_architect.core.model;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;

/** 在宿主线程采集相对地表，随后只读。超出实际采样范围时拒绝猜测高度。 */
public final class ModelSurface implements ModelField {
    public static final int MAX_CELLS = 65536;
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

    void write(DataOutput out) throws IOException {
        if (heights.length > MAX_CELLS) throw new IOException("地表快照超出上限");
        out.writeInt(x0);
        out.writeInt(z0);
        out.writeInt(width);
        out.writeInt(depth);
        for (int value : heights) out.writeInt(value);
    }

    static ModelSurface read(DataInput in) throws IOException {
        int x = in.readInt();
        int z = in.readInt();
        int width = in.readInt();
        int depth = in.readInt();
        if (width < 1 || depth < 1 || (long) width * depth > MAX_CELLS) throw new IOException("地表快照尺寸无效");
        int[] values = new int[width * depth];
        for (int i = 0; i < values.length; i++) values[i] = in.readInt();
        return new ModelSurface(x, z, width, depth, values);
    }

    @Override
    public double value(int x, int y, int z, long index) {
        return height(x, z);
    }

    int height(int x, int z) {
        long dx = (long) x - x0;
        long dz = (long) z - z0;
        if (dx < 0 || dz < 0 || dx >= width || dz >= depth) {
            throw new IllegalArgumentException("格位超出地表采样区：" + x + ", " + z);
        }
        return heights[(int) (dz * width + dx)];
    }
}
