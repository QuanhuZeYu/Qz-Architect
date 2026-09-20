package club.heiqi.qz_architect.server;

/**
 * 主线程逐格执行的共享时间预算；每次 step 开始重置，供给与守卫的耗时也计入。
 *
 * <p>首格始终允许尝试，避免极小预算或昂贵供给让已就绪的游标永久不动；后续格子只在 deadline
 * 之前开始。单格及其平台调用不可抢占，完成后在下一格边界让出。缺列时仍由执行器立即退出、
 * 保留游标，不能为满足最小进展重复供给或空转。计数上界、相位切换与同步恢复由执行器负责。</p>
 */
final class CellWorkBudget {

    private long deadline;
    private boolean cellStarted;

    void start(long budgetNanos) {
        deadline = System.nanoTime() + budgetNanos;
        cellStarted = false;
    }

    boolean tryStartCell() {
        if (cellStarted && !hasTimeLeft()) {
            return false;
        }
        cellStarted = true;
        return true;
    }

    boolean hasTimeLeft() {
        return System.nanoTime() - deadline < 0L;
    }
}
