package club.heiqi.qz_architect.blueprint.placement;

import java.util.Iterator;
import java.util.NoSuchElementException;
import java.util.Objects;

/**
 * 完整世界范围的轴向层片序。先走完一个逻辑层的所有 16³ 段交集，再进入下一层。
 * 每片只在所选轴上厚一格；执行器可以复用 WorldSegment 的格序与六相位安装。
 * 只保留常量规模的几何参数，不预建片表，也不保存已访问格或层的集合。
 */
public final class LayerSliceGrid implements Iterable<WorldSegment> {

    private final PlacementBounds bounds;
    private final LayerOrder order;
    private final int minSegX;
    private final int minSegY;
    private final int minSegZ;
    private final long countX;
    private final long countY;
    private final long countZ;
    private final long layers;
    private final long slicesPerLayer;
    private final long slices;
    private final int shift;

    public LayerSliceGrid(PlacementBounds bounds, LayerOrder order) {
        this(bounds, order, false);
    }

    /** 低驻留配置用单格工作片，任一有限组闭包只需两列；否则使用段与薄层的交集。 */
    public LayerSliceGrid(PlacementBounds bounds, LayerOrder order, boolean singleCell) {
        shift = singleCell ? 0 : 4;
        this.bounds = Objects.requireNonNull(bounds, "bounds");
        this.order = Objects.requireNonNull(order, "order");
        minSegX = bounds.minX() >> shift;
        minSegY = bounds.minY() >> shift;
        minSegZ = bounds.minZ() >> shift;
        countX = (long) (bounds.maxX() >> shift) - minSegX + 1L;
        countY = (long) (bounds.maxY() >> shift) - minSegY + 1L;
        countZ = (long) (bounds.maxZ() >> shift) - minSegZ + 1L;
        if (order.getAxis() == PlacementScope.AXIS_X) {
            layers = bounds.sizeX();
            slicesPerLayer = Math.multiplyExact(countZ, countY);
        } else if (order.getAxis() == PlacementScope.AXIS_Y) {
            layers = bounds.sizeY();
            slicesPerLayer = Math.multiplyExact(countZ, countX);
        } else {
            layers = bounds.sizeZ();
            slicesPerLayer = Math.multiplyExact(countX, countY);
        }
        slices = Math.multiplyExact(layers, slicesPerLayer);
    }

    public PlacementBounds bounds() { return bounds; }
    public LayerOrder order() { return order; }
    public long layerCount() { return layers; }
    public long sliceCount() { return slices; }
    public long slicesPerLayer() { return slicesPerLayer; }

    /** 推进序中的层号，从零开始；不是蓝图局部坐标。 */
    public long layerOrdinal(long sliceOrdinal) {
        requireSlice(sliceOrdinal);
        return sliceOrdinal / slicesPerLayer;
    }

    /** 当前层在所选世界轴上的实际坐标；下降方向从最大坐标开始。 */
    public int layerCoordinate(long sliceOrdinal) {
        long index = layerOrdinal(sliceOrdinal);
        int minimum = axisValue(bounds.minX(), bounds.minY(), bounds.minZ());
        long offset = order.getDirection() == LayerOrder.Direction.ASCENDING ? index : layers - 1L - index;
        return Math.toIntExact((long) minimum + offset);
    }

    public WorldSegment slice(long sliceOrdinal) {
        int coordinate = layerCoordinate(sliceOrdinal);
        long within = sliceOrdinal % slicesPerLayer;
        int sx = minSegX;
        int sy = minSegY;
        int sz = minSegZ;
        int x = bounds.minX();
        int y = bounds.minY();
        int z = bounds.minZ();
        long dx = bounds.sizeX();
        long dy = bounds.sizeY();
        long dz = bounds.sizeZ();
        if (order.getAxis() == PlacementScope.AXIS_X) {
            sx = coordinate >> shift;
            sy += (int) (within % countY);
            sz += (int) (within / countY);
            x = coordinate;
            dx = 1L;
        } else if (order.getAxis() == PlacementScope.AXIS_Y) {
            sx += (int) (within % countX);
            sy = coordinate >> shift;
            sz += (int) (within / countX);
            y = coordinate;
            dy = 1L;
        } else {
            sx += (int) (within / countY);
            sy += (int) (within % countY);
            sz = coordinate >> shift;
            z = coordinate;
            dz = 1L;
        }
        int edge = 1 << shift;
        int minX = Math.max(x, sx << shift);
        int minY = Math.max(y, sy << shift);
        int minZ = Math.max(z, sz << shift);
        long sizeX = Math.min((long) x + dx, ((long) sx << shift) + edge) - minX;
        long sizeY = Math.min((long) y + dy, ((long) sy << shift) + edge) - minY;
        long sizeZ = Math.min((long) z + dz, ((long) sz << shift) + edge) - minZ;
        return WorldSegment.clipped(minX >> 4, minY >> 4, minZ >> 4,
            PlacementBounds.at(minX, minY, minZ, sizeX, sizeY, sizeZ));
    }

    /** 有效目标坐标所属的唯一层片，供有限组裁决最早归属；没有全域 visited 表。 */
    public long sliceOrdinalOf(int x, int y, int z) {
        requirePoint(x, y, z);
        long layer = (long) axisValue(x, y, z) - axisValue(bounds.minX(), bounds.minY(), bounds.minZ());
        if (order.getDirection() == LayerOrder.Direction.DESCENDING) layer = layers - 1L - layer;
        long sx = (long) (x >> shift) - minSegX;
        long sy = (long) (y >> shift) - minSegY;
        long sz = (long) (z >> shift) - minSegZ;
        long within;
        if (order.getAxis() == PlacementScope.AXIS_X) within = sz * countY + sy;
        else if (order.getAxis() == PlacementScope.AXIS_Y) within = sz * countX + sx;
        else within = sx * countY + sy;
        return layer * slicesPerLayer + within;
    }

    /** 几何访问顺序：层片优先，其次复用片内 y/z/x 格序；成本所有者不由此改写。 */
    public int compare(int ax, int ay, int az, int bx, int by, int bz) {
        int compared = Long.compare(sliceOrdinalOf(ax, ay, az), sliceOrdinalOf(bx, by, bz));
        if (compared == 0) compared = Integer.compare(ay, by);
        if (compared == 0) compared = Integer.compare(az, bz);
        if (compared == 0) compared = Integer.compare(ax, bx);
        return compared;
    }

    @Override
    public Iterator<WorldSegment> iterator() {
        return new Iterator<WorldSegment>() {
            private long next;
            @Override public boolean hasNext() { return next < slices; }
            @Override public WorldSegment next() {
                if (!hasNext()) throw new NoSuchElementException();
                return slice(next++);
            }
        };
    }

    private int axisValue(int x, int y, int z) {
        return order.getAxis() == PlacementScope.AXIS_X ? x : order.getAxis() == PlacementScope.AXIS_Y ? y : z;
    }

    private void requireSlice(long ordinal) {
        if (ordinal < 0L || ordinal >= slices) throw new IndexOutOfBoundsException("Layer slice ordinal: " + ordinal);
    }

    private void requirePoint(int x, int y, int z) {
        if (x < bounds.minX() || x > bounds.maxX() || y < bounds.minY() || y > bounds.maxY()
            || z < bounds.minZ() || z > bounds.maxZ()) {
            throw new IndexOutOfBoundsException("Point outside layer grid");
        }
    }
}
