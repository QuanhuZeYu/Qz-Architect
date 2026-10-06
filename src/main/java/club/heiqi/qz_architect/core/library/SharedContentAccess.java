package club.heiqi.qz_architect.core.library;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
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
import club.heiqi.qz_architect.storage.png.CardValidator;
import club.heiqi.qz_architect.storage.png.PngCardReader;

/** 正式客户端库的只读取得服务；源卡片先快照并完整校验，展示不持有来源世界或捕获态。 */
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
    /** 只由有界后台工作队列调用。副本校验后发布；同 UUID 不同本体拒绝覆盖。 */
    public synchronized Lease importCard(Path source) throws IOException {
        if (closed) throw new IOException("内容服务已关闭");
        source = source.toAbsolutePath().normalize();
        Path parent = source.getParent();
        importingParents.add(parent);
        Path temporary = null;
        try {
            watch(parent);
            Stamp before = stamp(source);
            temporary = Files.createTempFile(directory, "import-", ".png");
            Files.copy(source, temporary, StandardCopyOption.REPLACE_EXISTING);
            if (!before.equals(stamp(source))) throw new IOException("导入期间原始卡片已变化，请重新打开");
            BlueprintIdentity identity = CardValidator.validate(temporary);
            Path target = directory.resolve(identity.id + ".png");
            if (Files.exists(target)) {
                Stamp existing = stamp(target);
                if (!identity.equals(CardValidator.validate(target))) throw new IOException("同 UUID 不同本体，拒绝覆盖");
                if (!existing.equals(stamp(target))) throw new IOException("校验期间正式文件已变化");
            } else Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE);
            Entry current = entries.get(identity);
            if (current != null && !current.invalid) {
                synchronized (current) {
                    if (!current.disposed) { current.users++; current.origins.put(source, before); return new Lease(current); }
                }
            }
            // 校验身份绑定实际打开文件的版本；Windows 下不覆盖已有活跃句柄。
            Stamp version = stamp(target);
            PngCardReader png = new PngCardReader(target);
            try {
                if (!identity.equals(png.identity())) throw new IOException("正式文件身份变化");
                BodyReader reader = new BodyReader(png);
                if (!version.equals(stamp(target))) { reader.close(); throw new IOException("打开期间正式文件变化"); }
                Entry entry = new Entry(identity, target, version, reader);
                entry.origins.put(source, before); entries.put(identity, entry);
                return new Lease(entry);
            } catch (IOException | RuntimeException e) { png.close(); throw e; }
        } finally {
            importingParents.remove(parent);
            try { if (temporary != null) Files.deleteIfExists(temporary); } finally { pruneWatches(); }
        }
    }
    /** 平台观察文件事件；stamp是平台变化检测，不承诺防御保留同一时间/长度的恶意原地写。私有文件由本服务独占发布。 */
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
        final BlueprintIdentity identity; final Path path; final Stamp version; final BodyReader reader;
        final Map<Path, Stamp> origins = new ConcurrentHashMap<>();
        volatile boolean invalid; boolean disposed; int users=1, reads;
        Entry(BlueprintIdentity identity,Path path,Stamp version,BodyReader reader) {
            this.identity=identity; this.path=path; this.version=version; this.reader=reader;
        }
    }
}
