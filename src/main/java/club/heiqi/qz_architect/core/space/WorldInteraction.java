package club.heiqi.qz_architect.core.space;

/** 工具把放置目标与视线解释为实例的世界锚点。 */
public final class WorldInteraction {

    private WorldInteraction() {}

    /** 保持原始朝向，固定右键的目标与视线；返回现有实例创建协议使用的世界锚点。 */
    public static long[] placementAnchor(long sx, long sy, long sz, long[] target, double[] look) {
        SpatialTransform.identity(sx, sy, sz);
        check(look);
        if (target == null || target.length != 3) throw new IllegalArgumentException("非法放置目标");
        // 对齐中心取完整边界框 [0,size] 的中点 floor，以统一奇偶尺寸口径。
        long[] align = { sx / 2, 0, sz / 2 };
        if (look[0] == 0 && look[2] == 0) {
            if (look[1] == 0) throw new IllegalArgumentException("非法视线");
            align[1] = look[1] < 0 ? sy - 1 : 0;
        } else if (Math.abs(look[0]) >= Math.abs(look[2])) align[0] = look[0] > 0 ? 0 : sx - 1;
        else align[2] = look[2] > 0 ? 0 : sz - 1;
        long[] size = { sx, sy, sz }, anchor = new long[3];
        for (int a = 0; a < 3; a++) anchor[a] = Math.addExact(target[a], Math.subtractExact(size[a] / 2, align[a]));
        return anchor;
    }

    private static void check(double[] value) {
        if (value == null || value.length != 3) throw new IllegalArgumentException("非法三轴值");
        for (double axis : value) if (!Double.isFinite(axis)) throw new IllegalArgumentException("非法三轴值");
    }
}
