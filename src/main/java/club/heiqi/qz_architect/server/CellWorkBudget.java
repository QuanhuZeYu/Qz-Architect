package club.heiqi.qz_architect.server;

/**
 * 主线程本 tick 共用的协作预算，供给、守卫和结算均使用同一截止时间。
 *
 * <p>任何工作开始前都检查时间，不给每个消费者赠送首格。已进入的单格、有限组和账内提交
 * 不可抢占，完成后才让出；因此这是协作上界，不是绝对墙钟限时。公平性由注册表轮转负责。
 * 注册表每 tick 新建一个实例并读取当下配置；同一实例贯穿该 tick 的所有轮次，阶段重入不重置截止时间，
 * 区块供给也用该实例身份避免重复刷新每 tick 加载配额。</p>
 */
final class CellWorkBudget implements club.heiqi.qz_architect.blueprint.execution.ExecutionBudget {

    private long deadline;
    private int remainingChunks;

    void start(long budgetNanos) {
        deadline = System.nanoTime() + budgetNanos;
        remainingChunks = club.heiqi.qz_architect.integration.ServerPlacementConfig.getChunksPerTick();
    }

    /** 全局轮转中的所有供给者共用列配额，阶段重入不能重置。 */
    boolean tryStartChunk() {
        if (!hasTimeLeft() || remainingChunks <= 0) return false;
        remainingChunks--;
        return true;
    }

    boolean hasChunkCapacity() { return remainingChunks > 0; }

    boolean tryStartCell() {
        return hasTimeLeft();
    }

    @Override
    public boolean hasTimeLeft() {
        return System.nanoTime() - deadline < 0L;
    }
}
