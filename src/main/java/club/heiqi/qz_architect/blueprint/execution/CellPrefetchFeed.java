package club.heiqi.qz_architect.blueprint.execution;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.CellSource;
import club.heiqi.qz_architect.blueprint.model.CubicCell;

/**
 * 受限异步预取的来源供给（§6.5 文件读写／索引、§6.7 同步来源与异步 IO 的衔接）：IO 域经
 * {@link SerialCellReadPort} <b>持有来源租约</b>并按 cell 线性序有界预取（{@link CellReadSequence}），
 * owner 只消费<b>按序就绪</b>的不可变 cell——定位与解码（读取）与扫描（消费）分属不同执行能力，
 * 磁盘来源的等待可与计算重叠；主线程不必自己碰 seek 句柄与页文件。
 *
 * <p><b>消费契约（单调）</b>：{@link #isCellReady} 为真（读取成功、失败或取消<b>已按位完成</b>）
 * 的 cell 才允许 {@link #getCell}；getCell 只按 cell 线性序单调消费——同一 cell 可重复读，
 * 回退读已淘汰的旧 cell 与未就绪 cell 一样按 {@link IllegalStateException} 拒绝。「未就绪」是
 * 推进节拍问题不是读失败：读取失败按位携带，getCell 原样上抛（IOException 不改写）。</p>
 *
 * <p><b>受限</b>：已发出未提交读取不超过预取窗口（§6.6 重排窗口），窗口由装配方给定、与蓝图
 * 大小无关；{@link #advance} 每次只把窗口补满，读取数有界。{@link #drainReady} 的排空节流
 * 再把「已交付未消费」钉在窗口高水位内（窗口＋当前可重读一格）——总管道深度（在途＋就绪缓存）
 * 不超过两个窗口加一格，不会退化成「缓存全部蓝图」。{@link #start} 必须在来源完成校验（如
 * {@code IndexedBlueprint.isReady()}）之后调用——校验完成前的读取按失败交付。</p>
 *
 * <p><b>责任</b>：本件<b>接管来源租约的归还责任</b>（§6.7「IO 域持有来源租约」）：{@link #close}
 * 先取消预取（必成功）再归还租约（可失败）；归还失败时保留责任可重试（重复 close 就是重试，
 * 与「责任收敛成功才撤销登记」同口径），成功后 close 幂等。取消只是停止供给，不释放仍被
 * 使用的来源。</p>
 *
 * <p><b>线程域</b>：{@link #advance} 由读取所有者（IO 域）调用；其余方法只由绑定 owner 调用
 * （完成回调经 {@link OwnerMailbox} 回到 owner 才进入就绪缓存）。</p>
 */
public final class CellPrefetchFeed implements CellSource, AutoCloseable {

    private final CellSource source;
    private final AutoCloseable lease;
    private final int window;
    private final OwnerMailbox mailbox;
    private final SerialCellReadPort port;
    /** 就绪缓存（owner 域）：按位完成的结果；消费单调，{@link #getCell} 顺带淘汰更早的位。 */
    private final Map<Long, ReadResult<CubicCell>> ready = new LinkedHashMap<Long, ReadResult<CubicCell>>();
    private CellReadSequence sequence;
    // 随机伙伴只占一个独立槽；仍由同一串行端口读，回执不受顺序预取高水位阻塞。
    private final OwnerMailbox companionMailbox = new OwnerMailbox();
    private long companionIndex = -1L;
    private PendingRead companionRead;
    private ReadResult<CubicCell> companionResult;
    private boolean started;
    private boolean closed;

    /**
     * @param source   可读来源（getCell 需就绪后使用；本件只做预取供给，不校验来源）
     * @param lease    来源租约（可与 {@code source} 同一对象）；本件接管其归还责任
     * @param window   预取窗口上界（已发出未提交读取数；至少 1）
     * @param mailbox  owner 邮箱（完成回执的投递通道；构造线程即 owner）
     */
    public CellPrefetchFeed(CellSource source, AutoCloseable lease, int window, OwnerMailbox mailbox) {
        this.source = Objects.requireNonNull(source, "source");
        this.lease = Objects.requireNonNull(lease, "lease");
        this.mailbox = Objects.requireNonNull(mailbox, "mailbox");
        if (window < 1) {
            throw new IllegalArgumentException("Prefetch window must be positive: " + window);
        }
        this.window = window;
        this.port = new SerialCellReadPort(source, mailbox);
    }

