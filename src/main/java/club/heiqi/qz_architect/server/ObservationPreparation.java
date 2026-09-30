package club.heiqi.qz_architect.server;

import java.io.IOException;

import club.heiqi.qz_architect.blueprint.io.BlueprintDecodePolicy;
import club.heiqi.qz_architect.blueprint.io.IndexedBlueprint;
import club.heiqi.qz_architect.blueprint.placement.PlacementBlueprints;

/**
 * 一份投影观察面的跨 tick 定义准备：持有 QZBP 定义租约，按共享预算推进索引屏障。
 *
 * <p><b>为什么必须跨 tick</b>：{@link IndexedBlueprint#advance()} 每次至多校验一个 cell，而
 * {@link IndexedBlueprint#getCell(long)} 在 {@link IndexedBlueprint#isReady()} 之前抛出
 * {@link IllegalStateException}。生产观察面若在打开后立刻构造变换游标，第一次逐格规划就会捕获该异常
 * 并把整格判成不支持；因此准备阶段必须持久持有租约，在多个 tick 内按预算推进，ready 之后才构造游标并安装。</p>
 *
 * <p><b>预算有界</b>：{@link #advance(int)} 只消耗调用方给出的剩余单位数；注册表用一个每 tick 总量固定的
 * 共享预算轮转全部投影，不随投影数量无限推进，也不让单个大蓝图吃满一个 tick。</p>
 *
 * <p><b>失败退避</b>：打开或推进失败由调用方记录诊断并按 {@link #retryDelayTicks(int)} 退避；
 * 退避期内不得重开定义，也不得每 tick 刷 WARN。</p>
 */
final class ObservationPreparation implements AutoCloseable {

    /** 失败后的首次退避（tick）。 */
    static final long BASE_RETRY_TICKS = 40L;
    /** 退避上界：指数增长到此封顶，保证有界。 */
    static final long MAX_RETRY_TICKS = 600L;

    private final IndexedBlueprint definition;
    private boolean failed;
    private boolean transferred;
    private boolean closed;

    private ObservationPreparation(IndexedBlueprint definition) {
        this.definition = definition;
    }

    /** 打开一份定义租约；失败由调用方捕获记录，不在这里吞掉诊断。 */
    static ObservationPreparation open(byte[] qzbp, BlueprintDecodePolicy policy) throws IOException {
        return new ObservationPreparation(PlacementBlueprints.openBuild(qzbp, policy));
    }

    /**
     * 在共享预算内推进索引屏障；一次 {@code advance} 至多校验一个 cell。
     *
     * @return 实际消耗的推进单位数；已 ready、已移交或已失败时为 0
     */
    int advance(int budget) throws IOException {
        if (budget <= 0 || failed || transferred) {
            return 0;
        }
        int used = 0;
        try {
            while (used < budget && !definition.isReady()) {
                definition.advance();
                used++;
            }
        } catch (IOException | RuntimeException | LinkageError failure) {
            failed = true;
            throw failure;
        }
        return used;
    }

    boolean isReady() {
        return !failed && !transferred && definition.isReady();
    }

    boolean isFailed() {
        return failed;
    }

    /** 只读用途（诊断 / 测试）；所有权移交后为 null。 */
    IndexedBlueprint definition() {
        return transferred ? null : definition;
    }

    /** 把租约所有权交给观察面；此后 {@link #close()} 不再关闭它。 */
    IndexedBlueprint detach() {
        transferred = true;
        return definition;
    }

    @Override
    public void close() throws IOException {
        // 失败也必须关闭：advance 会把 definition 置为永久失败，但租约仍占着文件句柄与临时文件；
        // 只有已移交（transferred）时所有权不在本对象。重复 close 由 closed 挡住。
        if (!transferred && !closed) {
            closed = true;
            definition.close();
        }
    }

    /**
     * 有界退避：从 {@link #BASE_RETRY_TICKS} 起按失败次数翻倍，封顶 {@link #MAX_RETRY_TICKS}。
     *
     * @param failures 连续失败次数（从 1 起）
     * @return 本次应等待的 tick 数
     */
    static long retryDelayTicks(int failures) {
        if (failures <= 1) {
            return BASE_RETRY_TICKS;
        }
        long delay = BASE_RETRY_TICKS;
        for (int attempt = 1; attempt < failures && delay < MAX_RETRY_TICKS; attempt++) {
            delay = Math.min(MAX_RETRY_TICKS, delay * 2L);
        }
        return delay;
    }
}
