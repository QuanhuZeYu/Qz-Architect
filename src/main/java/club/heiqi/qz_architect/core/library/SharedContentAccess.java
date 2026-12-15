package club.heiqi.qz_architect.core.library;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardWatchEventKinds;
import java.nio.file.WatchEvent;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import club.heiqi.qz_architect.core.model.ModelRecipe;
import club.heiqi.qz_architect.core.storage.ContentReader;
import club.heiqi.qz_architect.storage.binary.BodyReader;
import club.heiqi.qz_architect.storage.png.PngCardReader;

/** 正式 PNG 的共享按需只读租约；访问时校验本体段与局部结构，文件变化使已有用途失效。 */
public final class SharedContentAccess implements Closeable {

    private final Path directory;
    private final WatchService watcher;
    private final Map<Path, WatchKey> watched = new HashMap<>();
    private final Map<Path, Entry> entries = new ConcurrentHashMap<>();
    private final Object publication = new Object();
    private volatile boolean closed;
    private final Set<Path> importingParents = ConcurrentHashMap.newKeySet();
    private WatchKey pendingKey;
    private Iterator<WatchEvent<?>> pendingEvents;

    public SharedContentAccess(Path directory) throws IOException {
        this.directory = directory.toAbsolutePath()
            .normalize();
        Files.createDirectories(this.directory);
        watcher = this.directory.getFileSystem()
            .newWatchService();
        watch(this.directory);
    }

    private void watch(Path parent) throws IOException {
        synchronized (watched) {
            WatchKey old = watched.get(parent);
            if (old != null && old.isValid()) return;
            if (old != null) {
                old.cancel();
                watched.remove(parent, old);
            }
            watched.put(
                parent,
                parent.register(
                    watcher,
                    StandardWatchEventKinds.ENTRY_CREATE,
                    StandardWatchEventKinds.ENTRY_MODIFY,
                    StandardWatchEventKinds.ENTRY_DELETE));
        }
    }

    private void pruneWatches() {
        synchronized (watched) {
            Iterator<Map.Entry<Path, WatchKey>> iterator = watched.entrySet()
                .iterator();
            while (iterator.hasNext()) {
                Map.Entry<Path, WatchKey> watch = iterator.next();
                Path parent = watch.getKey();
                if (parent.equals(directory) || importingParents.contains(parent)) continue;
                boolean needed = false;
                for (Entry entry : entries.values()) if (entry.path.getParent()
                    .equals(parent)) {
                        needed = true;
                        break;
                    }
                if (!needed) {
                    watch.getValue()
                        .cancel();
                    iterator.remove();
                }
            }
        }
    }

    /** 由有界后台工作队列调用。发布方保持活跃卡片只读，外部修改通过 stamp 与文件事件使租约失效。 */
    public synchronized Lease acquire(Path source) throws IOException {
        if (closed) throw new IOException("内容服务已关闭");
        source = source.toAbsolutePath()
            .normalize();
        Path parent = source.getParent();
        importingParents.add(parent);
        try {
            watch(parent);
            Stamp version = stamp(source);
            // 仍活跃且 stamp 相同的文件直接共享；读取前后继续核验 stamp，文件事件负责失效。
            Entry existing = entries.get(source);
            if (existing != null && existing.version.equals(version)) {
                synchronized (publication) {
                    if (closed) throw new IOException("内容服务已关闭");
                    synchronized (existing) {
                        if (!existing.generation.invalid && !existing.disposed) {
                            existing.users++;
                            return new Lease(existing);
                        }
                    }
                }
            }
            // 首批局部按需读取，沿用 PNG 的有界段缓存和访问时 CRC；整卡哈希及全量遍历由完整校验负责。
            Generation generation = new Generation();
            PngCardReader png = PngCardReader.openShared(source, () -> !closed && !generation.invalid);
            try {
                BodyReader reader = new BodyReader(png, 256, () -> !closed && !generation.invalid);
                if (!version.equals(stamp(source))) throw new IOException("打开期间蓝图已变化");
                Entry entry = new Entry(png, source, version, reader, generation);
                synchronized (publication) {
                    if (closed) throw new IOException("内容服务已关闭");
                    // 来源路径拥有自身代次，同一蓝图的其他副本继续维持各自租约。
                    Entry current = entries.put(source, entry);
                    if (current != null) synchronized (current) {
                        current.generation.invalid = true;
                        disposeIfUnused(current);
                    }
                }
                return new Lease(entry);
            } catch (IOException | RuntimeException error) {
                try {
                    png.close();
                } catch (IOException cleanup) {
                    error.addSuppressed(cleanup);
                }
                throw error;
            }
        } finally {
            importingParents.remove(parent);
            pruneWatches();
        }
    }

