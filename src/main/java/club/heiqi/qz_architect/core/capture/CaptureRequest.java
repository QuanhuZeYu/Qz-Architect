package club.heiqi.qz_architect.core.capture;

import java.util.UUID;

/** 服务端接管时固定的请求快照，各轴以 long 独立表达和校验尺寸。 */
public final class CaptureRequest {

    public final UUID id = UUID.randomUUID();
    public final UUID owner;
    public final String world, name;
    public final long minX, minY, minZ, maxX, maxY, maxZ;

    public CaptureRequest(UUID owner, String world, String name, long x1, long y1, long z1, long x2, long y2, long z2) {
        this.owner = owner;
        this.world = world;
        this.name = name;
        minX = Math.min(x1, x2);
        minY = Math.min(y1, y2);
        minZ = Math.min(z1, z2);
        maxX = Math.max(x1, x2);
        maxY = Math.max(y1, y2);
        maxZ = Math.max(z1, z2);
        Math.addExact(Math.subtractExact(maxX, minX), 1);
        Math.addExact(Math.subtractExact(maxY, minY), 1);
        Math.addExact(Math.subtractExact(maxZ, minZ), 1);
    }

    public long sizeX() {
        return maxX - minX + 1;
    }

    public long sizeY() {
        return maxY - minY + 1;
    }

    public long sizeZ() {
        return maxZ - minZ + 1;
    }
}
