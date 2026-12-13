package club.heiqi.qz_architect.storage.png;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/** 只协调本进程持有的文件句柄。读者可以跨线程归还；发布方不持索引锁等待长读。 */
final class CardFileAccess {

    private static final Map<Path, CardFileAccess> ACTIVE = new HashMap<>();

    interface Change {

        void run() throws IOException;
    }

    /** 未进入文件变更，区别于已经尝试原子替换但结果未知。 */
    static final class Reading extends IOException {

        private static final long serialVersionUID = 1L;
        final CompletableFuture<Void> drained;

        Reading(CompletableFuture<Void> drained) {
            super("蓝图正在读取，请稍后再修改");
            this.drained = drained;
        }
    }

    private final Path path;
    private final ReentrantReadWriteLock segments = new ReentrantReadWriteLock(true);
    private int users, readers;
    private CompletableFuture<Void> drained;

    private CardFileAccess(Path path) {
        this.path = path;
    }

    private static CardFileAccess retain(Path source) {
        Path key = source.toAbsolutePath().normalize();
        synchronized (ACTIVE) {
            CardFileAccess file = ACTIVE.computeIfAbsent(key, CardFileAccess::new);
            file.users++;
            return file;
        }
    }

    private void release() {
        synchronized (ACTIVE) {
            if (--users == 0) ACTIVE.remove(path);
        }
    }

    static CardFileAccess beginRead(Path source) {
        CardFileAccess file = retain(source);
        synchronized (file) {
            file.readers++;
        }
        return file;
    }

    void endRead() {
        CompletableFuture<Void> signal = null;
        synchronized (this) {
            if (--readers == 0) {
                signal = drained;
                drained = null;
            }
        }
        release();
        if (signal != null) signal.complete(null);
    }

    /** 分段共享读只在本线程持有一个有界段。如有发布方排队，后续段不再抢先。 */
    static void segment(Path source, Change read) throws IOException {
        CardFileAccess file = retain(source);
        file.segments.readLock().lock();
        try {
            read.run();
        } finally {
            file.segments.readLock().unlock();
            file.release();
        }
    }

    /** 发布前在所有权与索引锁外只等已有短段，最多用完当前时间片；不等跨片长读。 */
    static boolean betweenSegments(Path source, long deadline, Change change) throws IOException {
        CardFileAccess file = retain(source);
        try {
            long nanos = deadline == Long.MAX_VALUE ? Long.MAX_VALUE : Math.max(0, deadline - System.nanoTime());
            if (!file.segments.writeLock().tryLock(nanos, TimeUnit.NANOSECONDS)) return false;
            try {
                change.run();
                return true;
            } finally {
                file.segments.writeLock().unlock();
            }
        } catch (InterruptedException cancelled) {
            Thread.currentThread().interrupt();
            throw new IOException("等待蓝图段读取时被中断", cancelled);
        } finally {
            file.release();
        }
    }

    /** 上层已经核验所有权和索引。只在最后的文件操作期间拦住同路径新读。 */
    static void publish(Path source, Change change) throws IOException {
        CardFileAccess file = retain(source);
        try {
            // 重写器已在段间取得短锁。删除等直接入口在此只能尝试，不能持上层锁等待。
            if (!file.segments.writeLock().tryLock()) throw new IOException("蓝图正在读取，请稍后再修改");
            try {
                synchronized (file) {
                    if (file.readers != 0) {
                        if (file.drained == null) file.drained = new CompletableFuture<>();
                        throw new Reading(file.drained);
                    }
                    change.run();
                }
            } finally {
                file.segments.writeLock().unlock();
            }
        } finally {
            file.release();
        }
    }
}
