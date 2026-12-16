package club.heiqi.qz_architect.core.model;

import java.io.IOException;
import java.util.Objects;

import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.core.space.SpatialTransform.Axis;
import club.heiqi.qz_architect.core.space.SpatialTransform.Frame;

/** 只传播保守包围盒。按需反查格位，透明格不占用目标，也不覆盖前面的来源。 */
public final class Geometry {

    @FunctionalInterface
    public interface Sampler {
        Voxel at(int x, int y, int z, Voxel.Lookup lookup) throws IOException;
    }

    public static final Geometry EMPTY = new Geometry(Bounds.EMPTY, (x, y, z, lookup) -> null);

    public final Bounds bounds;
    private final Sampler sampler;
    private final int work;

    public Geometry(Bounds bounds, Sampler sampler) {
        this(bounds, sampler, 1);
    }

    // 单格最坏访问次数按分支求和、实例候选数求积，防止共享子图展开成指数级查询。
    private Geometry(Bounds bounds, Sampler sampler, long work) {
        if (work > 4096) {
            throw new IllegalArgumentException("单格几何查询过多，请减少重叠实例或重复组合");
        }
        this.bounds = Objects.requireNonNull(bounds);
        this.sampler = Objects.requireNonNull(sampler);
        this.work = (int) work;
    }

    public Voxel at(int x, int y, int z, Voxel.Lookup lookup) throws IOException {
        return bounds.contains(x, y, z) ? sampler.at(x, y, z, lookup) : null;
    }

    public static Geometry box(int sx, int sy, int sz, ModelField material) {
        if (sx <= 0 || sy <= 0 || sz <= 0) {
            throw new IllegalArgumentException("长方体尺寸须为正整数");
        }
        Bounds bounds = new Bounds(0, 0, 0, sx - 1, sy - 1, sz - 1);
        return new Geometry(bounds, (x, y, z, lookup) -> material(material, x, y, z, bounds.index(x, y, z)));
    }

    public static Geometry sphere(int radius, ModelField material) {
        if (radius < 0) {
            throw new IllegalArgumentException("球半径不能为负数");
        }
        Bounds bounds = new Bounds(-radius, -radius, -radius, radius, radius, radius);
        // 与 ModelShape 圆柱同一格心判据，赤道截面与相同半径的圆盘吻合。
        long limit = (long) radius * (radius + 1);
        return new Geometry(bounds, (x, y, z, lookup) -> {
            long squared = (long) x * x + (long) y * y + (long) z * z;
            return squared <= limit ? material(material, x, y, z, bounds.index(x, y, z)) : null;
        });
    }

    public static Geometry card(ModelCard card) {
        int cx = card.sizeX / 2;
        int cz = card.sizeZ / 2;
        Bounds bounds = new Bounds(-cx, 0, -cz, card.sizeX - cx - 1, card.sizeY - 1, card.sizeZ - cz - 1);
        return new Geometry(bounds, (x, y, z, lookup) -> {
            int sx = x + cx;
            int sz = z + cz;
            return lookup.present(card, sx, y, sz) ? Voxel.source(card, sx, y, sz) : null;
        });
    }

    /** 交、差只取第一路内容；合并仅在第二路透明时回查第一路。 */
    public static Geometry combine(Geometry a, Geometry b, ModelOp op) {
        switch (op) {
            case JOIN:
                if (a.bounds.isEmpty() || a == b) {
                    return b;
                }
                if (b.bounds.isEmpty()) {
                    return a;
                }
                return new Geometry(a.bounds.union(b.bounds), (x, y, z, lookup) -> {
                    Voxel top = b.at(x, y, z, lookup);
                    return top == null ? a.at(x, y, z, lookup) : top;
                }, a.work + b.work + 1);
            case INTERSECT:
            case SUBTRACT:
                return mask(a, b, op == ModelOp.INTERSECT);
            default:
                throw new IllegalArgumentException("不支持的几何组合：" + op);
        }
    }

