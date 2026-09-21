package club.heiqi.qz_architect.server;

import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.integration.ServerPlacementConfig;

/**
 * 一份存档共用的可丢观测出口。业务线程不碰磁盘、不等空位；工作器独占轮转与配置应用。
 * 停机最多等待 250ms；卡住的旧工作器保留路径租约，同 JVM 重开该存档时丢观测，直到下一会话再尝试。
 */
final class RefundObservationSink implements AutoCloseable {
    static final int HARD_QUEUE_RECORDS = 128;
    static final int HARD_QUEUE_BYTES = 524288;
    private static final Set<Path> LEASES = new HashSet<Path>();
    private final Path directory;
    private final ReentrantLock lock = new ReentrantLock();
    private final ArrayDeque<byte[]> queue = new ArrayDeque<byte[]>();
    private final AtomicInteger dropped = new AtomicInteger();
    private final Thread worker;
    private final Runnable configurationChanged = this::configurationChanged;
    private volatile ServerPlacementConfig.RefundLimits requested;
    private volatile ServerPlacementConfig.RefundLimits applied;
    private volatile boolean accepting = true;
    private volatile long stopDeadline = Long.MAX_VALUE;
    private int queuedBytes;
    private long lastWarning;
    private int warnedDrops;

    RefundObservationSink(Path worldDirectory) {
        directory = worldDirectory.toAbsolutePath().normalize().resolve("refund-observations");
        requested = ServerPlacementConfig.refundLimits();
        applied = requested;
        synchronized (LEASES) {
            if (!LEASES.add(directory)) {
                accepting = false;
                worker = null;
                return;
            }
        }
        worker = new Thread(this::run, "qz-refund-observations");
        worker.setDaemon(true);
        ServerPlacementConfig.addRefundListener(configurationChanged);
        try {
            worker.start();
        } catch (RuntimeException | LinkageError failure) {
            accepting = false;
            ServerPlacementConfig.removeRefundListener(configurationChanged);
            synchronized (LEASES) { LEASES.remove(directory); }
            throw failure;
        }
    }

    private void configurationChanged() {
        requested = ServerPlacementConfig.refundLimits();
        LockSupport.unpark(worker);
    }

    void publish(RefundObservation observation) {
        if (!accepting) { drop(); return; }
        try {
            tryOffer(observation.encode());
        } catch (RuntimeException | LinkageError | StackOverflowError failure) {
            drop();
        }
    }

    /** 不等待磁盘或队列锁；载荷只在调用成功后归工作器所有。 */
    boolean tryOffer(byte[] record) {
        if (!accepting || record.length == 0 || record.length > RefundObservation.MAX_RECORD_BYTES
            || !lock.tryLock()) { drop(); return false; }
        try {
            ServerPlacementConfig.RefundLimits limit = applied;
            if (!accepting || queue.size() >= limit.queueRecords || record.length > limit.queueBytes - queuedBytes) {
                drop();
                return false;
            }
            queue.addLast(record);
            queuedBytes += record.length;
        } finally {
            lock.unlock();
        }
        LockSupport.unpark(worker);
        return true;
    }

    void drop() {
        dropped.getAndUpdate(value -> value == Integer.MAX_VALUE ? value : value + 1);
        LockSupport.unpark(worker);
    }

    private void run() {
        RefundObservationStore store = new RefundObservationStore(directory);
        ServerPlacementConfig.RefundLimits configured = null;
        boolean writable = false;
        try {
            while (System.nanoTime() < stopDeadline) {
                ServerPlacementConfig.RefundLimits next = requested;
                if (next != configured) {
                    // 新上限和积压淘汰只在工作器生效；失败不重试同一次配置。
                    lock.lock();
                    try {
                        applied = next;
                        while (queue.size() > next.queueRecords || queuedBytes > next.queueBytes) {
                            queuedBytes -= queue.removeLast().length;
                            drop();
                        }
                    } finally { lock.unlock(); }
                    configured = next;
                    writable = false;
                    try { store.configure(next.fileBytes); writable = true; }
                    catch (Exception | LinkageError failure) { drop(); }
                }
                byte[] record;
                lock.lock();
                try {
                    record = queue.pollFirst();
                    if (record != null) queuedBytes -= record.length;
                } finally { lock.unlock(); }
                if (record != null) {
                    try {
                        if (writable) store.append(record);
                        else drop();
                    }
                    catch (Exception | LinkageError failure) { writable = false; drop(); }
                }
                warnDrops();
                if (record == null) {
                    if (!accepting) break;
                    LockSupport.parkNanos(this, 1_000_000_000L);
                }
            }
        } finally {
            accepting = false;
            lock.lock();
            try {
                while (!queue.isEmpty()) { queue.removeFirst(); drop(); }
                queuedBytes = 0;
            } finally { lock.unlock(); }
            ServerPlacementConfig.removeRefundListener(configurationChanged);
            synchronized (LEASES) { LEASES.remove(directory); }
        }
    }

    private void warnDrops() {
        int count = dropped.get();
        long now = System.nanoTime();
        if (count != warnedDrops && (lastWarning == 0 || now - lastWarning >= 30_000_000_000L)) {
            warnedDrops = count;
            lastWarning = now;
            QzArchitect.LOG.warn("Refund observations lost: {} (bounded cumulative count); refunds are unaffected", count);
        }
    }

    @Override
    public void close() {
        accepting = false;
        stopDeadline = System.nanoTime() + 250_000_000L;
        ServerPlacementConfig.removeRefundListener(configurationChanged);
        LockSupport.unpark(worker);
        if (worker != null) {
            try { worker.join(250L); }
            catch (InterruptedException failure) { Thread.currentThread().interrupt(); }
            if (worker.isAlive()) worker.interrupt();
        }
    }
}
