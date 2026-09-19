package club.heiqi.qz_architect.blueprint.transfer;

/**
 * 传输片的划分（设计稿 2.10 / S7）。
 *
 * <p><b>片与段严格区分</b>：段是执行单元（大小由服务端内存与 tick 预算支配），片是传输单元
 * （大小由往返开销与单次重传代价支配）——两套划分独立计算，不得互相绑定。本类只管片。</p>
 *
 * <p><b>片边界落在 cell 边界</b>：QZBP 的 cell 就是 16x16x16 的 cube（{@code CubicCell.EDGE = 16}），
 * 因此"每片整数个 cell"天然对齐到 cube 边界（用户 2026-09-19 裁定：分片单元 = 存档内部的 16^3 cube）。</p>
 *
 * <p><b>片上界运行态可调</b>：{@code cellsPerShard} 由调用方传入（配置层读取），本类不写死常量——
 * 标定前不固化量级（设计稿 七-10）。</p>
 *
 * <p><b>空蓝图</b>：{@code cellCount == 0} 时没有任何片（{@code shardCount() == 0}），调用方直接
 * 产出 header 即可；任何片索引都会被拒绝。</p>
 */
public final class ShardPlan {

    private final long cellCount;
    private final int cellsPerShard;
    private final int shardCount;

    private ShardPlan(long cellCount, int cellsPerShard, int shardCount) {
        this.cellCount = cellCount;
        this.cellsPerShard = cellsPerShard;
        this.shardCount = shardCount;
    }

    /**
     * 构造划分。
     *
     * @param cellCount     整份 QZBP 的 cell 数（每个 cell 是一个 16^3 cube）
     * @param cellsPerShard 每片最多包含的 cell 数（运行态可调，必须为正）
     * @return 划分
     */
    public static ShardPlan of(long cellCount, int cellsPerShard) {
        if (cellCount < 0L) {
            throw new IllegalArgumentException("Cell count must not be negative: " + cellCount);
        }
        if (cellsPerShard <= 0) {
            throw new IllegalArgumentException("Cells per shard must be positive: " + cellsPerShard);
        }
        // 先除后补余数：不用 (cellCount + cellsPerShard - 1) / cellsPerShard——后者在 cellCount 接近
        // Long.MAX_VALUE 时会先溢出成负数，算出「负片数」这种既不拒绝也不正确的划分（第 64 路 R64-O2）。
        long count = cellCount / cellsPerShard + (cellCount % cellsPerShard == 0L ? 0L : 1L);
        if (count > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Shard count exceeds its integer domain: " + count);
        }
        return new ShardPlan(cellCount, cellsPerShard, (int) count);
    }

    /** @return 整份 QZBP 的 cell 数 */
    public long cellCount() {
        return cellCount;
    }

    /** @return 每片最多包含的 cell 数（运行态可调项） */
    public int cellsPerShard() {
        return cellsPerShard;
    }

    /** @return 片数（空蓝图为 0） */
    public int shardCount() {
        return shardCount;
    }

    /** @return 该片覆盖的第一个 cell 索引（含） */
    public long fromCell(int shardIndex) {
        requireShard(shardIndex);
        return (long) shardIndex * (long) cellsPerShard;
    }

    /** @return 该片覆盖的结束 cell 索引（不含；末片取余数） */
    public long toCell(int shardIndex) {
        requireShard(shardIndex);
        long end = fromCell(shardIndex) + (long) cellsPerShard;
        return Math.min(cellCount, end);
    }

    /** @return 该片包含的 cell 数（末片可少于 {@link #cellsPerShard()}） */
    public int cellsInShard(int shardIndex) {
        return (int) (toCell(shardIndex) - fromCell(shardIndex));
    }

    /**
     * 该 cell 属于哪一片。
     *
     * @param cellIndex cell 索引（必须落在 {@code [0, cellCount)}）
     * @return 片索引
     */
    public int shardOf(long cellIndex) {
        if (cellIndex < 0L || cellIndex >= cellCount) {
            throw new IllegalArgumentException("Cell index is outside the blueprint: " + cellIndex);
        }
        return (int) (cellIndex / (long) cellsPerShard);
    }

    /** @return 是否没有任何片（空蓝图） */
    public boolean isEmpty() {
        return shardCount == 0;
    }

    private void requireShard(int shardIndex) {
        if (shardIndex < 0 || shardIndex >= shardCount) {
            throw new IndexOutOfBoundsException(
                "Shard index is outside the plan: " + shardIndex + " of " + shardCount);
        }
    }

    @Override
    public String toString() {
        return "ShardPlan[cells=" + cellCount + ", perShard=" + cellsPerShard + ", shards=" + shardCount + "]";
    }
}