    private static Geometry mask(Geometry a, Geometry b, boolean keepInside) {
        if (a == b) {
            return keepInside ? a : EMPTY;
        }
        Bounds overlap = a.bounds.intersect(b.bounds);
        if (overlap.isEmpty()) {
            return keepInside ? EMPTY : a;
        }
        return new Geometry(keepInside ? overlap : a.bounds, (x, y, z, lookup) -> {
            Voxel value = a.at(x, y, z, lookup);
            if (value == null) {
                return null;
            }
            boolean inside = b.at(x, y, z, lookup) != null;
            return inside == keepInside ? value : null;
        }, a.work + b.work + 1);
    }

    public static Geometry transform(Geometry source, int dx, int dy, int dz, int turns, boolean mirror) {
        if (source.bounds.isEmpty()) {
            return EMPTY;
        }
        SpatialTransform orientation = SpatialTransform.identity(1, 1, 1);
        if (mirror) {
            orientation = orientation.mirror(Axis.X, Frame.WORLD);
        }
        // 先固定姿态，再对准原点格，抵消反向轴在格边界坐标下的一格偏移。
        SpatialTransform pose = orientation.rotate(Axis.Y, turns, Frame.WORLD).alignCell(0, 0, 0, dx, dy, dz);
        Bounds bounds = transformedBounds(source.bounds, pose);
        return new Geometry(bounds, (x, y, z, lookup) -> {
            long[] local = pose.inverseCell(x, y, z);
            Voxel value = source.at((int) local[0], (int) local[1], (int) local[2], lookup);
            return value == null ? null : value.transformed(turns, mirror);
        }, source.work + 1);
    }

    private static Bounds transformedBounds(Bounds bounds, SpatialTransform pose) {
        long[] a = pose.cell(bounds.minX, bounds.minY, bounds.minZ);
        long[] b = pose.cell(bounds.maxX, bounds.maxY, bounds.maxZ);
        return new Bounds(Math.toIntExact(Math.min(a[0], b[0])), Math.toIntExact(Math.min(a[1], b[1])),
            Math.toIntExact(Math.min(a[2], b[2])), Math.toIntExact(Math.max(a[0], b[0])),
            Math.toIntExact(Math.max(a[1], b[1])), Math.toIntExact(Math.max(a[2], b[2])));
    }

    /** 整列平移；仅用覆盖区内的高度定界，材料和来源关联始终回查原格位。 */
    public static Geometry drape(Geometry source, ModelSurface surface) {
        Bounds b = source.bounds;
        if (b.isEmpty()) return EMPTY;
        // 矩形两端都在采样区内才开始遍历，跨界时不裁掉用户的几何。
        int low = surface.height(b.minX, b.minZ);
        int high = surface.height(b.maxX, b.maxZ);
        for (long z = b.minZ; z <= b.maxZ; z++) {
            for (long x = b.minX; x <= b.maxX; x++) {
                int height = surface.height((int) x, (int) z);
                low = Math.min(low, height);
                high = Math.max(high, height);
            }
        }
        Bounds result = new Bounds(b.minX, Math.addExact(b.minY, low), b.minZ,
            b.maxX, Math.addExact(b.maxY, high), b.maxZ);
        return new Geometry(result, (x, y, z, lookup) -> {
            long localY = (long) y - surface.height(x, z);
            if (localY < b.minY || localY > b.maxY) return null;
            return source.at(x, (int) localY, z, lookup);
        }, source.work + 1);
    }

    public static Geometry paint(Geometry source, ModelField selection, ModelField material) {
        return new Geometry(source.bounds, (x, y, z, lookup) -> {
            Voxel value = source.at(x, y, z, lookup);
            if (value == null) {
                return null;
            }
            long index = source.bounds.index(x, y, z);
            return selection.value(x, y, z, index) != 0 ? material(material, x, y, z, index) : value;
        }, source.work + 1);
    }

    public static Geometry filter(Geometry source, ModelField selection) {
        return new Geometry(source.bounds, (x, y, z, lookup) -> {
            long index = source.bounds.index(x, y, z);
            return selection.value(x, y, z, index) != 0 ? source.at(x, y, z, lookup) : null;
        }, source.work + 1);
    }

