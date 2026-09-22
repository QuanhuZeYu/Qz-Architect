package club.heiqi.qz_architect.blueprint.execution;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import club.heiqi.qz_architect.blueprint.io.BlueprintDecodePolicy;
import club.heiqi.qz_architect.blueprint.io.BlueprintTooLargeException;
import club.heiqi.qz_architect.blueprint.io.QzbpBinaryCodec;
import club.heiqi.qz_architect.blueprint.job.JobId;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.CubicCell;
import club.heiqi.qz_architect.blueprint.transfer.ShardStore;

/**
 * 有界阶段执行域。外部只能提交内置纯编码和串行存储动作，不能提交 Runnable/世界闭包。
 * 预留同时覆盖排队、运行及邮箱驻留；后台只投递回执，不调用作业或改变业务生命周期。
 * 容量计数属于线程安全资源租约，普通阶段额度与控制清理额度分账，互不挤占；业务状态、身份代次及派发决定仍只由 owner 修改。
 */
public final class StageExecutor implements AutoCloseable {
    public enum Domain { PURE_WORKER, SERIAL_IO }
    public interface Value extends AutoCloseable { @Override void close(); }

    /** 仅内部阶段能借用底层字节；调用者不能修改或把它发布给别的阶段。 */
    public static final class EncodedCell implements Value {
        private byte[] bytes;
        private EncodedCell(byte[] bytes) { this.bytes = bytes; }
        public int size() { return requireBytes().length; }
        private byte[] requireBytes() {
            if (bytes == null) throw new IllegalStateException("Encoded cell released");
            return bytes;
        }
        @Override public void close() { bytes = null; }
    }
    public enum Receipt implements Value { DONE; @Override public void close() {} }

    public static final class Completion<T extends Value> {
        private final StageIdentity identity;
        private final T value;
        private final Throwable failure;
        private Completion(StageIdentity identity, T value, Throwable failure) {
            this.identity = identity; this.value = value; this.failure = failure;
        }
        public StageIdentity identity() { return identity; }
        public boolean succeeded() { return failure == null; }
        public Throwable failure() { return failure; }
        public T value() {
            if (failure != null) throw new IllegalStateException("Stage failed", failure);
            return value;
        }
    }

    /** 完成槽位在派发前已预留；close 撤销消费权，迟到结果仍由执行域回收。 */
    public final class Ticket<T extends Value> implements AutoCloseable {
        private final Session session;
        private final StageIdentity identity;
        /** 控制票（存储清理责任）不占普通阶段额度，防止多会话仅持 store 时饿死编码/IO。 */
        private final boolean control;
        private long bytes;
        private StoreLease storeLease;
        private boolean submitted, discarded, released, delivered;
        private long inputLimit;
        private int outputLimit;
        private BlueprintDecodePolicy encodingPolicy;
        private Completion<T> completion;
        private Ticket(Session session, StageIdentity identity, long bytes, boolean control) {
            this.session = session; this.identity = identity; this.bytes = bytes; this.control = control;
        }
        public StageIdentity identity() { return identity; }
        @Override public void close() {
            session.requireOwner();
            synchronized (StageExecutor.this) { discard(this); }
        }
    }

    /** 存储责任先占一张控制票（独立于普通阶段额度）；owner 停止后，关闭仍在串行 IO 队列中自动完成。 */
    public final class StoreLease {
        private final Session session;
        private final Ticket<Receipt> cleanup;
        private ShardStore store;
        private volatile Completion<Receipt> outcome;
        private boolean retryScheduled;
        private StoreLease(Session session, Ticket<Receipt> cleanup) {
            this.session = session; this.cleanup = cleanup; cleanup.storeLease = this;
        }
        public void bind(ShardStore store) {
            session.requireOwner();
            if (this.store != null || session.sealed || cleanup.released) throw new IllegalStateException("Store binding is closed");
            if (store.retainedCost() > cleanup.bytes) throw new IllegalArgumentException("Store exceeds reserved input cost");
            this.store = Objects.requireNonNull(store, "store");
        }
        public boolean isClosed() { return outcome != null && outcome.succeeded(); }
        public Throwable closeFailure() { return outcome == null ? null : outcome.failure(); }
        private void retire() {
            if (cleanup.released || (cleanup.submitted && outcome == null)) return;
            if (outcome != null && !outcome.succeeded()) {
                cleanup.submitted = false;
                cleanup.completion = null;
                outcome = null;
            }
            if (store == null) { discard(cleanup); return; }
            pendingRetirements.add(this);
            // cleanup 是接纳作业时预留的唯一例外，封派发后只允许这一个清理动作。
            cleanup.discarded = false;
            dispatch(cleanup, Domain.SERIAL_IO, () -> { store.close(); return Receipt.DONE; });
            cleanup.discarded = true;
            if (cleanup.completion != null && cleanup.completion.succeeded()) release(cleanup);
        }
    }

