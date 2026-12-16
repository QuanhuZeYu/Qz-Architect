package club.heiqi.qz_architect.core.library;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

import club.heiqi.qz_architect.core.collection.PersistentMap;
import club.heiqi.qz_architect.storage.png.PngCardReader;
import club.heiqi.qz_architect.storage.png.PngCardRewriter;

/** 卡内身份索引。后台分片发现和发布，客户端与服务端只读取同一不可变版本，不在渲染或宿主线程扫描磁盘。 */
public final class BlueprintIndex {

    @FunctionalInterface
    public interface MarkPublisher {

        void publish(MarkCommit commit) throws IOException;
    }

    @FunctionalInterface
    public interface MarkCommit {

        void run() throws IOException;
    }

    public static final class Entry {

        public final UUID id;
        public final Path file;
        public final BlueprintIdentity identity;
        public final String name;
        public final BlueprintKind kind;
        public final BlueprintMarks marks;
        private final BlueprintMarkStore.Record record;
        private final BasicFileAttributes stamp;

        private Entry(UUID id, Path file, BlueprintIdentity identity, String name, BlueprintKind kind,
            BasicFileAttributes stamp, BlueprintMarkStore.Record record) {
            this.id = id;
            this.file = file;
            this.identity = identity;
            this.name = name;
            this.kind = kind;
            this.stamp = stamp;
            this.record = record;
            this.marks = record.marks;
        }

        // 无可信卡头的诊断项仍由普通库展示。
        private static Entry unreadable(UUID id, Path file) {
            return new Entry(id, file, null, "", BlueprintKind.REGULAR, null, BlueprintMarkStore.Record.EMPTY);
        }

        private Entry withMarks(BlueprintMarkStore.Record next) {
            return record == next ? this : new Entry(id, file, identity, name, kind, stamp, next);
        }

        private boolean preferred() {
            return file.getFileName().toString().equals(BlueprintFileName.preferred(name));
        }
    }

    private final Path directory;
    private final Path archive;
    private final LongSupplier storageLimit;
    private final BlueprintMarkStore marks;
    private volatile PersistentMap<UUID, Entry> entries = PersistentMap.empty();
    private volatile PersistentMap<Path, Entry> byPath = PersistentMap.empty();
    private Set<UUID> duplicates = Collections.emptySet();
    private long revision;

    public BlueprintIndex(Path directory) {
        this(directory, () -> Long.MAX_VALUE);
    }

    public BlueprintIndex(Path directory, LongSupplier storageLimit) {
        this.storageLimit = Objects.requireNonNull(storageLimit);
        this.directory = directory.toAbsolutePath().normalize();
        archive = this.directory.resolve("archived");
        marks = new BlueprintMarkStore(this.directory);
    }

    static boolean sameVersion(BasicFileAttributes stamp, BasicFileAttributes current) {
        return stamp != null && current.isRegularFile() && stamp.size() == current.size()
            && stamp.lastModifiedTime().equals(current.lastModifiedTime())
            && stamp.creationTime().equals(current.creationTime())
            && Objects.equals(stamp.fileKey(), current.fileKey());
    }

    public Path directory() {
        return directory;
    }

    public Path file(UUID id) {
        Entry entry = entries.get(id);
        // 缺失的旧实例仍走原有读取失败路径；各用途打开时必须核对完整身份。
        return entry != null ? entry.file : directory.resolve(id + ".png");
    }

    public Iterable<Entry> entries() {
        return entries.values();
    }

    /** 已归档卡只供既有引用按身份读取，不进入浏览、选卡或改写流程。 */
    public boolean listed(Entry entry) {
        return directory.equals(entry.file.getParent());
    }

    public Entry find(UUID id) {
        return entries.get(id);
    }

