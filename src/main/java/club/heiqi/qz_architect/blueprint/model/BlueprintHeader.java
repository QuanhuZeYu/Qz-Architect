package club.heiqi.qz_architect.blueprint.model;

import java.util.Objects;

/**
 * 不可变的蓝图局部 AABB 元数据、派生 cell 尺寸与<b>放置原点</b>。
 *
 * <p><b>放置原点是什么</b>：蓝图局部坐标系里的一个锚点格，表示「这份蓝图希望以自身哪个格子对齐到
 * 放置锚点」。它<b>不是</b>世界坐标（蓝图必须可跨存档迁移，坐标属于放置实例而不属于定义），
 * 也<b>不是</b> AABB min（那是几何零点，不是意图锚点）。捕获时记录为「玩家 / 指向方块在选区局部坐标
 * 中的位置」，放置时默认对齐到「视线前方 3 格」或「指向的方块」（用户 2026-09-17 裁定）。</p>
 *
 * <p><b>原点必须随变换一起映射</b>：变换后蓝图处在一个新的局部坐标系里，源锚点格的内容出现在
 * 「同一正交变换作用于该局部坐标」的结果处（见
 * {@code TransformedBlueprintMaterializer}，它用 {@code OrthogonalTransform#transformPosition} 映射原点）。
 * 若只映射内容而不映射原点，「以原点对齐锚点」在旋转/镜像后会指向蓝图内完全不同的位置。</p>
 */
public final class BlueprintHeader {

    private final ContentId id;
    private final String name;
    private final long sizeX;
    private final long sizeY;
    private final long sizeZ;
    private final long originX;
    private final long originY;
    private final long originZ;
    private final long cellCountX;
    private final long cellCountY;
    private final long cellCountZ;
    private final long cellCount;
    private final SourceManifest source;

    /**
     * 以 AABB min 为原点的构造器（原点 = 局部 (0,0,0)）。
     *
     * <p>保留它是为了让「原点未知」的调用点显式表达该事实：默认取 AABB min 是**几何零点**语义，
     * 不是从文件里读出来的意图锚点。新代码若知道真实锚点，应使用八参构造器。</p>
     */
    public BlueprintHeader(ContentId id, String name, long sizeX, long sizeY, long sizeZ) {
        this(id, name, sizeX, sizeY, sizeZ, 0L, 0L, 0L, SourceManifest.unknown());
    }

    /**
     * 全参构造器。
     *
     * @param originX 放置原点的局部 X（必须落在 {@code [0, sizeX)} 内）
     * @param originY 放置原点的局部 Y（必须落在 {@code [0, sizeY)} 内）
     * @param originZ 放置原点的局部 Z（必须落在 {@code [0, sizeZ)} 内）
     * @throws IllegalArgumentException 尺寸非正、名字非法或原点越界
     */
    public BlueprintHeader(
        ContentId id,
        String name,
        long sizeX,
        long sizeY,
        long sizeZ,
        long originX,
        long originY,
        long originZ) {
        this(id, name, sizeX, sizeY, sizeZ, originX, originY, originZ, SourceManifest.unknown());
    }

    /** 包含捕获来源快照的 header 构造器。 */
    public BlueprintHeader(
        ContentId id,
        String name,
        long sizeX,
        long sizeY,
        long sizeZ,
        long originX,
        long originY,
        long originZ,
        SourceManifest source) {
        this.id = Objects.requireNonNull(id, "id");
        StateValue.requireStrictUnicode(name, "name");
        if (name.isEmpty()) {
            throw new IllegalArgumentException("Blueprint name must not be empty");
        }
        if (sizeX <= 0 || sizeY <= 0 || sizeZ <= 0) {
            throw new IllegalArgumentException("Blueprint dimensions must be positive");
        }
        requireOriginWithin(originX, sizeX, "originX");
        requireOriginWithin(originY, sizeY, "originY");
        requireOriginWithin(originZ, sizeZ, "originZ");
        this.name = name;
        this.sizeX = sizeX;
        this.sizeY = sizeY;
        this.sizeZ = sizeZ;
        this.originX = originX;
        this.originY = originY;
        this.originZ = originZ;
        this.source = Objects.requireNonNull(source, "source");
        cellCountX = cellCountForDimension(sizeX);
        cellCountY = cellCountForDimension(sizeY);
        cellCountZ = cellCountForDimension(sizeZ);
        try {
            cellCount = Math.multiplyExact(Math.multiplyExact(cellCountX, cellCountZ), cellCountY);
        } catch (ArithmeticException exception) {
            throw new IllegalArgumentException("Derived blueprint cell count exceeds long range", exception);
        }
    }

