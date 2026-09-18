package club.heiqi.qz_architect.blueprint.placement;

import java.util.Objects;

/**
 * 层规格：沿一条<b>变换后</b>轴截取的闭区间（变换后蓝图局部坐标）。
 *
 * <p><b>为什么不带尺寸</b>：尺寸由持有方按自己的变换结果解析（服务端按服务端的变换、客户端按预览的变换）。
 * 尺寸一旦跟着层规格走，就等于让发送方决定接收方的越界判定——{@code PlacementScope.of} 才是唯一的
 * 越界判定点。</p>
 *
 * <p><b>为什么不在协议内部</b>：投影要跨会话持久化层规格（再编辑/移动后仍需知道作用域），而持久化与
 * 协议是两套独立格式；层规格是两者的公共语义，因此落在核心包，由协议与存档各自引用。</p>
 */
public final class LayerSpan {

    private final int axis;
    private final int start;
    private final int end;

    /**
     * @param axis  轴（{@link PlacementScope#AXIS_X} / {@link PlacementScope#AXIS_Y} / {@link PlacementScope#AXIS_Z}）
     * @param start 起始局部坐标（含）
     * @param end   结束局部坐标（含）
     */
    public LayerSpan(int axis, int start, int end) {
        if (axis != PlacementScope.AXIS_X && axis != PlacementScope.AXIS_Y && axis != PlacementScope.AXIS_Z) {
            throw new IllegalArgumentException("Layer axis must be 0, 1 or 2: " + axis);
        }
        if (start < 0 || end < start) {
            throw new IllegalArgumentException("Layer range is invalid: " + start + ".." + end);
        }
        this.axis = axis;
        this.start = start;
        this.end = end;
    }

    public int getAxis() {
        return axis;
    }

    public int getStart() {
        return start;
    }

    public int getEnd() {
        return end;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof LayerSpan)) {
            return false;
        }
        LayerSpan that = (LayerSpan) other;
        return axis == that.axis && start == that.start && end == that.end;
    }

    @Override
    public int hashCode() {
        return Objects.hash(Integer.valueOf(axis), Integer.valueOf(start), Integer.valueOf(end));
    }

    @Override
    public String toString() {
        return "LayerSpan[axis=" + axis + ", " + start + ".." + end + "]";
    }
}