    /** 仅接收本目录已完成校验的暂存卡；文件名取自身份，已有副本一律不替换。 */
    public synchronized void publishVerified(Path staged, BlueprintIdentity identity, String name,
        BooleanSupplier active) throws IOException {
        if (!directory.equals(staged.getParent()) || !staged.getFileName().toString().endsWith(".tmp")
            || !Files.isRegularFile(staged, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("不是本库暂存卡片");
        }
        if (entries.get(identity.id) != null) throw new IOException("同 UUID 的卡片已存在");
        Path target = directory.resolve(identity.id + ".png");
        String world;
        try (PngCardReader card = PngCardReader.openStreaming(staged, active)) {
            if (!identity.equals(card.identity())) throw new IOException("暂存卡片身份已变化");
            world = card.world();
        }
        commit(staged, target, identity, name, world, active);
    }

    /** 只在后台调用。收卡先按声明长度做预检，正式发布时与捕获共用同一把索引锁再次裁决。 */
    public void checkCapacity(long size, BooleanSupplier active) throws IOException {
        checkCapacity(size, null, active);
    }

    private void checkCapacity(long size, Path replacing, BooleanSupplier active) throws IOException {
        long limit = storageLimit.getAsLong();
        if (limit == Long.MAX_VALUE) return;
        if (size < 0 || size > limit) throw new IOException("蓝图超过存储额度");
        long available = capacityAfter(directory, limit - size, replacing, active);
        if (Files.isDirectory(archive, LinkOption.NOFOLLOW_LINKS)) capacityAfter(archive, available, replacing, active);
    }

    private long capacityAfter(Path folder, long available, Path replacing, BooleanSupplier active) throws IOException {
        try (DirectoryStream<Path> files = Files.newDirectoryStream(folder)) {
            for (Path file : files) {
                if (!active.getAsBoolean()) throw new java.io.InterruptedIOException("蓝图发布已停止");
                if (file.equals(replacing)) continue;
                if (!file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".png")) continue;
                BasicFileAttributes attr = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (!attr.isRegularFile()) continue;
                if (attr.size() > available) throw new IOException("蓝图库容量不足");
                available -= attr.size();
            }
        }
        return available;
    }

    synchronized void commit(Path staged, Path target, BlueprintIdentity identity, String name, String world,
        BooleanSupplier active) throws IOException {
        checkCapacity(Files.size(staged), active);
        if (!active.getAsBoolean()) throw new java.io.InterruptedIOException("蓝图发布已停止");
        Files.move(staged, target);
        published(identity, target, name, BlueprintKind.fromWorld(world));
    }

    // 只在正式文件发布后调用。文件版本留给下轮扫描核验，避免发布成功后再因属性读取失败而误报。
    private void published(BlueprintIdentity identity, Path file, String name, BlueprintKind kind) {
        Entry old = entries.get(identity.id);
        if (old != null) byPath = byPath.without(old.file);
        BlueprintMarkStore.Record record = old != null && identity.equals(old.identity) ? old.record
            : marks.load(identity, null);
        Entry next = new Entry(identity.id, file, identity, name, kind, null, record);
        entries = entries.with(identity.id, next);
        revision++;
    }

    private void requireCurrent(BlueprintIdentity identity, Path file) throws IOException {
        Entry current = entries.get(identity.id);
        if (current == null || !listed(current) || !identity.equals(current.identity) || !current.file.equals(file))
            throw new IOException("蓝图身份或文件位置已变化，请刷新列表");
    }

    /** 修订固定源卡和文件版本，后台转写期间旧的卡片仍能按原身份读取。 */
    public static final class Revision {
        private final Entry original;
        private final BasicFileAttributes stamp;

        private Revision(Entry original, BasicFileAttributes stamp) {
            this.original = original;
            this.stamp = stamp;
        }

        public Path file() {
            return original.file;
        }
    }

