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
import java.util.Map;
import java.util.Iterator;
import java.util.Set;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import club.heiqi.qz_architect.core.storage.ContentReader;
import club.heiqi.qz_architect.storage.binary.BodyReader;
import club.heiqi.qz_architect.storage.png.PngCardReader;

/** 正式 PNG 的共享按需只读租约；访问时校验本体段与局部结构，文件变化使已有用途失效。 */
public final class SharedContentAccess implements Closeable {
    private final Path directory;
    private final WatchService watcher;
    private final Map<Path, WatchKey> watched = new HashMap<>();
    private final Map<BlueprintIdentity, Entry> entries = new ConcurrentHashMap<>();
    private volatile boolean closed;
    private final Set<Path> importingParents = ConcurrentHashMap.newKeySet();
    private WatchKey pendingKey;
    private Iterator<WatchEvent<?>> pendingEvents;
    public SharedContentAccess(Path directory) throws IOException {
        this.directory = directory.toAbsolutePath().normalize();
        Files.createDirectories(this.directory);
        watcher = this.directory.getFileSystem().newWatchService();
        watch(this.directory);
    }
    private void watch(Path parent) throws IOException {
        synchronized (watched) {
            WatchKey old = watched.get(parent);
            if (old != null && old.isValid()) return;
            if (old != null) { old.cancel(); watched.remove(parent, old); }
            watched.put(parent, parent.register(watcher, StandardWatchEventKinds.ENTRY_CREATE,
                StandardWatchEventKinds.ENTRY_MODIFY, StandardWatchEventKinds.ENTRY_DELETE));
        }
    }
    private void pruneWatches() {
        synchronized (watched) {
            Iterator<Map.Entry<Path, WatchKey>> iterator = watched.entrySet().iterator();
            while (iterator.hasNext()) {
                Map.Entry<Path, WatchKey> watch = iterator.next(); Path parent = watch.getKey();
                if (parent.equals(directory) || importingParents.contains(parent)) continue;
                boolean needed = false;
                for (Entry entry : entries.values()) for (Path origin : entry.origins.keySet())
                    if (origin.getParent().equals(parent)) { needed = true; break; }
                if (!needed) { watch.getValue().cancel(); iterator.remove(); }
            }
        }
    }
    /** 只由有界后台工作队列调用。发布方不覆盖活跃卡片；外部修改通过 stamp 与文件事件使租约失效。 */
    public synchronized Lease acquire(Path source) throws IOException {
        if (closed) throw new IOException("内容服务已关闭");
        source = source.toAbsolutePath().normalize();
        Path parent = source.getParent();
        importingParents.add(parent);
        try {
            watch(parent);
            Stamp version = stamp(source);
            // 仍活跃且 stamp 相同的文件直接共享；读取前后继续核验 stamp，文件事件负责失效。
            for (Entry entry : entries.values()) {
                if (!entry.path.equals(source) || !entry.version.equals(version)) continue;
                synchronized (entry) {
                    if (!entry.invalid && !entry.disposed) { entry.users++; return new Lease(entry); }
                }
            }
            // 首批局部不等待整卡哈希、所有内容和页遍历；沿用 PNG 的有界段缓存与访问时 CRC。
            PngCardReader png = PngCardReader.openStreaming(source, () -> !closed);
            try {
                BlueprintIdentity identity = png.identity();
                BodyReader reader = new BodyReader(png, 256, () -> !closed);
                if (!version.equals(stamp(source))) throw new IOException("打开期间蓝图已变化");
                Entry current = entries.get(identity);
                Entry entry = new Entry(identity, source, version, reader);
                entry.origins.put(source, version);
                // 替换后旧租约不再参与事件枚举，必须先失效，不能留下脱离跟踪的读者。
                if (current != null) { synchronized (current) { current.invalid=true; disposeIfUnused(current); } }
                entries.put(identity, entry);
                return new Lease(entry);
            } catch (IOException | RuntimeException error) { png.close(); throw error; }
        } finally {
            importingParents.remove(parent); pruneWatches();
        }
    }
    /** 后台观察文件事件；stamp 用于平台变化检测，正式卡片发布后只读。 */
    public void pollChanges() { pollChanges(System.nanoTime() + 1_000_000, 32); }
    /** 每次只消费有限事件；尚未处理的批次保留游标，不丢掉deadline之后的失效通知。 */
    public void pollChanges(long deadlineNanos, int maxEvents) {
        int processed = 0;
        while (processed < maxEvents && System.nanoTime() < deadlineNanos) {
            if (pendingKey == null) {
                pendingKey = watcher.poll();
                if (pendingKey == null) return;
                pendingEvents = pendingKey.pollEvents().iterator();
            }
            Path parent = (Path) pendingKey.watchable();
            if (pendingEvents.hasNext()) {
                WatchEvent<?> event = pendingEvents.next(); processed++;
                if (event.kind() == StandardWatchEventKinds.OVERFLOW) {
                    for (Entry entry : entries.values()) entry.invalid = true;
                } else {
                    Path changed = parent.resolve((Path) event.context()).toAbsolutePath().normalize();
                    for (Entry entry : entries.values()) if (entry.path.equals(changed) || entry.origins.containsKey(changed)) {
                        try {
                            Stamp expected = entry.path.equals(changed) ? entry.version : entry.origins.get(changed);
                            if (!expected.equals(stamp(changed))) entry.invalid = true;
                        } catch (IOException e) { entry.invalid = true; }
                    }
                }
            } else {
                if (!pendingKey.reset()) {
                    boolean removed;
                    synchronized (watched) { removed = watched.remove(parent, pendingKey); }
                    // 被旧需求取消的key不能失效同路径重新注册之后取得的新用途。
                    if (removed) for (Entry entry : entries.values()) {
                        if (entry.path.getParent().equals(parent)) entry.invalid = true;
                        for (Path origin : entry.origins.keySet()) if (origin.getParent().equals(parent)) entry.invalid = true;
                    }
                }
                pendingKey = null; pendingEvents = null; processed++;
            }
        }
    }
    public interface ReadOperation<T> { T read(ContentReader reader) throws IOException; }
    public final class Lease implements Closeable {
        private final Entry entry;
        private volatile boolean released;
        private Lease(Entry entry) { this.entry = entry; }
        public BlueprintIdentity identity() { return entry.identity; }
        /** 同一活跃来源代次共享；失效或关闭后重新打开不复用旧的局部解码缓存。 */
        public Object cacheVersion() { return entry.cacheVersion; }
        public boolean valid() { return !released && !entry.invalid && !closed; }
        public <T> T read(ReadOperation<T> operation) throws IOException {
            synchronized (entry) {
                if (!valid()) throw new IOException("蓝图已失效或需求已关闭，请重新打开");
                entry.reads++;
            }
            try {
                synchronized (entry.reader) {
                    if (!entry.version.equals(stamp(entry.path))) { entry.invalid = true; throw new IOException("正式文件变化"); }
                    T result = operation.read(entry.reader);
                    if (!entry.version.equals(stamp(entry.path)) || entry.invalid) {
                        entry.invalid = true; throw new IOException("读取期间文件变化，丢弃局部结果");
                    }
                    return result;
                }
            } finally { synchronized (entry) { entry.reads--; disposeIfUnused(entry); } }
        }
        @Override public void close() throws IOException {
            synchronized (entry) { if (!released) { released = true; entry.users--; disposeIfUnused(entry); } }
        }
    }
    private void disposeIfUnused(Entry entry) throws IOException {
        if (entry.users == 0 && entry.reads == 0 && !entry.disposed) {
            entry.disposed = true; entries.remove(entry.identity, entry);
            try { entry.reader.close(); } finally { pruneWatches(); }
        }
    }
    @Override public void close() throws IOException {
        closed = true; watcher.close();
        // 用途先close；在途读的finally持有最后一次清理责任，不能强关其句柄。
        for (Entry entry : entries.values()) { entry.invalid = true; synchronized (entry) { disposeIfUnused(entry); } }
    }
    private static Stamp stamp(Path path) throws IOException {
        BasicFileAttributes a = Files.readAttributes(path, BasicFileAttributes.class);
        if (!a.isRegularFile()) throw new IOException("不是普通卡片文件");
        return new Stamp(a.fileKey(), a.size(), a.lastModifiedTime());
    }
    private static final class Stamp {
        final Object key, time; final long size;
        Stamp(Object key, long size, Object time) { this.key=key; this.size=size; this.time=time; }
        @Override public boolean equals(Object v) { if (!(v instanceof Stamp)) return false; Stamp s=(Stamp)v;
            return size==s.size && Objects.equals(key,s.key) && time.equals(s.time); }
        @Override public int hashCode() { return Objects.hash(key,size,time); }
    }
    private static final class Entry {
        final Object cacheVersion = new Object();
        final BlueprintIdentity identity; final Path path; final Stamp version; final BodyReader reader;
        final Map<Path, Stamp> origins = new ConcurrentHashMap<>();
        volatile boolean invalid; boolean disposed; int users=1, reads;
        Entry(BlueprintIdentity identity,Path path,Stamp version,BodyReader reader) {
            this.identity=identity; this.path=path; this.version=version; this.reader=reader;
        }
    }
}
