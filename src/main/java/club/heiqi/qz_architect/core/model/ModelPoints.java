package club.heiqi.qz_architect.core.model;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;

/** 保留生成顺序和重复点。只存坐标，实例的选择和旋转在消费点集时计算。 */
public final class ModelPoints {

    public static final int MAX_POINTS = 65_536;

    private int[] coordinates;
    private int size;

    private ModelPoints(int capacity) {
        if (capacity < 0 || capacity > MAX_POINTS) {
            throw new IllegalArgumentException("点数超出范围");
        }
        coordinates = new int[capacity * 3];
    }

    public int size() {
        return size;
    }

    public int x(int index) {
        return coordinates[offset(index)];
    }

    public int y(int index) {
        return coordinates[offset(index) + 1];
    }

    public int z(int index) {
        return coordinates[offset(index) + 2];
    }

    private int offset(int index) {
        if (index < 0 || index >= size) {
            throw new IndexOutOfBoundsException("点序号越界");
        }
        return index * 3;
    }

    private void add(int x, int y, int z) {
        if (size == MAX_POINTS) {
            throw new IllegalArgumentException("点集超过上限：" + MAX_POINTS);
        }
        int offset = size * 3;
        if (offset == coordinates.length) {
            coordinates = Arrays.copyOf(coordinates, Math.min(MAX_POINTS * 3, Math.max(3, offset * 2)));
        }
        coordinates[offset] = x;
        coordinates[offset + 1] = y;
        coordinates[offset + 2] = z;
        size++;
    }

    public static ModelPoints grid(int nx, int nz, int stepX, int stepZ) {
        if (nx < 1 || nz < 1 || (long) nx * nz > MAX_POINTS) {
            throw new IllegalArgumentException("网格点数应在 1 到 " + MAX_POINTS + " 之间");
        }
        ModelPoints result = new ModelPoints(nx * nz);
        for (int z = 0; z < nz; z++) {
            for (int x = 0; x < nx; x++) {
                result.add(Math.multiplyExact(x, stepX), 0, Math.multiplyExact(z, stepZ));
            }
        }
        return result;
    }

    /** 从正 X 轴起，沿世界 Y 轴右手正向分布；取整后仍保留原点序。 */
    public static ModelPoints ring(int radius, int count) {
        if (radius < 0) {
            throw new IllegalArgumentException("圆环半径不能为负数");
        }
        ModelPoints result = new ModelPoints(count);
        for (int i = 0; i < count; i++) {
            double angle = i * 2.0 * Math.PI / count;
            int x = Geometry.integer(radius * StrictMath.cos(angle));
            int z = Geometry.integer(-radius * StrictMath.sin(angle));
            result.add(x, 0, z);
        }
        return result;
    }

    /** 只记录部分洗牌中被替换的下标。即使抽满整个区域也恰好抽 count 次。 */
    public static ModelPoints scatter(int width, int depth, int count, int seed) {
        long remaining = (long) width * depth;
        if (width <= 0 || depth <= 0 || count > remaining) {
            throw new IllegalArgumentException("散布区域不足或尺寸无效");
        }
        ModelPoints result = new ModelPoints(count);
        SplittableRandom random = new SplittableRandom(seed);
        Map<Long, Long> swaps = new HashMap<>();
        for (int i = 0; i < count; i++) {
            long pick = random.nextLong(remaining);
            long cell = swaps.getOrDefault(pick, pick);
            result.add((int) (cell % width), 0, (int) (cell / width));
            remaining--;
            if (pick != remaining) {
                swaps.put(pick, swaps.getOrDefault(remaining, remaining));
            }
            swaps.remove(remaining);
        }
        return result;
    }

    public ModelPoints offset(ModelField dx, ModelField dy, ModelField dz) {
        ModelPoints result = new ModelPoints(size);
        for (int i = 0; i < size; i++) {
            int x = x(i);
            int y = y(i);
            int z = z(i);
            result.add(Math.addExact(x, Geometry.integer(dx.value(x, y, z, i))),
                Math.addExact(y, Geometry.integer(dy.value(x, y, z, i))),
                Math.addExact(z, Geometry.integer(dz.value(x, y, z, i))));
        }
        return result;
    }

    /** 选择字段用输入序号；下游读取筛选后连续的新序号。 */
    public ModelPoints filter(ModelField selection) {
        ModelPoints result = new ModelPoints(Math.min(16, size));
        for (int i = 0; i < size; i++) {
            int x = x(i);
            int y = y(i);
            int z = z(i);
            if (selection.value(x, y, z, i) != 0) {
                result.add(x, y, z);
            }
        }
        return result;
    }

    /** 沿三维折线累计弧长，落在拐点时沿入段左偏；竖直段不作水平偏移。 */
    public static ModelPoints path(List<long[]> points, int spacing, int side) {
        if (spacing < 1 || points.size() > MAX_POINTS) {
            throw new IllegalArgumentException("路径采样间距或点数无效");
        }
        ModelPoints result = new ModelPoints(16);
        long[] previous = null;
        double next = 0;
        for (long[] point : points) {
            if (point == null || point.length < 3) {
                throw new IllegalArgumentException("路径点缺少坐标");
            }
            int x = Math.toIntExact(point[0]);
            int y = Math.toIntExact(point[1]);
            int z = Math.toIntExact(point[2]);
            if (previous != null) {
                next = result.segment(previous, x, y, z, next, spacing, side);
            }
            previous = point;
        }
        if (previous != null && result.size == 0) {
            result.add((int) previous[0], (int) previous[1], (int) previous[2]);
        }
        return result;
    }

    private double segment(long[] start, int x, int y, int z, double next, int spacing, int side) {
        double dx = x - start[0];
        double dy = y - start[1];
        double dz = z - start[2];
        double horizontal = Math.hypot(dx, dz);
        double length = Math.hypot(horizontal, dy);
        if (length == 0) {
            return next;
        }
        double scale = horizontal == 0 ? 0 : side / horizontal;
        while (next <= length) {
            double t = next / length;
            add(Math.toIntExact(Math.round(start[0] + dx * t + dz * scale)),
                Math.toIntExact(Math.round(start[1] + dy * t)),
                Math.toIntExact(Math.round(start[2] + dz * t - dx * scale)));
            next += spacing;
        }
        return next - length;
    }
}
