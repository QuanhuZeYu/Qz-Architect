package club.heiqi.qz_architect.core.model;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

/** 稀疏分桶：桶边取已选实例的最大轴长，单个实例每轴至多跨两个桶，不按包围盒体积展开。 */
final class InstanceIndex implements Geometry.Sampler {

    private static final class Entry {
        final Geometry instance;
        final Entry next;
        final int count;

        Entry(Geometry instance, Entry next) {
            this.instance = instance;
            this.next = next;
            count = next == null ? 1 : next.count + 1;
        }
    }

    final Bounds bounds;
    final int selectedCount;
    final int maxCandidates;
    private final Bounds grid;
    private final Map<Long, Entry> buckets = new HashMap<>();
    private final int sx, sy, sz;

    InstanceIndex(ModelPoints points, Geometry source, ModelField selection, ModelField turns, ModelField follow) {
        Geometry[] selected = new Geometry[points.size()];
        int count = 0;
        int width = 0;
        int depth = 0;
        Bounds extent = Bounds.EMPTY;
        for (int i = 0; i < points.size(); i++) {
            int x = points.x(i);
            int y = points.y(i);
            int z = points.z(i);
            if (selection.value(x, y, z, i) == 0) {
                continue;
            }
            int rotation = Geometry.integer(turns.value(x, y, z, i));
            if (points.turns(i) != 0 && follow.value(x, y, z, i) != 0) {
                rotation = Math.floorMod(rotation, 4) + points.turns(i);
            }
            Geometry instance = Geometry.transform(source, x, y, z, rotation, false);
            extent = extent.union(instance.bounds);
            width = Math.max(width, instance.bounds.sizeX());
            depth = Math.max(depth, instance.bounds.sizeZ());
            selected[count++] = instance;
        }
        bounds = extent;
        selectedCount = count;
        sx = width;
        sy = source.bounds.sizeY();
        sz = depth;
        grid = bounds.isEmpty() ? Bounds.EMPTY : new Bounds(0, 0, 0,
            (bounds.sizeX() - 1) / sx, (bounds.sizeY() - 1) / sy, (bounds.sizeZ() - 1) / sz);
        int peak = 0;
        for (int i = 0; i < count; i++) {
            peak = Math.max(peak, insert(selected[i]));
        }
        maxCandidates = peak;
    }

    private int insert(Geometry instance) {
        int peak = 0;
        Bounds box = instance.bounds;
        int lastX = (box.maxX - bounds.minX) / sx;
        int lastY = (box.maxY - bounds.minY) / sy;
        int lastZ = (box.maxZ - bounds.minZ) / sz;
        for (int y = (box.minY - bounds.minY) / sy; y <= lastY; y++) {
            for (int z = (box.minZ - bounds.minZ) / sz; z <= lastZ; z++) {
                for (int x = (box.minX - bounds.minX) / sx; x <= lastX; x++) {
                    long key = grid.index(x, y, z);
                    Entry head = new Entry(instance, buckets.get(key));
                    buckets.put(key, head);
                    peak = Math.max(peak, head.count);
                }
            }
        }
        return peak;
    }

    @Override
    public Voxel at(int x, int y, int z, Voxel.Lookup lookup) throws IOException {
        long key = grid.index((x - bounds.minX) / sx, (y - bounds.minY) / sy, (z - bounds.minZ) / sz);
        // 头插保证后面的点优先，透明格继续向前查。
        for (Entry entry = buckets.get(key); entry != null; entry = entry.next) {
            Voxel value = entry.instance.at(x, y, z, lookup);
            if (value != null) {
                return value;
            }
        }
        return null;
    }
}