    public synchronized Revision revision(BlueprintIdentity expected) throws IOException {
        Path file = file(expected.id);
        requireCurrent(expected, file);
        Entry entry = entries.get(expected.id);
        BasicFileAttributes stamp = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!stamp.isRegularFile()) throw new IOException("不是普通卡片文件");
        return new Revision(entry, stamp);
    }

    synchronized void revise(Revision version, Path staged, BlueprintIdentity identity, String name, String world,
        BooleanSupplier active) throws IOException {
        Entry old = version.original;
        requireCurrent(old.identity, old.file);
        if (entries.get(identity.id) != null) throw new IOException("新版本身份已被占用");
        if (duplicates.contains(old.id)) throw new IOException("图库有同一蓝图的多个文件，请先整理或另存副本");
        if (!old.name.equals(name) || old.kind != BlueprintKind.fromWorld(world)) {
            throw new IOException("换材不能改变原图名称和分类");
        }
        if (!old.marks.problem.isEmpty() || !old.marks.equals(entries.get(old.id).marks)
            || !old.marks.equals(marks.load(old.identity, null).marks)) {
            throw new IOException("蓝图标记已变化，请刷新后重试");
        }
        checkCapacity(Files.size(staged), active);
        Files.createDirectories(archive);
        if (!Files.isDirectory(archive, LinkOption.NOFOLLOW_LINKS)) throw new IOException("无效的蓝图归档目录");
        Path prior = archive.resolve(old.id + ".png");
        // 已放实例和其他模型锁定旧身份。先留住旧文件，再以一次原子替换发布新正文。
        try (BlueprintMarkStore.Update update = marks.new Update(identity, BlueprintMarkStore.Record.EMPTY, old.marks)) {
            update.stage();
            if (!sameVersion(version.stamp, Files.readAttributes(old.file, BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS))) throw new IOException("原蓝图已变化，请刷新列表");
            if (!active.getAsBoolean()) throw new java.io.InterruptedIOException("蓝图修订已停止");
            PngCardRewriter.revise(staged, old.file, prior, update::publish, active);
        } catch (PngCardRewriter.PublicationUnknown unknown) {
            throw unknown;
        } catch (IOException | RuntimeException error) {
            marks.remove(identity);
            throw error;
        }
        published(old.identity, prior, old.name, old.kind);
        published(identity, old.file, name, old.kind);
    }

    /** 仅在所属会话确认仍有发布权、重写器验证原文件版本之后调用。封面写回不改变路径。 */
    public synchronized void replace(Path staged, Path source, BlueprintIdentity identity, String name)
        throws IOException {
        requireCurrent(identity, source);
        checkCapacity(Files.size(staged), source, () -> !Thread.currentThread().isInterrupted());
        if (name == null) {
            PngCardRewriter.atomicReplace(staged, source);
            // 封面虽不改身份，文件版本已变；并发扫描不能把替换期间的旧结果发布回来。
            byPath = byPath.without(source);
            revision++;
            return;
        }
        Path target = BlueprintFileName.available(directory, name, identity.id, source);
        PngCardRewriter.publishRename(staged, source, target);
        published(identity, target, name, entries.get(identity.id).kind);
    }

    /** 正式卡片删除成功后只返回本地标记的清理警告，不能让调用方误以为卡片仍在。 */
    public synchronized String delete(BlueprintIdentity identity, Path file) throws IOException {
        requireCurrent(identity, file);
        PngCardRewriter.delete(file);
        UUID id = identity.id;
        byPath = byPath.without(file);
        entries = entries.without(id);
        revision++;
        // 目录展示一份，删除操作也只删选定路径。剩余副本仍共享这份卡内身份的标记。
        return duplicates.contains(id) ? "" : marks.remove(identity);
    }

    /** 后台核对卡头与磁盘旧值并暂存。发布者在会话所有权锁内同步执行一次提交，锁顺序为会话、索引。 */
    public void updateMarks(BlueprintIdentity content, BlueprintMarks expected, BlueprintMarks replacement,
        MarkPublisher publisher) throws IOException {
        Entry source = entries.get(content.id);
        if (source == null || !listed(source) || !content.equals(source.identity) || !source.marks.equals(expected))
            throw new IOException("蓝图或标记已变化，请刷新列表");
        if (!expected.problem.isEmpty() || !replacement.problem.isEmpty()) throw new IOException("无法编辑损坏的标记");
        BasicFileAttributes stamp = Files.readAttributes(source.file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!stamp.isRegularFile()) throw new IOException("不是普通卡片文件");
        try (PngCardReader card = PngCardReader.openStreaming(source.file, () -> !Thread.currentThread().isInterrupted())) {
            if (!content.equals(card.identity())) throw new IOException("蓝图身份已变化，请刷新列表");
        }
        BlueprintMarkStore.Record before = marks.load(content, null);
        if (!before.marks.problem.isEmpty()) throw new IOException(before.marks.problem);
        if (!expected.equals(before.marks)) throw new IOException("本地标记已变化，请刷新列表");
        try (BlueprintMarkStore.Update update = marks.new Update(content, before, replacement)) {
            update.stage();
            publisher.publish(() -> commitMarks(source, stamp, update, replacement));
            update.requirePublished();
        }
    }

    private synchronized void commitMarks(Entry source, BasicFileAttributes stamp, BlueprintMarkStore.Update update,
        BlueprintMarks replacement) throws IOException {
        requireCurrent(source.identity, source.file);
        Entry current = entries.get(source.id);
        BasicFileAttributes latest = Files.readAttributes(source.file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!current.marks.equals(source.marks) || !sameVersion(stamp, latest))
            throw new IOException("蓝图或标记已变化，请刷新列表");
        update.publish();
        if (current.marks.equals(replacement)) return;
        Entry next = current.withMarks(new BlueprintMarkStore.Record(replacement, null));
        entries = entries.with(source.id, next);
        if (byPath.get(source.file) == current) byPath = byPath.with(source.file, next);
        revision++;
    }

    public Scan scan() {
        return new Scan();
    }

    /** 卡头与本地标记分别按文件版本复用。同步发布与扫描相撞时丢弃旧扫描，不能盖回旧值。 */
    public final class Scan implements Closeable {

        private DirectoryStream<Path> stream;
        private Iterator<Path> files;
        private PersistentMap<UUID, Entry> discovered;
        private PersistentMap<Path, Entry> checked;
        private final Set<UUID> copies = new HashSet<>();
        private long started;
        private boolean noMarks;
        private boolean inArchive;
        private boolean complete;

        private Scan() {}

        public boolean advance(long deadline, BooleanSupplier active) throws IOException {
            if (complete) return true;
            if (stream == null) {
                synchronized (BlueprintIndex.this) {
                    started = revision;
                }
                // 从未收藏或打标签的旧库无需逐卡查找记录；首次写入会使本轮扫描失效。
                noMarks = marks.absent();
                copies.clear();
                discovered = PersistentMap.empty();
                checked = PersistentMap.empty();
                inArchive = false;
                stream = Files.newDirectoryStream(directory);
                files = stream.iterator();
            }
            do {
                if (!active.getAsBoolean() || Thread.currentThread().isInterrupted())
                    throw new java.io.InterruptedIOException("蓝图库扫描已停止");
                if (!files.hasNext()) {
                    close();
                    // 只认显式移入的一级归档，不递归扫描或跟随链接。与主库共用时间片和版本。
                    if (!inArchive && Files.isDirectory(archive, LinkOption.NOFOLLOW_LINKS)) {
                        inArchive = true;
                        stream = Files.newDirectoryStream(archive);
                        files = stream.iterator();
                        continue;
                    }
                    synchronized (BlueprintIndex.this) {
                        if (started != revision) return false;
                        entries = discovered;
                        byPath = checked;
                        duplicates = copies;
                        revision++;
                        complete = true;
                        return true;
                    }
                }
                Path file = files.next();
                String name = file.getFileName().toString();
                if (!name.toLowerCase(Locale.ROOT).endsWith(".png")) continue;
                Entry entry = inspect(file, active);
                if (entry != null && (!inArchive || entry.identity != null)) include(entry);
            } while (System.nanoTime() < deadline);
            return false;
        }

        private BlueprintMarkStore.Record loadMarks(BlueprintIdentity identity, BlueprintMarkStore.Record cached) {
            return noMarks ? BlueprintMarkStore.Record.EMPTY : marks.load(identity, cached);
        }

        private Entry inspect(Path file, BooleanSupplier active) {
            try {
                BasicFileAttributes stamp = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (!stamp.isRegularFile()) return null;
                Entry known = byPath.get(file);
                if (known != null && sameVersion(known.stamp, stamp) && known.file.toString().equals(file.toString()))
                    return known.withMarks(loadMarks(known.identity, known.record));
                try (PngCardReader card = PngCardReader.openStreaming(file, active)) {
                    BlueprintIdentity identity = card.identity();
                    return new Entry(identity.id, file, identity, card.name(), BlueprintKind.fromWorld(card.world()),
                        stamp, loadMarks(identity, null));
                }
            } catch (PngCardReader.OrdinaryPngException ordinary) {
                return null;
            } catch (IOException error) {
                // 只有旧格式的文件名能为坏卡提供独立的诊断标识。
                String name = file.getFileName().toString();
                if (name.length() != 40) return null;
                try {
                    UUID id = UUID.fromString(name.substring(0, 36));
                    if (name.equalsIgnoreCase(id + ".png")) return Entry.unreadable(id, file);
                } catch (IllegalArgumentException ignored) {}
                return null;
            }
        }

        private boolean preferred(Entry first, Entry second) {
            if (listed(first) != listed(second)) return listed(first);
            Entry current = entries.get(first.id);
            if (current != null && first.identity.equals(current.identity)) {
                if (current.file.equals(first.file)) return true;
                if (current.file.equals(second.file)) return false;
            }
            boolean canonical = first.preferred();
            if (canonical != second.preferred()) return canonical;
            return first.file.compareTo(second.file) < 0;
        }

        private void include(Entry next) {
            checked = checked.with(next.file, next);
            Entry previous = discovered.get(next.id);
            if (previous != null) {
                copies.add(next.id);
                // 同一张卡保留已选路径，首次发现优先规范名称；正文冲突时不在列表中任选一份。
                if (previous.identity == null || next.identity == null || !previous.identity.equals(next.identity)) {
                    next = Entry.unreadable(next.id, directory.resolve(next.id + ".png"));
                } else if (preferred(previous, next)) return;
            }
            discovered = discovered.with(next.id, next);
        }

        @Override
        public void close() throws IOException {
            if (stream != null) stream.close();
            stream = null;
            files = null;
        }
    }
}
