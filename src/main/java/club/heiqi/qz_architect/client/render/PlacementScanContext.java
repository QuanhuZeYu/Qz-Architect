package club.heiqi.qz_architect.client.render;

import java.util.Objects;

import club.heiqi.qz_architect.blueprint.model.StateValue;
import club.heiqi.qz_architect.blueprint.placement.RegionBounds;
import club.heiqi.qz_architect.blueprint.placement.LayerOrder;
import club.heiqi.qz_architect.blueprint.placement.PlacementScope;
import club.heiqi.qz_architect.client.placement.ClientPlacementSession;
import club.heiqi.qz_architect.blueprint.ghost.TargetRenderState;

/** 当前 placement 域的世界轴扫描上下文；不持有 GL 状态，也不缓存蓝图 cell。 */
public final class PlacementScanContext {

    private final StateValue.Direction axisDirection;
    private final int axisStart;
    private final int axisStep;
    private final long layerCount;

    private PlacementScanContext(
        StateValue.Direction axisDirection,
        int axisStart,
        int axisStep,
        long layerCount) {
        this.axisDirection = Objects.requireNonNull(axisDirection, "axisDirection");
        this.axisStart = axisStart;
        this.axisStep = axisStep;
        if (layerCount <= 0L) {
            throw new IllegalArgumentException("Scan layer count must be positive");
        }
        this.layerCount = layerCount;
    }

    public static PlacementScanContext from(ClientPlacementSession session) {
        Objects.requireNonNull(session, "session");
        return from(session.getLayerOrder(), session.scopedBounds());
    }

    /** 层序已经是世界轴语义；蓝图旋转/镜像只影响 bounds，不再变换所选方向。 */
    public static PlacementScanContext from(LayerOrder order, RegionBounds bounds) {
        Objects.requireNonNull(order, "order");
        Objects.requireNonNull(bounds, "bounds");
        boolean ascending = order.getDirection() == LayerOrder.Direction.ASCENDING;
        StateValue.Direction direction;
        switch (order.getAxis()) {
            case PlacementScope.AXIS_X:
                direction = ascending ? StateValue.Direction.EAST : StateValue.Direction.WEST;
                break;
            case PlacementScope.AXIS_Y:
                direction = ascending ? StateValue.Direction.UP : StateValue.Direction.DOWN;
                break;
            case PlacementScope.AXIS_Z:
                direction = ascending ? StateValue.Direction.SOUTH : StateValue.Direction.NORTH;
                break;
            default:
                throw new AssertionError(order.getAxis());
        }
        switch (direction) {
            case DOWN:
                return new PlacementScanContext(direction, bounds.maxY(), -1, bounds.sizeY());
            case UP:
                return new PlacementScanContext(direction, bounds.minY(), 1, bounds.sizeY());
            case NORTH:
                return new PlacementScanContext(direction, bounds.maxZ(), -1, bounds.sizeZ());
            case SOUTH:
                return new PlacementScanContext(direction, bounds.minZ(), 1, bounds.sizeZ());
            case WEST:
                return new PlacementScanContext(direction, bounds.maxX(), -1, bounds.sizeX());
            case EAST:
                return new PlacementScanContext(direction, bounds.minX(), 1, bounds.sizeX());
            default:
                throw new AssertionError(direction);
        }
    }

    public StateValue.Direction axisDirection() {
        return axisDirection;
    }

    /** 所选层序第一层的世界坐标。后续层通过 {@link #axisStep()} 推进。 */
    public int axisStart() {
        return axisStart;
    }

    public int axisStep() {
        return axisStep;
    }

    public long layerCount() {
        return layerCount;
    }

    public long axisCoordinate(long layer) {
        if (layer < 0L || layer >= layerCount) {
            throw new IndexOutOfBoundsException("Scan layer: " + layer);
        }
        return (long) axisStart + (long) axisStep * layer;
    }

    /** 返回归一化相位对应的层中心坐标；相位范围为 [0, 1)。 */
    public double scanCoordinate(double phase) {
        if (!(phase >= 0.0D && phase < 1.0D)) {
            throw new IllegalArgumentException("Scan phase must be in [0, 1)");
        }
        return (double) axisStart + 0.5D + axisStep * phase * layerCount;
    }

    /** 返回周期内的归一化相位，范围为 [0, 1)。 */
    public double normalizedPosition(long elapsedNanos, long periodNanos) {
        if (periodNanos <= 0L) {
            throw new IllegalArgumentException("Scan period must be positive");
        }
        return Math.floorMod(elapsedNanos, periodNanos) / (double) periodNanos;
    }

    /** 状态驱动 marker 的共享颜色；这里不读取世界，也不改变服务端分类。 */
    public static float[] tintOf(TargetRenderState state) {
        Objects.requireNonNull(state, "state");
        switch (state) {
            case MISSING: return new float[] { 1.0F, 0.42F, 0.18F };
            case CONTENT_PENDING: return new float[] { 0.30F, 0.82F, 1.0F };
            case UNOBSERVED: return new float[] { 1.0F, 0.88F, 0.28F };
            case UNSUPPORTED: return new float[] { 0.92F, 0.32F, 1.0F };
            case SATISFIED:
            case IGNORED: return new float[] { 0.0F, 0.0F, 0.0F };
            default: throw new IllegalStateException("Unknown target render state");
        }
    }
}
