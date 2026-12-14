package club.heiqi.qz_architect.core.capture;

/** 捕获单元的连续前沿。完成表示已解释并写入临时本体，整张蓝图仍以作业终态确认保存。 */
public final class CaptureProgress {

    public static final int UNIT_SIZE = 16;
    public final long minX, minY, minZ, sizeX, sizeY, sizeZ;
    public final long completedUnits, startedUnits, totalUnits;

    public CaptureProgress(CaptureRequest request, long completedUnits, long startedUnits) {
        this(request.minX, request.minY, request.minZ, request.sizeX(), request.sizeY(), request.sizeZ(),
            completedUnits, startedUnits);
    }

    public CaptureProgress(long minX, long minY, long minZ, long sizeX, long sizeY, long sizeZ, long completedUnits,
        long startedUnits) {
        if (sizeX <= 0 || sizeY <= 0 || sizeZ <= 0) throw new IllegalArgumentException("非法捕获尺寸");
        Math.addExact(minX, sizeX - 1);
        Math.addExact(minY, sizeY - 1);
        Math.addExact(minZ, sizeZ - 1);
        this.minX = minX;
        this.minY = minY;
        this.minZ = minZ;
        this.sizeX = sizeX;
        this.sizeY = sizeY;
        this.sizeZ = sizeZ;
        totalUnits = Math.multiplyExact(Math.multiplyExact(unitsX(), unitsY()), unitsZ());
        if (completedUnits < 0 || completedUnits > startedUnits || startedUnits > totalUnits)
            throw new IllegalArgumentException("捕获单元前沿越界");
        this.completedUnits = completedUnits;
        this.startedUnits = startedUnits;
    }

    public long unitsX() {
        return (sizeX - 1) / UNIT_SIZE + 1;
    }

    public long unitsY() {
        return (sizeY - 1) / UNIT_SIZE + 1;
    }

    public long unitsZ() {
        return (sizeZ - 1) / UNIT_SIZE + 1;
    }

    /** 竖直连续，随后推进z与x，与现场采集顺序一致。 */
    public long ordinal(long x, long y, long z) {
        return Math.addExact(Math.multiplyExact(Math.addExact(Math.multiplyExact(x, unitsZ()), z), unitsY()), y);
    }
}