    /** 后台预览首次取得旧节点卡时补齐路径用途，同一代次只读一次源图。 */
    public Lease acquirePreview(Path source) throws IOException {
        Lease lease = acquire(source);
        Entry entry = lease.entry;
        if (entry.pathBased != null) return lease;
        try {
            lease.read(reader -> entry.resolvePath());
            return lease;
        } catch (IOException | RuntimeException error) {
            try {
                lease.close();
            } catch (IOException cleanup) {
                error.addSuppressed(cleanup);
            }
            throw error;
        }
    }

    /** 后台观察文件事件；stamp 用于平台变化检测，正式卡片发布后只读。 */
    public void pollChanges() {
        pollChanges(System.nanoTime() + 1_000_000, 32);
    }

    /** 按事件数和截止时间消费通知，批次游标保留后续失效事件。 */
    public void pollChanges(long deadlineNanos, int maxEvents) {
        int processed = 0;
        while (processed < maxEvents && System.nanoTime() < deadlineNanos) {
            if (pendingKey == null) {
                pendingKey = watcher.poll();
                if (pendingKey == null) return;
                pendingEvents = pendingKey.pollEvents()
                    .iterator();
            }
            Path parent = (Path) pendingKey.watchable();
            if (pendingEvents.hasNext()) {
                WatchEvent<?> event = pendingEvents.next();
                processed++;
                if (event.kind() == StandardWatchEventKinds.OVERFLOW) {
                    for (Entry entry : entries.values()) entry.generation.invalid = true;
                } else {
                    Path changed = parent.resolve((Path) event.context())
                        .toAbsolutePath()
                        .normalize();
                    Entry entry = entries.get(changed);
                    if (entry != null) {
                        try {
                            if (!entry.version.equals(stamp(changed))) entry.generation.invalid = true;
                        } catch (IOException e) {
                            entry.generation.invalid = true;
                        }
                    }
                }
            } else {
                if (!pendingKey.reset()) {
                    boolean removed;
                    synchronized (watched) {
                        removed = watched.remove(parent, pendingKey);
                    }
                    // 失效范围归属当前注册的 key，同路径重新注册后由新 key 维护。
                    if (removed) for (Entry entry : entries.values()) {
                        if (entry.path.getParent()
                            .equals(parent)) entry.generation.invalid = true;
                    }
                }
                pendingKey = null;
                pendingEvents = null;
                processed++;
            }
        }
    }

    public interface ReadOperation<T> {

        T read(ContentReader reader) throws IOException;
    }

    public final class Lease implements Closeable {

        private final Entry entry;
        private volatile boolean released;

        private Lease(Entry entry) {
            this.entry = entry;
        }

        public BlueprintIdentity identity() {
            return entry.png.identity();
        }

        /** 只读缓存。旧节点卡由 acquirePreview 补齐，未识别时沿用默认外框。 */
        public boolean pathBased() {
            return Boolean.TRUE.equals(entry.pathBased);
        }

        /** 同一活跃来源代次共享缓存身份，失效或关闭后重新打开取得新代次。 */
        public Object cacheVersion() {
            return entry.generation;
        }

