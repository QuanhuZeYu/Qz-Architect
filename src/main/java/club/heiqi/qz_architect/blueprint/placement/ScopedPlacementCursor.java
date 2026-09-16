package club.heiqi.qz_architect.blueprint.placement;

import java.io.IOException;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.transform.TransformedDimensions;
import club.heiqi.qz_architect.integration.minecraft.TransformedPlacementCursor;
import club.heiqi.qz_architect.integration.minecraft.TransformedPlacementCursor.Slot;

/**
 * 把 {@link TransformedPlacementCursor} 限定到 {@link PlacementScope} 的域内只读视图。
 *
 * <p>域内索引与源 cursor 同构（X 内层、Z 中层、Y 外层），{@code domain*} 返回<b>域内局部坐标</b>，
 * 与源 cursor 的 {@code local*}（蓝图局部坐标）刻意不同名，避免同名不同义（计划 v2 的 D2）。</p>
 */
public final class ScopedPlacementCursor {

    private final TransformedPlacementCursor source;
    private final PlacementScope scope;
    private final TransformedDimensions dimensions;
    private final long sizeX;
    private final long sizeY;
    private final long sizeZ;
    private final long volume;

    /**
     * @param source 变换后蓝图 cursor
     * @param scope  作用域；尺寸必须不超过 source 的变换后尺寸
     */
    public ScopedPlacementCursor(TransformedPlacementCursor source, PlacementScope scope) {
        this.source = Objects.requireNonNull(source, "source");
        this.scope = Objects.requireNonNull(scope, "scope");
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
    public Slot get(long index) throws IOException {
        return source.get(sourceIndex(index));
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
