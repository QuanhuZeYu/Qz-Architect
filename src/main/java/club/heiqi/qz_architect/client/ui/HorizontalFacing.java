package club.heiqi.qz_architect.client.ui;

import club.heiqi.qz_architect.core.space.SpatialTransform.Axis;

/** 面板打开时固定水平参照；适配器提供视角，控件只消费世界轴与符号。 */
enum HorizontalFacing {

    SOUTH(Axis.Z, 1, "south"),
    WEST(Axis.X, -1, "west"),
    NORTH(Axis.Z, -1, "north"),
    EAST(Axis.X, 1, "east");

    final Axis axis;
    final int sign;
    final String key;

    HorizontalFacing(Axis axis, int sign, String key) {
        this.axis = axis;
        this.sign = sign;
        this.key = key;
    }

    static HorizontalFacing fromYaw(float yaw) {
        return values()[Math.floorMod((int) Math.floor(yaw / 90.0 + .5), 4)];
    }

    HorizontalFacing right() {
        return values()[(ordinal() + 1) % 4];
    }

    HorizontalFacing opposite() {
        return values()[(ordinal() + 2) % 4];
    }

    String coordinate() {
        return axis.name() + (sign > 0 ? "+" : "−");
    }
}
