package club.heiqi.qz_architect.client.placement;

import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProjectionBox;
import club.heiqi.qz_architect.blueprint.placement.RegionBounds;

/**
 * "这份投影要不要画"的判据。
 *
 * <p>取舍在客户端，因为画不画是渲染决定；服务端只负责说清楚"这里有一份投影、它占哪几格"。
 * 半径取客户端的可视区块距离——玩家看到多远，投影的框就该跟到多远，与投影本身多大多远无关。</p>
 */
public final class ProjectionVisibility {

    /** 一个区块 16 格。 */
    private static final int BLOCKS_PER_CHUNK = 16;

    private ProjectionVisibility() {}

    /**
     * @param renderDistanceChunks 客户端可视区块距离（{@code gameSettings.renderDistanceChunks}）
     * @return 可视半径（格）
     */
    public static double reachOf(int renderDistanceChunks) {
        return renderDistanceChunks * (double) BLOCKS_PER_CHUNK;
    }

    /**
     * 轴对齐盒与"以玩家为中心的立方体"是否相交。
     *
     * <p>三个轴用同一条判据、同一个半径：投影是三维的，只按水平距离判会让头顶那座塔的框在玩家
     * 走到塔底正下方时仍然亮着——加了垂直维度的判据只会更窄，不会漏掉任何本该看见的框。</p>
     *
     * @param box   投影范围
     * @param x     玩家 X
     * @param y     玩家 Y
     * @param z     玩家 Z
     * @param reach 可视半径（格）
     * @return 是否应当画出这个框
     */
    public static boolean withinReach(ProjectionBox box, double x, double y, double z, double reach) {
        return withinReach(box.getMinX(), box.getMinY(), box.getMinZ(),
            box.getMaxX(), box.getMaxY(), box.getMaxZ(), x, y, z, reach);
    }

    public static boolean withinReach(RegionBounds box, double x, double y, double z, double reach) {
        return withinReach(box.minX(), box.minY(), box.minZ(), box.maxX(), box.maxY(), box.maxZ(), x, y, z, reach);
    }

    private static boolean withinReach(int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
        double x, double y, double z, double reach) {
        return maxX >= x - reach && minX <= x + reach
            && maxY >= y - reach && minY <= y + reach
            && maxZ >= z - reach && minZ <= z + reach;
    }
}
