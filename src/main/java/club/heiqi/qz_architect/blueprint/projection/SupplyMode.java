package club.heiqi.qz_architect.blueprint.projection;

/** 供料意图；预算水位与当下欠料是两种独立基准，动态补料不受预算封顶。 */
public enum SupplyMode {
    NORMAL,
    REPLENISH;

    /** 非负输入先比较再相减，避免减法溢出；B 包含 reserved。 */
    public long missing(long budget, long supplied, long demand, long balance) {
        if (budget < 0L || supplied < 0L || demand < 0L || balance < 0L) {
            throw new IllegalArgumentException("Supply quantities must be non-negative");
        }
        if (this == NORMAL) {
            return supplied >= budget ? 0L : budget - supplied;
        }
        return balance >= demand ? 0L : demand - balance;
    }
}