        public boolean valid() {
            return !released && !entry.generation.invalid && !closed;
        }

        public <T> T read(ReadOperation<T> operation) throws IOException {
            synchronized (entry) {
                if (!valid()) throw new IOException("蓝图已失效或需求已关闭，请重新打开");
                entry.reads++;
            }
            try {
                synchronized (entry.reader) {
                    if (!valid()) throw new IOException("蓝图已失效或需求已关闭，请重新打开");
                    if (!entry.version.equals(stamp(entry.path))) {
                        entry.generation.invalid = true;
                        throw new IOException("正式文件变化");
                    }
                    T result = operation.read(entry.reader);
                    if (!valid()) throw new IOException("读取用途已失效，丢弃局部结果");
                    if (!entry.version.equals(stamp(entry.path))) {
                        entry.generation.invalid = true;
                        throw new IOException("读取期间文件变化，丢弃局部结果");
                    }
                    return result;
                }
            } finally {
                synchronized (entry) {
                    entry.reads--;
                    disposeIfUnused(entry);
                }
            }
        }

        @Override
        public void close() throws IOException {
            synchronized (entry) {
                if (!released) {
                    released = true;
                    entry.users--;
                    if (entry.users == 0) entry.generation.invalid = true;
                    disposeIfUnused(entry);
                }
            }
        }
    }

    private void disposeIfUnused(Entry entry) throws IOException {
        if (entry.users == 0 && entry.reads == 0 && !entry.disposed) {
            entry.disposed = true;
            entries.remove(entry.path, entry);
            try {
                entry.reader.close();
            } finally {
                pruneWatches();
            }
        }
    }

    @Override
    public void close() throws IOException {
        synchronized (publication) {
            if (closed) return;
            closed = true;
        }
        watcher.close();
        // 需求方先关闭租约，在途读取的 finally 负责最后清理并关闭句柄。
        for (Entry entry : entries.values()) {
            entry.generation.invalid = true;
            synchronized (entry) {
                disposeIfUnused(entry);
            }
        }
    }

    private static Stamp stamp(Path path) throws IOException {
        BasicFileAttributes a = Files.readAttributes(path, BasicFileAttributes.class);
        if (!a.isRegularFile()) throw new IOException("不是普通卡片文件");
        return new Stamp(a.fileKey(), a.size(), a.lastModifiedTime());
    }

    private static final class Stamp {

        final Object key, time;
        final long size;

        Stamp(Object key, long size, Object time) {
            this.key = key;
            this.size = size;
            this.time = time;
        }

        @Override
        public boolean equals(Object v) {
            if (!(v instanceof Stamp)) return false;
            Stamp s = (Stamp) v;
            return size == s.size && Objects.equals(key, s.key) && time.equals(s.time);
        }

        @Override
        public int hashCode() {
            return Objects.hash(key, size, time);
        }
    }

    private static final class Generation {

        volatile boolean invalid;
    }

    private static final class Entry {

        final Generation generation;
        final PngCardReader png;
        final Path path;
        final Stamp version;
        final BodyReader reader;
        volatile Boolean pathBased;
        boolean disposed;
        int users = 1, reads;

        Entry(PngCardReader png, Path path, Stamp version, BodyReader reader, Generation generation) {
            this.png = png;
            pathBased = BlueprintKind.pathBased(png.world());
            this.path = path;
            this.version = version;
            this.reader = reader;
            this.generation = generation;
        }

        /** 在租约读取锁内再次检查，避免并发预览重复解码。 */
        boolean resolvePath() throws IOException {
            if (pathBased != null) return pathBased;
            try {
                pathBased = ModelRecipe.pathBased(png);
            } catch (IOException invalid) {
                if (Thread.currentThread().isInterrupted()) throw invalid;
                // 源图损坏仍可投影正文，沿用默认外框。
                pathBased = false;
            }
            return pathBased;
        }
    }
}
