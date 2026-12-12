package club.heiqi.qz_architect.core.library;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Iterator;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import club.heiqi.qz_architect.core.collection.PersistentMap;
import club.heiqi.qz_architect.storage.png.PngCardReader;
import club.heiqi.qz_architect.storage.png.PngCardRewriter;

/** 卡内身份索引。后台分片发现和发布，客户端与服务端只读取同一不可变版本，不在渲染或宿主线程扫描磁盘。 */
public final class BlueprintIndex {

    public static final class Entry {

        public final UUID id;
        public final Path file;
        public final BlueprintIdentity identity;
        public final String name;
        private final BasicFileAttributes stamp;

        private Entry(UUID id, Path file, BlueprintIdentity identity, String name, BasicFileAttributes stamp) {
            this.id = id;
            this.file = file;
            this.identity = identity;
            this.name = name;
            this.stamp = stamp;
        }

        private boolean matches(BasicFileAttributes current) {
            return stamp != null && stamp.size() == current.size()
                && stamp.lastModifiedTime().equals(current.lastModifiedTime())
                && Objects.equals(stamp.fileKey(), current.fileKey());
        }

        private boolean preferred() {
            return file.getFileName().toString().equals(BlueprintFileName.preferred(name));
        }
    }

    private final Path directory;
    private volatile PersistentMap<UUID, Entry> entries = PersistentMap.empty();
    private volatile PersistentMap<Path, Entry> byPath = PersistentMap.empty();
    private long revision;

    public BlueprintIndex(Path directory) {
        this.directory = directory.toAbsolutePath().normalize();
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

    Entry find(UUID id) {
        return entries.get(id);
    }

    // 只在正式文件发布后调用。文件版本留给下轮扫描核验，避免发布成功后再因属性读取失败而误报。
    synchronized void published(BlueprintIdentity identity, Path file, String name) {
        Entry old = entries.get(identity.id);
        if (old != null) byPath = byPath.without(old.file);
        Entry next = new Entry(identity.id, file, identity, name, null);
        entries = entries.with(identity.id, next);
        revision++;
    }

    private void requireCurrent(BlueprintIdentity identity, Path file) throws IOException {
        Entry current = entries.get(identity.id);
        if (current == null || !identity.equals(current.identity) || !current.file.equals(file))
            throw new IOException("蓝图身份或文件位置已变化，请刷新列表");
    }

    /** 仅在所属会话确认仍有发布权、重写器验证原文件版本之后调用。封面写回不改变路径。 */
    public synchronized void replace(Path staged, Path source, BlueprintIdentity identity, String name)
        throws IOException {
        requireCurrent(identity, source);
        if (name == null) {
            PngCardRewriter.atomicReplace(staged, source);
            // 封面虽不改身份，文件版本已变；并发扫描不能把替换期间的旧结果发布回来。
            byPath = byPath.without(source);
            revision++;
            return;
        }
        Path target = BlueprintFileName.available(directory, name, identity.id, source);
        if (source.equals(target)) {
            PngCardRewriter.atomicReplace(staged, target);
        } else {
            // 新名称绝不覆盖。先公开完整的新卡，再移除旧名；移动原卡后再覆盖它会在 Windows 上碰到旧读句柄。
            Files.move(staged, target);
            try {
                Files.delete(source);
            } catch (IOException | RuntimeException error) {
                throw new PngCardRewriter.PublicationUnknown("新文件已保存，但未能移除旧名称：" + source, error);
            }
        }
        published(identity, target, name);
    }

    public synchronized void delete(BlueprintIdentity identity, Path file) throws IOException {
        requireCurrent(identity, file);
        Files.delete(file);
        UUID id = identity.id;
        byPath = byPath.without(file);
        entries = entries.without(id);
        revision++;
    }

    public Scan scan() {
        return new Scan();
    }

    /** 只读定位头；同路径、同版本复用上次核验结果。同步发布与扫描相撞时丢弃旧扫描，不能盖回旧路径。 */
    public final class Scan implements Closeable {

        private DirectoryStream<Path> stream;
        private Iterator<Path> files;
        private PersistentMap<UUID, Entry> discovered;
        private PersistentMap<Path, Entry> checked;
        private long started;
        private boolean complete;

        private Scan() {}

        public boolean advance(long deadline, BooleanSupplier active) throws IOException {
            if (complete) return true;
            if (stream == null) {
                synchronized (BlueprintIndex.this) {
                    started = revision;
                }
                discovered = PersistentMap.empty();
                checked = PersistentMap.empty();
                stream = Files.newDirectoryStream(directory);
                files = stream.iterator();
            }
            do {
                if (!active.getAsBoolean() || Thread.currentThread().isInterrupted())
                    throw new java.io.InterruptedIOException("蓝图库扫描已停止");
                if (!files.hasNext()) {
                    close();
                    synchronized (BlueprintIndex.this) {
                        if (started != revision) return false;
                        entries = discovered;
                        byPath = checked;
                        revision++;
                        complete = true;
                        return true;
                    }
                }
                Path file = files.next();
                String name = file.getFileName().toString();
                if (!name.toLowerCase(Locale.ROOT).endsWith(".png")) continue;
                Entry entry = inspect(file, active);
                if (entry != null) include(entry);
            } while (System.nanoTime() < deadline);
            return false;
        }

        private Entry inspect(Path file, BooleanSupplier active) {
            try {
                BasicFileAttributes stamp = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (!stamp.isRegularFile()) return null;
                Entry known = byPath.get(file);
                if (known != null && known.matches(stamp) && known.file.toString().equals(file.toString())) return known;
                try (PngCardReader card = PngCardReader.openStreaming(file, active)) {
                    BlueprintIdentity identity = card.identity();
                    return new Entry(identity.id, file, identity, card.name(), stamp);
                }
            } catch (PngCardReader.OrdinaryPngException ordinary) {
                return null;
            } catch (IOException error) {
                // 只有旧格式的文件名能为坏卡提供独立的诊断标识。
                String name = file.getFileName().toString();
                if (name.length() != 40) return null;
                try {
                    UUID id = UUID.fromString(name.substring(0, 36));
                    if (name.equalsIgnoreCase(id + ".png")) return new Entry(id, file, null, "", null);
                } catch (IllegalArgumentException ignored) {}
                return null;
            }
        }

        private boolean preferred(Entry first, Entry second) {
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
                // 同一张卡保留已选路径，首次发现优先规范名称；正文冲突时不在列表中任选一份。
                if (previous.identity == null || next.identity == null || !previous.identity.equals(next.identity)) {
                    next = new Entry(next.id, directory.resolve(next.id + ".png"), null, "", null);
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
