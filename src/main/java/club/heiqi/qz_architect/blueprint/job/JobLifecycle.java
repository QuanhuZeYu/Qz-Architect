package club.heiqi.qz_architect.blueprint.job;

/**
 * 作业生命周期的<b>状态机</b>：持有一个 {@link BlueprintJobStage}，只允许沿迁移矩阵前进。
 *
 * <p><b>非法迁移抛异常而不是静默忽略</b>：静默忽略会让流水线「看起来在推进」（调用方以为状态变了），
 * 而真实阶段没动——这正是异步流水线最难查的一类问题。抛 {@link IllegalStateException} 让它当场炸在调用处。</p>
 *
 * <p><b>取消与暂停只在迁移点受理</b>（用户口径）：状态机的每次迁移就是一个迁移点，调用方在迁移点检查取消
 * 并调用 {@link #advanceTo} 迁移到 {@link BlueprintJobStage#CANCELLED}。本类不主动轮询任何外部信号——
 * 「谁在什么时候检查」是流水线的责任，状态机只保证「检查到之后，迁移是合法的、且终态只发生一次」。</p>
 */
public final class JobLifecycle {

    private BlueprintJobStage stage;
    private BlueprintJobStage pausedFrom;

    /**
     * @param initial 初始阶段；不得为 null、终态或 {@link BlueprintJobStage#PAUSED}（暂停必须是「从某处暂停」）
     */
    public JobLifecycle(BlueprintJobStage initial) {
        if (initial == null) {
            throw new IllegalArgumentException("Initial stage must not be null");
        }
        if (initial.isTerminal() || initial == BlueprintJobStage.PAUSED) {
            throw new IllegalArgumentException("Initial stage must be an active stage: " + initial);
        }
        this.stage = initial;
    }

    /** @return 当前阶段 */
    public BlueprintJobStage stage() {
        return stage;
    }

    /** @return 是否已到终态 */
    public boolean isTerminal() {
        return stage.isTerminal();
    }

    /** @return 是否处于暂停 */
    public boolean isPaused() {
        return stage == BlueprintJobStage.PAUSED;
    }

    /**
     * 迁移到目标阶段。
     *
     * @param next 目标阶段
     * @throws IllegalArgumentException next 为 null
     * @throws IllegalStateException    迁移不在 {@link BlueprintJobStage#allowedNext()} 内（含终态之后的一切迁移）
     */
    public void advanceTo(BlueprintJobStage next) {
        if (next == null) {
            throw new IllegalArgumentException("Next stage must not be null");
        }
        if (!stage.allowedNext().contains(next)) {
            throw new IllegalStateException("Illegal blueprint job transition: " + stage + " -> " + next);
        }
        if (next == BlueprintJobStage.PAUSED) {
            pausedFrom = stage;
        }
        stage = next;
    }

    /**
     * 请求暂停。
     *
     * <p><b>语义边界（独立审查实测过）</b>：已暂停或已终态时是 <b>no-op</b>（幂等，便于在多个迁移点重复
     * 调用）；但按矩阵不允许暂停的阶段（例如尚未开始的 {@link BlueprintJobStage#CREATED}）会抛
     * {@link IllegalStateException}——不静默忽略：静默忽略会让调用方以为作业已暂停。</p>
     *
     * @throws IllegalStateException 当前阶段不允许暂停
     */
    public void pause() {
        if (isTerminal() || isPaused()) {
            return;
        }
        if (!stage.allowedNext().contains(BlueprintJobStage.PAUSED)) {
            throw new IllegalStateException("Stage cannot be paused: " + stage);
        }
        advanceTo(BlueprintJobStage.PAUSED);
    }

    /**
     * 结束作业：成功必须<b>先收口再落终态</b>，失败直接落 {@link BlueprintJobStage#FAILED}。
     *
     * <p><b>为什么把「收口」写进状态机而不是留给调用方</b>：捕获侧的成功路径原本由调用方自己从
     * {@link BlueprintJobStage#ENCODING} 直接跳 {@link BlueprintJobStage#DONE}，而矩阵不含这条边 ⇒ 抛出的
     * {@link IllegalStateException} 被流水线的 catch 吞成失败回执、蓝图字节根本不产出，单测却全绿（S9-1 回归）。
     * 「作业如何结束」是状态机的语义，放在这里纯 JVM 用例就能钉住；留在调用方则只能靠真实世界端到端复现。</p>
     *
     * @param success 是否成功
     * @throws IllegalStateException 已是终态，或当前阶段无法收口（例如尚未开始的 {@link BlueprintJobStage#CREATED}）
     */
    public void finish(boolean success) {
        if (isTerminal()) {
            throw new IllegalStateException("Job already finished as " + stage);
        }
        if (success) {
            if (stage != BlueprintJobStage.FINALIZING) {
                advanceTo(BlueprintJobStage.FINALIZING);
            }
            advanceTo(BlueprintJobStage.DONE);
        } else {
            advanceTo(BlueprintJobStage.FAILED);
        }
    }

    /**
     * 从暂停恢复：回到暂停前的那个阶段。
     *
     * @throws IllegalStateException 当前不在暂停态
     */
    public void resume() {
        if (!isPaused()) {
            throw new IllegalStateException("Job is not paused: " + stage);
        }
        BlueprintJobStage target = pausedFrom;
        pausedFrom = null;
        // 直接还原而不走 advanceTo：暂停前的阶段按定义就是合法的恢复目标，
        // 还原本身不应被矩阵再解释一次（矩阵管的是「新目标」）
        stage = target;
    }
}