    /** 按局部材料身份选择。未命中的来源保持原始语义，过滤模式则只留下命中项。 */
    public static Geometry select(Geometry source, ModelField from, ModelField replacement) {
        return new Geometry(source.bounds, (x, y, z, lookup) -> {
            Voxel value = source.at(x, y, z, lookup);
            if (value == null) return null;
            long index = source.bounds.index(x, y, z);
            int slot = integer(from.value(x, y, z, index));
            boolean hit = lookup.matches(value, slot);
            if (replacement == null) return hit ? value : null;
            return hit ? material(replacement, x, y, z, index) : value;
        }, source.work + 1);
    }

    /** 整批规则匹配同一输入格，命中第一条后结束，互换和多对一不会级联。 */
    static Geometry replace(Geometry source, ModelField[] from, ModelField[] to) {
        return new Geometry(source.bounds, (x, y, z, lookup) -> {
            Voxel value = source.at(x, y, z, lookup);
            if (value == null) return null;
            long index = source.bounds.index(x, y, z);
            int match = lookup.replacement(value, from, x, y, z, index);
            return match < 0 ? value : material(to[match], x, y, z, index);
        }, source.work + from.length);
    }

    /** 六邻接表皮，边界短路，闭区间端点不做越界加减。 */
    public static Geometry shell(Geometry source) {
        Bounds b = source.bounds;
        return new Geometry(b, (x, y, z, lookup) -> {
            Voxel value = source.at(x, y, z, lookup);
            if (value == null || x == b.minX || y == b.minY || z == b.minZ
                || x == b.maxX || y == b.maxY || z == b.maxZ) return value;
            if (source.at(x - 1, y, z, lookup) == null || source.at(x + 1, y, z, lookup) == null
                || source.at(x, y - 1, z, lookup) == null || source.at(x, y + 1, z, lookup) == null
                || source.at(x, y, z - 1, lookup) == null || source.at(x, y, z + 1, lookup) == null) return value;
            return null;
        }, source.work * 7L + 1);
    }

    /** 每格复制为整数栅格块。仍走来源关联校验，例如放大后不能拼回的门不会写出。 */
    public static Geometry scale(Geometry source, int sx, int sy, int sz) {
        if (sx <= 0 || sy <= 0 || sz <= 0) throw new IllegalArgumentException("缩放倍数必须为正整数");
        Bounds b = source.bounds;
        if (b.isEmpty()) return EMPTY;
        Bounds result = new Bounds(Math.multiplyExact(b.minX, sx), Math.multiplyExact(b.minY, sy),
            Math.multiplyExact(b.minZ, sz), last(b.maxX, sx), last(b.maxY, sy), last(b.maxZ, sz));
        return new Geometry(result, (x, y, z, lookup) -> source.at(Math.floorDiv(x, sx), Math.floorDiv(y, sy),
            Math.floorDiv(z, sz), lookup), source.work + 1);
    }

    private static int last(int coordinate, int scale) {
        return Math.toIntExact((coordinate + 1L) * scale - 1);
    }

    static Voxel material(ModelField field, int x, int y, int z, long index) {
        return Voxel.material(integer(field.value(x, y, z, index)));
    }

    static int integer(double value) {
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException("建模字段值无效");
        }
        return Math.toIntExact(Math.round(value));
    }

    // 只统计此节点建立的实例，不把已经共享的上游节点计入下游。
    int selectedInstances() {
        return sampler instanceof InstanceIndex ? ((InstanceIndex) sampler).selectedCount : 0;
    }

    public static Geometry instances(ModelPoints points, Geometry source, ModelField selection, ModelField turns) {
        return instances(points, source, selection, turns, (x, y, z, i) -> 0);
    }

    public static Geometry instances(ModelPoints points, Geometry source, ModelField selection, ModelField turns,
        ModelField follow) {
        if (source.bounds.isEmpty()) {
            return EMPTY;
        }
        InstanceIndex index = new InstanceIndex(points, source, selection, turns, follow);
        if (index.bounds.isEmpty()) {
            return EMPTY;
        }
        return new Geometry(index.bounds, index, (long) index.maxCandidates * (source.work + 1) + 1);
    }
}
