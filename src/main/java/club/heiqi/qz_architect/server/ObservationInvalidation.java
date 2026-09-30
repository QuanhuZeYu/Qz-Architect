package club.heiqi.qz_architect.server;

import java.util.Objects;

/** 服务端观察失效事件；值对象使同一事件重复到达时可以合并。 */
public final class ObservationInvalidation {
    public enum InvalidationReason {
        CHUNK_LOAD, CHUNK_UNLOAD, BLOCK_CHANGE, BUILD_WRITE, TARGET_CHANGE,
        SUBSCRIPTION_STOPPED, MOVE, RECONNECT, PERMISSION, RULE_GENERATION,
        PROJECTION_DELETED, TICK_RECHECK
    }

    public static final class ChunkPos {
        private final int dimension; private final int x; private final int z;
        public ChunkPos(int dimension, int x, int z) { this.dimension = dimension; this.x = x; this.z = z; }
        public int dimension() { return dimension; } public int getDimension() { return dimension; }
        public int x() { return x; } public int getX() { return x; }
        public int z() { return z; } public int getZ() { return z; }
        @Override public boolean equals(Object o) { return o instanceof ChunkPos && dimension == ((ChunkPos)o).dimension && x == ((ChunkPos)o).x && z == ((ChunkPos)o).z; }
        @Override public int hashCode() { int h = 31 * dimension + x; return 31 * h + z; }
        @Override public String toString() { return "ChunkPos(" + dimension + "," + x + "," + z + ")"; }
    }

    public static final class CellKey {
        private final int dimension; private final int x; private final int y; private final int z;
        public CellKey(int dimension, int x, int y, int z) { this.dimension = dimension; this.x = x; this.y = y; this.z = z; }
        public int dimension() { return dimension; } public int getDimension() { return dimension; }
        public int x() { return x; } public int getX() { return x; }
        public int y() { return y; } public int getY() { return y; }
        public int z() { return z; } public int getZ() { return z; }
        public ChunkPos chunk() { return new ChunkPos(dimension, x >> 4, z >> 4); }
        @Override public boolean equals(Object o) { if (!(o instanceof CellKey)) return false; CellKey c=(CellKey)o; return dimension==c.dimension&&x==c.x&&y==c.y&&z==c.z; }
        @Override public int hashCode() { int h=31*dimension+x; return 31*(31*h+y)+z; }
        @Override public String toString() { return "CellKey(" + dimension + "," + x + "," + y + "," + z + ")"; }
    }

    private final long projectionId;
    private final ChunkPos chunk;
    private final CellKey cell;
    private final InvalidationReason reason;
    private final long sequence;
    private ObservationInvalidation(long projectionId, ChunkPos chunk, CellKey cell, InvalidationReason reason, long sequence) {
        if (projectionId <= 0L || sequence <= 0L) throw new IllegalArgumentException("失效事件身份无效");
        this.projectionId = projectionId; this.chunk = chunk; this.cell = cell;
        this.reason = Objects.requireNonNull(reason, "reason"); this.sequence = sequence;
    }
    public static ObservationInvalidation chunk(long projectionId, ChunkPos chunk, InvalidationReason reason, long sequence) {
        return new ObservationInvalidation(projectionId, Objects.requireNonNull(chunk, "chunk"), null, reason, sequence);
    }
    public static ObservationInvalidation cell(long projectionId, CellKey cell, InvalidationReason reason, long sequence) {
        Objects.requireNonNull(cell, "cell"); return new ObservationInvalidation(projectionId, cell.chunk(), cell, reason, sequence);
    }
    public long projectionId() { return projectionId; } public long getProjectionId() { return projectionId; }
    public ChunkPos chunk() { return chunk; } public ChunkPos getChunk() { return chunk; }
    public CellKey cell() { return cell; } public CellKey getCell() { return cell; }
    public InvalidationReason reason() { return reason; } public InvalidationReason getReason() { return reason; }
    public long sequence() { return sequence; } public long getSequence() { return sequence; }
    public boolean isChunkInvalidation() { return cell == null; }
    public Object coalescingKey() { return cell == null ? chunk : cell; }
    @Override public boolean equals(Object o) { if (!(o instanceof ObservationInvalidation)) return false; ObservationInvalidation i=(ObservationInvalidation)o; return projectionId==i.projectionId&&Objects.equals(chunk,i.chunk)&&Objects.equals(cell,i.cell)&&reason==i.reason; }
    @Override public int hashCode() { return Objects.hash(projectionId, chunk, cell, reason); }
}