    public ContentId getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public long getSizeX() {
        return sizeX;
    }

    public long getSizeY() {
        return sizeY;
    }

    public long getSizeZ() {
        return sizeZ;
    }

    /** @return 放置原点的局部 X（0 ≤ originX &lt; sizeX） */
    public long getOriginX() {
        return originX;
    }

    /** @return 放置原点的局部 Y（0 ≤ originY &lt; sizeY） */
    public long getOriginY() {
        return originY;
    }

    /** @return 放置原点的局部 Z（0 ≤ originZ &lt; sizeZ） */
    public long getOriginZ() {
        return originZ;
    }

    /** 捕获来源快照；未知来源由默认构造器明确表示。 */
    public SourceManifest getSource() {
        return source;
    }

    public SourceManifest source() {
        return source;
    }

    public BlueprintHeader withSource(SourceManifest value) {
        return new BlueprintHeader(id, name, sizeX, sizeY, sizeZ, originX, originY, originZ, value);
    }

    public long getCellCountX() {
        return cellCountX;
    }

    public long getCellCountY() {
        return cellCountY;
    }

    public long getCellCountZ() {
        return cellCountZ;
    }

    public long getCellCount() {
        return cellCount;
    }

    public long getCellX(long cellIndex) {
        requireCellIndex(cellIndex);
        return cellIndex % cellCountX;
    }

    public long getCellZ(long cellIndex) {
        requireCellIndex(cellIndex);
        return cellIndex / cellCountX % cellCountZ;
    }

    public long getCellY(long cellIndex) {
        requireCellIndex(cellIndex);
        return cellIndex / cellCountX / cellCountZ;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof BlueprintHeader)) {
            return false;
        }
        BlueprintHeader that = (BlueprintHeader) other;
        return sizeX == that.sizeX
            && sizeY == that.sizeY
            && sizeZ == that.sizeZ
            && originX == that.originX
            && originY == that.originY
            && originZ == that.originZ
            && id.equals(that.id)
            && name.equals(that.name)
            && source.equals(that.source);
    }

    @Override
    public int hashCode() {
        int result = 31 * id.hashCode() + name.hashCode();
        result = 31 * result + source.hashCode();
        result = 31 * result + hashLong(sizeX);
        result = 31 * result + hashLong(sizeY);
        result = 31 * result + hashLong(sizeZ);
        result = 31 * result + hashLong(originX);
        result = 31 * result + hashLong(originY);
        result = 31 * result + hashLong(originZ);
        return result;
    }

    @Override
    public String toString() {
        return id + " (" + sizeX + 'x' + sizeY + 'x' + sizeZ + ')'
            + " origin(" + originX + ", " + originY + ", " + originZ + ')';
    }

    private static void requireOriginWithin(long origin, long size, String name) {
        if (origin < 0 || origin >= size) {
            throw new IllegalArgumentException(
                name + " must be within [0, " + size + ") but was " + origin);
        }
    }

    private static long cellCountForDimension(long size) {
        return (size - 1) / CubicCell.EDGE + 1;
    }

    private static int hashLong(long value) {
        return (int) (value ^ value >>> 32);
    }

    private void requireCellIndex(long cellIndex) {
        if (cellIndex < 0 || cellIndex >= cellCount) {
            throw new IndexOutOfBoundsException("Cell index: " + cellIndex);
        }
    }
}