    /**
     * 开始按序预取（幂等）：<b>来源完成校验之后</b>调用——校验完成前的读取按失败交付，
     * 不是可重试的等待。
     */
    public void start() {
        if (started) {
            return;
        }
        if (closed) {
            throw new IllegalStateException("Prefetch feed is closed");
        }
        started = true;
        sequence = CellReadSequence.start(port, source.getCellCount(), window,
            new CellReadSequence.IndexedCompletion() {

                @Override
                public void complete(long index, ReadResult<CubicCell> result) {
                    ready.put(index, result);
                }
            });
    }

    /**
     * 读取所有者（IO 域）推进：把预取窗口补满（每 cell 一次串行读取）。
     *
     * @return 本次实际读取的 cell 数（0 = 未启动、已收敛或窗口已满）
     */
    public int advance(ExecutionBudget budget) {
        Objects.requireNonNull(budget, "budget");
        if (!started || closed) {
            return 0;
        }
        return port.advance(budget);
    }

    /**
     * 把一次受限推进挂到串行 IO 域（§6.5 文件读写／索引）：owner <b>不</b>在这里读盘。
     *
     * <p>幂等：已有在途推进（{@link SerialCellReadPort#beginAdvance()} 未归还）时直接返回 false，
     * 因此 owner 每 tick 无脑调用即可——窗口由序列自身的有界重排保证，重复请求不会放大在途读取数。</p>
     *
     * @return true 表示本次已受理；false 表示未启动/已收敛/已有在途/提交被拒（均可下一 tick 重试）
     */
    public boolean requestAdvance(ReadPump pump, int maxReads) {
        Objects.requireNonNull(pump, "pump");
        if (maxReads < 1) {
            // 契约违规必须在取推进权之前暴露：否则非法上界会在执行域里变成一次「永不归还」的推进。
            throw new IllegalArgumentException("Read bound must be positive: " + maxReads);
        }
        if (!started || closed || !port.beginAdvance()) {
            return false;
        }
        try {
            pump.submit(port, maxReads);
            return true;
        } catch (RuntimeException rejected) {
            // 执行域已收敛或队列已满：归还推进权，由 owner 下一 tick 重试（背压而非静默丢读取）。
            port.endAdvance();
            return false;
        }
    }

    /**
     * owner 排空完成回执（按序结果进入就绪缓存）；返回实际执行的回执数。
     *
     * <p><b>排空节流即背压</b>：就绪缓存越过「窗口＋当前可重读一格」的高水位就停止排空——
     * 未排空的回执停在邮箱里，序列的提交位因此不再前进，预取窗口随即被在途读占满、停止补发
     * （§6.6「窗口满时停止预取」）。于是总管道深度有界：在途未提交 ≤ 窗口、已交付未消费 ≤
     * 窗口＋1，不会随蓝图增大而缓存整份蓝图。单调消费下就绪区间连续、消费位始终可读，
     * 节流不会饿死消费者（窗口 ≥ 1 时消费位自身不占窗口，留一格给重读）。</p>
     */
    public int drainReady() {
        int drained = companionMailbox.drain(1);
        while (ready.size() <= window) {
            int ran = mailbox.drain(1);
            if (ran == 0) {
                break;
            }
            drained += ran;
        }
        return drained;
    }

    /**
     * @return 该 cell 是否已按位完成（成功、失败或取消均可消费）；只读查询，不推进
     */
    public boolean isCellReady(long cellIndex) {
        return ready.containsKey(cellIndex);
    }

    /**
     * 请求一个伙伴 cell；返回其是否已就绪，绝不在 owner 同步读取。
     * 同时只允许一个未完成请求；完成后切换索引即释放旧伙伴。伙伴消费不移动顺序预取位。
     */
    public boolean requestCompanion(long cellIndex) {
        if (!started || closed) throw new IllegalStateException("Prefetch feed is not active");
        if (cellIndex < 0 || cellIndex >= getCellCount()) throw new IndexOutOfBoundsException("Cell " + cellIndex);
        if (ready.containsKey(cellIndex)) return true;
        if (companionIndex == cellIndex) return companionResult != null;
        if (companionRead != null && companionResult == null) {
            throw new IllegalStateException("Another companion read is pending");
        }
        companionIndex = cellIndex;
        companionResult = null;
        companionRead = port.request(cellIndex, companionMailbox, result -> {
            if (!closed) companionResult = result;
        });
        return false;
    }