    public final class Session implements AutoCloseable {
        private final Thread owner = Thread.currentThread();
        private final JobId job;
        private final String source;
        private final int taskLimit;
        private final Set<Ticket<?>> tickets = new HashSet<Ticket<?>>();
        /** 普通（非控制）在途票数：接纳 floor 的「零在途」判据。 */
        private int normalTickets;
        private long generation, attempt, bytes;
        private boolean sealed;
        private StoreLease storage;
        private Session(JobId job, String source, int taskLimit) {
            this.job = Objects.requireNonNull(job, "job");
            this.source = Objects.requireNonNull(source, "source");
            this.taskLimit = taskLimit;
        }
        private void requireOwner() {
            if (Thread.currentThread() != owner) throw new IllegalStateException("Stage session has another owner");
        }
        public boolean hasOutstanding() {
            requireOwner();
            synchronized (StageExecutor.this) { return !tickets.isEmpty(); }
        }
        public long retainedBytes() {
            requireOwner();
            synchronized (StageExecutor.this) { return bytes; }
        }
        public StoreLease reserveStore(long retainedInputBytes, long byteLimit) throws BlueprintTooLargeException {
            requireOwner();
            if (storage != null) throw new IllegalStateException("Session already owns a store");
            // 清理责任走控制额度：store 关闭绝不能与编码/IO 争普通槽而在多会话下死等。
            Ticket<Receipt> ticket = reserve(-1L, "storage-cleanup", retainedInputBytes, byteLimit, false, true);
            if (ticket == null) return null;
            storage = new StoreLease(this, ticket);
            return storage;
        }
        /** owner 接到纯结果后归还输入/工作空间成本，完成槽仍保留到明确释放。 */
        public void retainOnlyResult(Ticket<EncodedCell> ticket) {
            requireOwner();
            synchronized (StageExecutor.this) {
                if (ticket.session != this || !ticket.delivered || ticket.released
                    || ticket.completion == null || !ticket.completion.succeeded()) {
                    throw new IllegalStateException("No delivered encoding result");
                }
                long cost = ticket.completion.value().size();
                long released = ticket.bytes - cost;
                ticket.bytes = cost; bytes -= released; retainedBytes -= released;
            }
        }
        /** 必须先预留，再构建完整 cell 快照；预算包括输入和编码过程中的输出/扩容副本。 */
        public Ticket<EncodedCell> reserveEncoding(long work, String rules, long inputLimit, int outputLimit,
            BlueprintDecodePolicy policy, long byteLimit) throws BlueprintTooLargeException {
            Objects.requireNonNull(policy, "policy");
            if (work < 0 || inputLimit < 0 || outputLimit < 1) throw new IllegalArgumentException("Invalid stage cost");
            long cost = Math.addExact(Math.multiplyExact(4L, inputLimit), Math.multiplyExact(4L, outputLimit));
            Ticket<EncodedCell> ticket = reserve(work, rules, cost, byteLimit, false, false);
            if (ticket != null) {
                ticket.inputLimit = inputLimit;
                ticket.outputLimit = outputLimit;
                ticket.encodingPolicy = policy;
            }
            return ticket;
        }
        public void encode(Ticket<EncodedCell> ticket, BlueprintHeader header, CubicCell cell) {
            requireOwner();
            if (ticket.session != this) throw new IllegalArgumentException("Foreign stage ticket");
            Objects.requireNonNull(header, "header"); Objects.requireNonNull(cell, "cell");
            if (ticket.encodingPolicy == null || CellCost.cell(cell) > ticket.inputLimit) {
                throw new IllegalArgumentException("Cell exceeds reserved input cost");
            }
            BlueprintDecodePolicy policy = ticket.encodingPolicy;
            int outputLimit = ticket.outputLimit;
            dispatch(ticket, Domain.PURE_WORKER, () -> {
                BoundedBytes output = new BoundedBytes(outputLimit);
                QzbpBinaryCodec.writeLatestCell(header, ticket.identity.work(), cell, output, policy);
                return new EncodedCell(output.toByteArray());
            });
        }
        public Ticket<Receipt> append(long work, String rules, ShardStore store, EncodedCell cell,
            long byteLimit) throws BlueprintTooLargeException {
            requireOwner();
            requireStore(store);
            byte[] bytes = cell.requireBytes();
            Ticket<Receipt> ticket = reserve(work, rules, bytes.length, byteLimit, false, false);
            if (ticket != null) {
                dispatch(ticket, Domain.SERIAL_IO, () -> { store.appendCell(work, bytes); return Receipt.DONE; });
            }
            return ticket;
        }
        public Ticket<Receipt> complete(long work, String rules, ShardStore store, long byteLimit)
            throws BlueprintTooLargeException {
            requireStore(store);
            Ticket<Receipt> ticket = reserve(work, rules, 0L, byteLimit, false, false);
            if (ticket != null) dispatch(ticket, Domain.SERIAL_IO, () -> { store.complete(); return Receipt.DONE; });
            return ticket;
        }
        public <T extends Value> Completion<T> receive(Ticket<T> ticket, long work, String rules) {
            requireOwner();
            synchronized (StageExecutor.this) {
                if (ticket.session != this) throw new IllegalArgumentException("Foreign stage ticket");
                StageIdentity id = ticket.identity;
                if (id.generation() != generation || id.work() != work || !id.rules().equals(rules)
                    || !id.job().equals(job) || !id.source().equals(source) || !tickets.contains(ticket)) {
                    discard(ticket);
                    return null;
                }
                if (ticket.completion == null) return null;
                if (ticket.delivered) throw new IllegalStateException("Completion already delivered");
                ticket.delivered = true;
                return ticket.completion;
            }
        }
        private void requireStore(ShardStore store) {
            requireOwner();
            if (storage == null || storage.store != store || storage.cleanup.submitted) {
                throw new IllegalStateException("Store is not exclusively owned by this session");
            }
        }
        private <T extends Value> Ticket<T> reserve(long work, String rules, long cost, long byteLimit,
            boolean cleanup, boolean control) throws BlueprintTooLargeException {
            requireOwner();
            if (byteLimit < 1 || cost < 0 || cost > byteLimit) {
                throw new BlueprintTooLargeException("Stage input/result reservation exceeds retained byte budget");
            }
            synchronized (StageExecutor.this) {
                if (closed || (sealed && !cleanup)) throw new IllegalStateException("Stage dispatch is sealed");
                long effectiveLimit = Math.min(byteLimit, retainedByteLimit);
                if (cost > effectiveLimit) throw new BlueprintTooLargeException("Single stage exceeds global byte budget");
                // 普通额度上限 activeTaskLimit，控制额度上限 taskLimitGlobal，两账分离：
                // 多会话同时仅持 store（清理票）时不得吃满普通额度，令编码/IO 预留死等。
                boolean capacityExhausted;
                if (control) {
                    capacityExhausted = controlOutstanding >= taskLimitGlobal;
                } else if (outstanding - controlOutstanding < activeTaskLimit) {
                    capacityExhausted = false;
                } else {
                    // 常规容量已满：多 session 接纳 floor——只有零普通在途的 session 首任务
                    // 可占超售槽（≤ SESSION_FLOOR_SLOTS），有界保底，防他方长期占满致工作集停摆。
                    capacityExhausted = normalTickets > 0
                        || outstanding - controlOutstanding - activeTaskLimit >= SESSION_FLOOR_SLOTS;
                }
                if (tickets.size() >= taskLimit || capacityExhausted
                    || bytes > effectiveLimit - cost || retainedBytes > effectiveLimit - cost) return null;
                Ticket<T> ticket = new Ticket<T>(this,
                    new StageIdentity(job, generation, work, Math.addExact(attempt, 1L), source, rules), cost, control);
                attempt = ticket.identity.attempt();
                tickets.add(ticket); outstanding++;
                if (control) controlOutstanding++; else normalTickets++;
                bytes += cost; retainedBytes += cost;
                return ticket;
            }
        }
        /** 不靠线程中断证明清理；完成邮箱无消费者时也必须释放结果及预留。 */
        @Override public void close() {
            requireOwner();
            synchronized (StageExecutor.this) {
                if (sealed) { if (storage != null) storage.retire(); return; }
                sealed = true;
                generation = Math.addExact(generation, 1L);
                for (Ticket<?> ticket : new java.util.ArrayList<Ticket<?>>(tickets)) {
                    if (ticket.storeLease == null) discard(ticket);
                }
                if (storage != null) storage.retire();
            }
        }
    }

