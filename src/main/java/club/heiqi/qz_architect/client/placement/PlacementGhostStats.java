package club.heiqi.qz_architect.client.placement;

/**
 * 幽灵预览的只读统计快照。
 *
 * <p>这是<b>本地预检读数</b>，不是服务端权威结论：它来自客户端逐 cell 的可见方块扫描与可表达性
 * 判定，与服务端 preflight 的容器 NBT 门控等语义可能不同。UI 必须标注来源，不得把它当成拒绝/通过
 * 的判据。</p>
 *
 * <p>{@code unknown} 是「尚未扫描完」的格数，不是「无法判定」：扫描按 cell 轮转推进，
 * 因此它同时充当扫描进度读数。</p>
 */
public final class PlacementGhostStats {

    /** 尚无会话时的空读数。 */
    public static final PlacementGhostStats EMPTY = new PlacementGhostStats(0L, 0L, 0L, 0L);

    private final long totalCells;
    private final long occupiedCells;
    private final long unknownCells;
    private final long unsupportedCells;

    public PlacementGhostStats(long totalCells, long occupiedCells, long unknownCells, long unsupportedCells) {
        this.totalCells = totalCells;
        this.occupiedCells = occupiedCells;
        this.unknownCells = unknownCells;
        this.unsupportedCells = unsupportedCells;
    }

    /** 当前放置作用域内的总格数（无层规格时即整份蓝图体积）。 */
    public long getTotalCells() {
        return totalCells;
    }

    /** 目标区域内已被非空气方块占用的格数（STRICT 模式下会导致服务端拒绝）。 */
    public long getOccupiedCells() {
        return occupiedCells;
    }

    /** 尚未完成扫描的格数。 */
    public long getUnknownCells() {
        return unknownCells;
    }

    /** 当前变换下无法表达的格数。 */
    public long getUnsupportedCells() {
        return unsupportedCells;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof PlacementGhostStats)) {
            return false;
        }
        PlacementGhostStats that = (PlacementGhostStats) other;
        return totalCells == that.totalCells
            && occupiedCells == that.occupiedCells
            && unknownCells == that.unknownCells
            && unsupportedCells == that.unsupportedCells;
    }

    @Override
    public int hashCode() {
        int result = Long.hashCode(totalCells);
        result = 31 * result + Long.hashCode(occupiedCells);
        result = 31 * result + Long.hashCode(unknownCells);
        result = 31 * result + Long.hashCode(unsupportedCells);
        return result;
    }
}
