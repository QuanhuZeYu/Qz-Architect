package club.heiqi.qz_architect.blueprint.placement;

import java.util.Objects;

/** 全域推进层序：只表达变换后轴与方向，永远不裁剪蓝图范围。 */
public final class LayerOrder {

    public enum Direction {
        ASCENDING,
        DESCENDING
    }

    public static final LayerOrder DEFAULT = new LayerOrder(PlacementScope.AXIS_Y, Direction.ASCENDING);

    private final int axis;
    private final Direction direction;

    public LayerOrder(int axis, Direction direction) {
        if (axis != PlacementScope.AXIS_X && axis != PlacementScope.AXIS_Y && axis != PlacementScope.AXIS_Z) {
            throw new IllegalArgumentException("Layer axis must be 0, 1 or 2: " + axis);
        }
        this.axis = axis;
        this.direction = Objects.requireNonNull(direction, "direction");
    }

    public int getAxis() {
        return axis;
    }

    public Direction getDirection() {
        return direction;
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof LayerOrder)) {
            return false;
        }
        LayerOrder that = (LayerOrder) other;
        return axis == that.axis && direction == that.direction;
    }

    @Override
    public int hashCode() {
        return Objects.hash(Integer.valueOf(axis), direction);
    }

    @Override
    public String toString() {
        return "LayerOrder[axis=" + axis + ", direction=" + direction + "]";
    }
}
