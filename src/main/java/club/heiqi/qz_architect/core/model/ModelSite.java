package club.heiqi.qz_architect.core.model;

import java.util.EnumMap;

import club.heiqi.qz_architect.core.model.ModelGraph.Node;

/** 仅描述输出实际依赖的现场输入，不含任何一次采样的值。 */
public final class ModelSite {
    enum Input { PATH, POINTS, CORNER, SURFACE, AXIS, RADIUS }

    public final boolean path, points, corner, surface, axis, radius;
    final Node firstPath;

    ModelSite(EnumMap<Input, Node> inputs) {
        firstPath = inputs.get(Input.PATH);
        path = firstPath != null;
        points = inputs.containsKey(Input.POINTS);
        corner = inputs.containsKey(Input.CORNER);
        surface = inputs.containsKey(Input.SURFACE);
        axis = inputs.containsKey(Input.AXIS);
        radius = inputs.containsKey(Input.RADIUS);
    }

    public static boolean input(ModelOp op) {
        return op.site != null;
    }

    public boolean usesEndpoints() {
        return corner || surface || axis || radius;
    }

    /** 栅格上的轴长、半径和工作台读数使用同一取整口径。 */
    public static long length(int dx, int dz) {
        return Math.max(1, Math.round(Math.hypot(dx, dz)));
    }

    public boolean supported() {
        return path || points || usesEndpoints();
    }
}
