package club.heiqi.qz_architect.blueprint.placement;

import java.io.IOException;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.transform.TransformedDimensions;

/**
 * 把 {@link PlacementCursorSource} 限定到 {@link PlacementScope} 的域内只读视图。
 *
 * <p>域内索引与源 cursor 同构（X 内层、Z 中层、Y 外层），{@code domain*} 返回<b>域内局部坐标</b>，
 * 与源 cursor 的 {@code local*}（蓝图局部坐标）刻意不同名，避免同名不同义（计划 v2 的 D2）。</p>
 */
public final class ScopedPlacementCursor {

    private final PlacementCursorSource source;
    private final PlacementScope scope;
    /** 有限装配组端口；null 表示本游标不带组语义（移除 / 移动路径）。 */
    private final PlacementGroupSource groupSource;
    private final TransformedDimensions dimensions;
    private final long sizeX;
    private final long sizeY;
    private final long sizeZ;
    private final long volume;

    /**
     * @param source 变换后蓝图 cursor
     * @param scope  作用域；尺寸必须不超过 source 的变换后尺寸
     */
    public ScopedPlacementCursor(PlacementCursorSource source, PlacementScope scope) {
        this(source, scope, null);
    }

    /**
     * @param groupSource 有限装配组端口；null 表示本游标不带组语义（移除 / 移动路径）
     */
    public ScopedPlacementCursor(
        PlacementCursorSource source, PlacementScope scope, PlacementGroupSource groupSource) {
        this.source = Objects.requireNonNull(source, "source");
        this.scope = Objects.requireNonNull(scope, "scope");
        this.groupSource = groupSource;
        TransformedDimensions full = source.getDimensions();
        if (scope.sizeX() > full.getSizeX() || scope.sizeY() > full.getSizeY()
            || scope.sizeZ() > full.getSizeZ()) {
            throw new IllegalArgumentException("Placement scope is larger than the transformed blueprint");
        }
        sizeX = scope.sizeX();
        sizeY = scope.sizeY();
        sizeZ = scope.sizeZ();
        dimensions = new TransformedDimensions(sizeX, sizeY, sizeZ);
        volume = Math.multiplyExact(Math.multiplyExact(sizeX, sizeZ), sizeY);
    }

    /** @return 作用域 */
    public PlacementScope getScope() {
        return scope;
    }

    /** @return 域尺寸（不是整份蓝图的尺寸） */
    public TransformedDimensions getDimensions() {
        return dimensions;
    }

    /** @return 域内体积 */
    public long getVolume() {
        return volume;
    }

    /**
     * @param index 域内线性索引
     * @return 域内 X
     */
    public long domainX(long index) {
        requireLinearIndex(index);
        return index % sizeX;
    }

    /**
     * @param index 域内线性索引
     * @return 域内 Z
     */
    public long domainZ(long index) {
        requireLinearIndex(index);
        return index / sizeX % sizeZ;
    }

    /**
     * @param index 域内线性索引
     * @return 域内 Y
     */
    public long domainY(long index) {
        requireLinearIndex(index);
        return index / sizeX / sizeZ;
    }

    /**
     * 取域内索引对应的槽位。
     *
     * @param index 域内线性索引
     * @return 槽位
     * @throws IOException 蓝图读取失败
     */
    public long originalIndex(long index) { return source.originalIndex(sourceIndex(index)); }

    public long targetIndex(long index) { return sourceIndex(index); }

    public PlacementSlot get(long index) throws IOException {
        return source.get(sourceIndex(index));
    }

    /** 读取域内索引对应的空气事实；索引映射与 {@link #get(long)} 相同。 */
    public boolean isEmpty(long index) throws IOException {
        return source.isEmpty(sourceIndex(index));
    }

    /**
     * 取该域内格的有限组定义。
     *
     * @return 组定义；非组员或本游标不带组语义时为 {@link AssemblyGroup#none()}
     * @throws IOException 源蓝图读取或状态解析失败
     */
    public AssemblyGroup groupOf(long index) throws IOException {
        if (groupSource == null) {
            return AssemblyGroup.none();
        }
        long sourceIndex = sourceIndex(index);
        int[] offset = groupSource.targetPartnerOffset(sourceIndex);
        if (offset == null) {
            return AssemblyGroup.none();
        }
        return AssemblyGroup.member(offset, groupSource.isCanonicalAnchor(sourceIndex));
    }

    /**
     * 伙伴的域内线性索引；<b>伙伴落到作用域之外</b>或本格不是组员时返回 {@link SegmentGrid#ABSENT_SEGMENT}。
     *
     * <p>域后完整性判定的唯一落点：核心只做「本格域内坐标 + 偏移」再判是否越域，不重复实现裁域。</p>
     *
     * @throws IOException 源蓝图读取或状态解析失败
     */
    public long partnerDomainIndex(long index) throws IOException {
        if (groupSource == null) {
            return SegmentGrid.ABSENT_SEGMENT;
        }
        long sourceIndex = sourceIndex(index);
        int[] offset = groupSource.targetPartnerOffset(sourceIndex);
        if (offset == null) {
            return SegmentGrid.ABSENT_SEGMENT;
        }
        long partnerX = domainX(index) + offset[0];
        long partnerY = domainY(index) + offset[1];
        long partnerZ = domainZ(index) + offset[2];
        if (partnerX < 0L || partnerX >= sizeX
            || partnerY < 0L || partnerY >= sizeY
            || partnerZ < 0L || partnerZ >= sizeZ) {
            return SegmentGrid.ABSENT_SEGMENT;
        }
        return (partnerY * sizeZ + partnerZ) * sizeX + partnerX;
    }

    /**
     * @return 该组员在裁域后是否完整；非组员恒为 true。
     *
     * <p>组不完整（伙伴被作用域裁掉）时调用方整组跳过（WEAK）或硬失败（STRICT），绝不允许只写一半。</p>
     *
     * @throws IOException 源蓝图读取或状态解析失败
     */
    public boolean isGroupComplete(long index) throws IOException {
        if (groupSource == null) {
            return true;
        }
        long sourceIndex = sourceIndex(index);
        if (groupSource.targetPartnerOffset(sourceIndex) == null) {
            return true;
        }
        return partnerDomainIndex(index) != SegmentGrid.ABSENT_SEGMENT;
    }

    private long sourceIndex(long index) {
        long targetX = scope.offsetX() + domainX(index);
        long targetY = scope.offsetY() + domainY(index);
        long targetZ = scope.offsetZ() + domainZ(index);
        TransformedDimensions full = source.getDimensions();
        return (targetY * full.getSizeZ() + targetZ) * full.getSizeX() + targetX;
    }

    private void requireLinearIndex(long index) {
        if (index < 0L || index >= volume) {
            throw new IndexOutOfBoundsException("Scoped blueprint linear index: " + index);
        }
    }
}