    private interface Task<T extends Value> { T run() throws IOException; }

    /**
     * 多 session 工作集接纳 floor（§6.6 有界预留）：普通额度饱和后，<b>零普通在途</b>的 session
     * 的首个任务可占用至多这么多的有界超售槽——饱和之下每个 session 仍有保底推进能力，不因别的
     * session 长期占满普通额度而整个工作集停摆。单 session 行为不变：非零在途照旧按
     * {@code activeTaskLimit} 拒绝（超售槽不给「再多跑一个」，只给「让我开始跑」）。
     */
    private static final int SESSION_FLOOR_SLOTS = 2;

    private final int taskLimitGlobal;
    private final ThreadPoolExecutor pure, io;
    private final java.util.concurrent.ScheduledThreadPoolExecutor cleanupRetries;
    private final Set<StoreLease> pendingRetirements = new HashSet<StoreLease>();
    private int activeTaskLimit;
    private long retainedByteLimit = Long.MAX_VALUE;
    private int outstanding;
    private int controlOutstanding;
    /** 在途的索引读取推进（{@link #pumpReads}）：不建票据、不占额度，但使执行域不提前关闭。 */
    private int pumpsInFlight;
    private long retainedBytes;
    private boolean closed;

    public StageExecutor(int taskLimitGlobal) {
        if (taskLimitGlobal < 1) throw new IllegalArgumentException("Missing stage slots");
        this.taskLimitGlobal = taskLimitGlobal;
        this.activeTaskLimit = taskLimitGlobal;
        pure = executor("qz-blueprint-pure", taskLimitGlobal);
        io = executor("qz-blueprint-io", taskLimitGlobal);
        cleanupRetries = new java.util.concurrent.ScheduledThreadPoolExecutor(1, work -> {
            Thread thread = new Thread(work, "qz-blueprint-cleanup");
            thread.setDaemon(true);
            return thread;
        });
        cleanupRetries.setRemoveOnCancelPolicy(true);
    }
    /** 普通与控制额度之和至多 2*taskLimitGlobal，队列按该上限留足容量，派发不因队列满被拒。 */
    private static ThreadPoolExecutor executor(String name, int slots) {
        return new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<Runnable>(slots * 2), work -> {
            Thread thread = new Thread(work, name);
            thread.setDaemon(true);
            return thread;
        });
    }
    public Session open(JobId job, String source, int taskLimit) {
        if (taskLimit < 1 || taskLimit > taskLimitGlobal) throw new IllegalArgumentException("Invalid per-job slots");
        synchronized (this) {
            if (closed) throw new IllegalStateException("Stage executor closed");
            return new Session(job, source, taskLimit);
        }
    }
    /** 收紧只影响后续接纳；已持有的输入和清理责任不能被配置变更抹掉。 */
    public synchronized void configure(int tasks, long bytes) {
        if (tasks < 3 || tasks > taskLimitGlobal || bytes < 1L) throw new IllegalArgumentException("Invalid stage capacity");
        activeTaskLimit = tasks; retainedByteLimit = bytes;
    }
    /** 总在途预留数（普通＋控制）。 */
    public synchronized int outstandingTasks() { return outstanding; }
    public synchronized long retainedBytes() { return retainedBytes; }

    private <T extends Value> void dispatch(Ticket<T> ticket, Domain domain, Task<T> task) {
        if (ticket.storeLease == null) ticket.session.requireOwner();
        synchronized (this) {
            if (ticket.submitted || ticket.released || ticket.discarded) throw new IllegalStateException("Ticket already used");
            ticket.submitted = true;
        }
        try {
            (domain == Domain.PURE_WORKER ? pure : io).execute(() -> {
                T value = null;
                Throwable failure = null;
                try { value = Objects.requireNonNull(task.run(), "stage result"); }
                catch (Throwable error) { failure = error; }
                finally { finish(ticket, value, failure); }
                // 致命错误仍交线程的未捕获异常处理；finally 回执仅证明动作退出，不声称运行时可恢复。
                if (failure instanceof Error) throw (Error) failure;
            });
        } catch (RuntimeException failure) {
            finish(ticket, null, failure);
        }
    }
    private synchronized <T extends Value> void finish(Ticket<T> ticket, T value, Throwable failure) {
        ticket.completion = new Completion<T>(ticket.identity, value, failure);
        if (ticket.storeLease != null) {
            StoreLease lease = ticket.storeLease;
            lease.outcome = new Completion<Receipt>(ticket.identity, failure == null ? Receipt.DONE : null, failure);
            if (failure == null) pendingRetirements.remove(lease);
            else if (!lease.retryScheduled) {
                lease.retryScheduled = true;
                // 每份已接纳存储至多一个延迟重试；控制票独立于普通进度，owner 已停止也继续收敛。
                cleanupRetries.schedule(() -> {
                    synchronized (StageExecutor.this) {
                        lease.retryScheduled = false;
                        if (!lease.isClosed()) lease.retire();
                    }
                }, 1L, TimeUnit.SECONDS);
            }
        }
        if (ticket.discarded && (ticket.storeLease == null || failure == null)) release(ticket);
    }
    private void discard(Ticket<?> ticket) {
        if (ticket.released) return;
        ticket.discarded = true;
        if (!ticket.submitted || ticket.completion != null) release(ticket);
    }
    private void release(Ticket<?> ticket) {
        if (ticket.released) return;
        if (ticket.completion != null && ticket.completion.value != null) ticket.completion.value.close();
        ticket.completion = null;
        ticket.released = true;
        ticket.session.tickets.remove(ticket);
        ticket.session.bytes -= ticket.bytes;
        outstanding--;
        if (ticket.control) controlOutstanding--; else ticket.session.normalTickets--;
        retainedBytes -= ticket.bytes;
        shutdownIfDrained();
    }
    /**
     * 把一次受限索引读取挂到串行 IO 域（设计 §6.5「文件读写／索引」的 SERIAL_IO 阶段）。
     *
     * <p>动作类型固定为 {@link SerialCellReadPort#advanceBounded(int)}——本类仍不接受任意任务。
     * 该动作不产出需要 owner 接收的值，因此不建票据、不占普通/控制额度（它不是业务进度，只是把等待
     * 搬到 IO 域）；但它计入在途推进，使执行域在泵未收敛前不被 {@link #shutdownIfDrained()} 提前关闭。</p>
     *
     * @throws IllegalStateException                    执行域已关闭
     * @throws java.util.concurrent.RejectedExecutionException IO 域已收敛或队列已满；调用方须归还推进权
     */
    public void pumpReads(SerialCellReadPort port, int maxReads) {
        Objects.requireNonNull(port, "port");
        synchronized (this) {
            if (closed) throw new IllegalStateException("Stage executor closed");
            pumpsInFlight++;
        }
        try {
            io.execute(() -> {
                try {
                    port.advanceBounded(maxReads);
                } finally {
                    synchronized (StageExecutor.this) {
                        pumpsInFlight--;
                        shutdownIfDrained();
                    }
                }
            });
        } catch (RuntimeException rejected) {
            synchronized (this) {
                pumpsInFlight--;
            }
            throw rejected;
        }
    }

    /** 只封执行域；不中断在途 IO。各作业仍须先完成自己的存储关闭责任。 */
    @Override public synchronized void close() {
        closed = true;
        shutdownIfDrained();
    }
    private void shutdownIfDrained() {
        if (closed && outstanding == 0 && pendingRetirements.isEmpty() && pumpsInFlight == 0) {
            pure.shutdown(); io.shutdown(); cleanupRetries.shutdown();
        }
    }

    /** 在 ByteArrayOutputStream 扩张之前检查上限，不能编码完才发现结果超额。 */
    private static final class BoundedBytes extends OutputStream {
        private final int limit;
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        private BoundedBytes(int limit) { this.limit = limit; }
        private void require(int count) throws BlueprintTooLargeException {
            if (count < 0 || count > limit - bytes.size()) throw new BlueprintTooLargeException("Encoded cell exceeds byte budget");
        }
        @Override public void write(int value) throws IOException { require(1); bytes.write(value); }
        @Override public void write(byte[] value, int offset, int count) throws IOException {
            require(count); bytes.write(value, offset, count);
        }
        private byte[] toByteArray() { return bytes.toByteArray(); }
    }
}