    /** 只消费已请求的伙伴，不淘汰当前或更早的顺序消费位。 */
    public CubicCell getCompanion(long cellIndex) throws IOException {
        if (closed) throw new IllegalStateException("Prefetch feed is closed");
        ReadResult<CubicCell> result = ready.get(cellIndex);
        if (result == null && companionIndex == cellIndex) result = companionResult;
        return readResult(cellIndex, result);
    }

    /** {@inheritDoc} */
    @Override
    public BlueprintHeader getHeader() {
        return source.getHeader();
    }

    /** {@inheritDoc} */
    @Override
    public long getCellCount() {
        return source.getCellCount();
    }

    /**
     * 消费一个已按位完成的 cell（单调；同一 cell 可重复读）。未就绪 / 已淘汰 / 已取消
     * 抛 {@link IllegalStateException}；读取失败原样上抛。
     */
    @Override
    public CubicCell getCell(long cellIndex) throws IOException {
        if (closed) {
            throw new IllegalStateException("Prefetch feed is closed");
        }
        ReadResult<CubicCell> result = ready.get(cellIndex);
        if (result == null) throw new IllegalStateException("Cell " + cellIndex + " is not prefetched yet");
        evictBelow(cellIndex);
        return readResult(cellIndex, result);
    }

    private static CubicCell readResult(long cellIndex, ReadResult<CubicCell> result) throws IOException {
        if (result == null) throw new IllegalStateException("Cell " + cellIndex + " is not prefetched yet");
        if (result.kind() == ReadResult.Kind.SUCCEEDED) {
            return result.value();
        }
        if (result.kind() == ReadResult.Kind.FAILED) {
            Throwable failure = result.failure();
            if (failure instanceof IOException) {
                throw (IOException) failure;
            }
            if (failure instanceof RuntimeException) {
                throw (RuntimeException) failure;
            }
            throw new IOException("Cell " + cellIndex + " read failed", failure);
        }
        throw new IllegalStateException("Cell " + cellIndex + " read was cancelled");
    }

    /** 请求取消：停止预取并取消在途读取（请求语义）；就绪缓存保留（已交付的值仍可消费）。幂等。 */
    public void cancel() {
        if (companionRead != null) companionRead.cancel();
        if (sequence != null) {
            sequence.cancel();
        }
    }

    /**
     * 收敛：先取消预取（必成功）再归还来源租约（可失败）。租约归还失败时抛出并保留责任，
     * 重复调用即重试；成功后幂等。
     */
    @Override
    public void close() throws IOException {
        if (closed) {
            return;
        }
        cancel();
        // 归还租约前先切断「已排队但还没开始读」的请求（§6.6「取消先关闭新派发入口」）：
        // 否则 IO 域仍会把队列里的请求真读一遍，而来源可能在租约归还后就被关闭。
        port.discardPending();
        if (port.isAdvancing()) {
            // 已经开始的读取不能中断（取消是请求语义，§6.6）：「IO 域持有来源租约并在其完成回执处
            // 收敛」（§6.7）。本轮不归还租约，责任保留在本对象上，重复 close 即重试。
            throw new IOException("Prefetch reads are still in flight; the source lease is retained for retry");
        }
        try {
            lease.close();
        } catch (IOException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw failure;
        } catch (Exception failure) {
            // AutoCloseable 的宽异常面收窄成 IOException：归还失败必须响亮（责任保留待重试），
            // 不能吞掉——吞掉就等于「责任收敛成功才撤销登记」被悄悄绕过。
            throw new IOException("Could not return the source lease", failure);
        }
        closed = true;
        ready.clear();
        companionResult = null;
        companionRead = null;
        companionMailbox.drain(1);
    }

    /** 单调消费契约下淘汰更早的位；回退访问因此按未就绪拒绝（见类注释）。 */
    private void evictBelow(long cellIndex) {
        List<Long> expired = new ArrayList<Long>();
        for (Long index : ready.keySet()) {
            if (index < cellIndex) {
                expired.add(index);
            }
        }
        for (Long index : expired) {
            ready.remove(index);
        }
    }
}
