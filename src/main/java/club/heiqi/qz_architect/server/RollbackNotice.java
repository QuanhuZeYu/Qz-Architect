package club.heiqi.qz_architect.server;

import java.util.Objects;

/**
 * 一次「停服回滚」的留痕。
 *
 * <p>服务端停机时正在进行的放置作业会被同步回滚（{@code rollbackImmediatelyForServerStop}），而
 * 发起它的玩家此刻多半已经离线——只写日志的话，玩家下次进世界只会看到地形被改回去过，却不知道
 * 为什么。因此这条记录必须<b>跨会话保留</b>，在玩家下次登录时按名字匹配告知并删除。</p>
 *
 * <p>范围记的是<b>作用域 AABB</b>（与事务边界同义），格数是尝试还原的格数；{@code incomplete}
 * 表示回滚链中有任何一步失败——那种情况下通知必须如实说明，不能报成「已完整回滚」。</p>
 */
public final class RollbackNotice {

    private final String playerName;
    private final int dimensionId;
    private final int minX;
    private final int minY;
    private final int minZ;
    private final int maxX;
    private final int maxY;
    private final int maxZ;
    private final long restoredBlocks;
    private final boolean incomplete;
    private final long timestampMillis;

    public RollbackNotice(
        String playerName,
        int dimensionId,
        int minX,
        int minY,
        int minZ,
        int maxX,
        int maxY,
        int maxZ,
        long restoredBlocks,
        boolean incomplete,
        long timestampMillis) {
        this.playerName = Objects.requireNonNull(playerName, "playerName");
        if (playerName.isEmpty()) {
            throw new IllegalArgumentException("Rollback notice needs a player name");
        }
        if (restoredBlocks < 0L) {
            throw new IllegalArgumentException("Restored block count must be non-negative");
        }
        this.dimensionId = dimensionId;
        this.minX = minX;
        this.minY = minY;
        this.minZ = minZ;
        this.maxX = maxX;
        this.maxY = maxY;
        this.maxZ = maxZ;
        this.restoredBlocks = restoredBlocks;
        this.incomplete = incomplete;
        this.timestampMillis = timestampMillis;
    }

    /** @return 受影响玩家名（离线玩家按名字匹配；本仓目前只有 owner 能放置） */
    public String getPlayerName() {
        return playerName;
    }

    public int getDimensionId() {
        return dimensionId;
    }

    public int getMinX() {
        return minX;
    }

    public int getMinY() {
        return minY;
    }

    public int getMinZ() {
        return minZ;
    }

    public int getMaxX() {
        return maxX;
    }

    public int getMaxY() {
        return maxY;
    }

    public int getMaxZ() {
        return maxZ;
    }

    /**
     * @return 尝试还原的格数 = 作业在 SNAPSHOT 阶段统计的「需要改变的格数」（不是快照覆盖的作用域体积，
     *         也不是「已确认还原」的格数；完整性看 {@link #isIncomplete()}）
     */
    public long getRestoredBlocks() {
        return restoredBlocks;
    }

    /** @return 回滚链是否未完整完成 */
    public boolean isIncomplete() {
        return incomplete;
    }

    public long getTimestampMillis() {
        return timestampMillis;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof RollbackNotice)) {
            return false;
        }
        RollbackNotice that = (RollbackNotice) other;
        return dimensionId == that.dimensionId
            && minX == that.minX
            && minY == that.minY
            && minZ == that.minZ
            && maxX == that.maxX
            && maxY == that.maxY
            && maxZ == that.maxZ
            && restoredBlocks == that.restoredBlocks
            && incomplete == that.incomplete
            && timestampMillis == that.timestampMillis
            && playerName.equals(that.playerName);
    }

    @Override
    public int hashCode() {
        int result = playerName.hashCode();
        result = 31 * result + dimensionId;
        result = 31 * result + minX;
        result = 31 * result + minY;
        result = 31 * result + minZ;
        result = 31 * result + maxX;
        result = 31 * result + maxY;
        result = 31 * result + maxZ;
        result = 31 * result + Long.hashCode(restoredBlocks);
        result = 31 * result + (incomplete ? 1 : 0);
        result = 31 * result + Long.hashCode(timestampMillis);
        return result;
    }

    @Override
    public String toString() {
        return "RollbackNotice{player=" + playerName + ", dimension=" + dimensionId
            + ", range=(" + minX + "," + minY + "," + minZ + ")-(" + maxX + "," + maxY + "," + maxZ
            + "), restored=" + restoredBlocks + ", incomplete=" + incomplete + "}";
    }
}
