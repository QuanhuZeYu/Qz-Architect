package club.heiqi.qz_architect.integration.minecraft;

import java.util.Objects;

import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.placement.RegionBounds;
import club.heiqi.qz_architect.blueprint.placement.WorldDomain;

/** Minecraft 1.7.10 的固定坐标表示与可建造域；其他宿主提供自己的 WorldDomain。 */
public final class MinecraftWorldDomain {
    public static final int MIN_WORLD_XZ = -30_000_000;
    public static final int MAX_WORLD_XZ = 29_999_999;
    public static final int MIN_WORLD_Y = 0;
    public static final int MAX_WORLD_Y = 255;
    private static final WorldDomain DOMAIN = new WorldDomain(
        RegionBounds.at(MIN_WORLD_XZ, MIN_WORLD_Y, MIN_WORLD_XZ,
            (long) MAX_WORLD_XZ - MIN_WORLD_XZ + 1L, (long) MAX_WORLD_Y - MIN_WORLD_Y + 1L,
            (long) MAX_WORLD_XZ - MIN_WORLD_XZ + 1L), 0L);

    private MinecraftWorldDomain() {}

    public static WorldDomain current() { return DOMAIN; }

    public static RegionBounds at(int x, int y, int z, BlueprintHeader header) {
        Objects.requireNonNull(header, "header");
        return at(x, y, z, header.getSizeX(), header.getSizeY(), header.getSizeZ());
    }

    public static RegionBounds at(int x, int y, int z, long sizeX, long sizeY, long sizeZ) {
        return DOMAIN.requireContains(RegionBounds.at(x, y, z, sizeX, sizeY, sizeZ));
    }

    public static int minChunkX(RegionBounds bounds) { return bounds.minX() >> 4; }
    public static int maxChunkX(RegionBounds bounds) { return bounds.maxX() >> 4; }
    public static int minChunkZ(RegionBounds bounds) { return bounds.minZ() >> 4; }
    public static int maxChunkZ(RegionBounds bounds) { return bounds.maxZ() >> 4; }

    /** 玩家视角和前置距离是宿主交互规则，不属于蓝图的纯几何含义。 */
    public static RegionBounds inFrontOf(double playerX, double playerY, double playerZ,
        float playerYaw, BlueprintHeader header) {
        Objects.requireNonNull(header, "header");
        double yawRadians = Math.toRadians(playerYaw);
        double forwardX = -Math.sin(yawRadians);
        double forwardZ = Math.cos(yawRadians);
        double halfX = header.getSizeX() / 2.0D;
        double halfZ = header.getSizeZ() / 2.0D;
        double projectedHalf = Math.abs(forwardX) * halfX + Math.abs(forwardZ) * halfZ;
        double centerDistance = 3.0D + projectedHalf;
        return at(floorToInt(playerX + forwardX * centerDistance - halfX), floorToInt(playerY),
            floorToInt(playerZ + forwardZ * centerDistance - halfZ), header);
    }

    private static int floorToInt(double value) {
        double floor = Math.floor(value);
        if (!Double.isFinite(floor) || floor < Integer.MIN_VALUE || floor > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Placement coordinate is not finite or exceeds int range");
        }
        return (int) floor;
    }
}
