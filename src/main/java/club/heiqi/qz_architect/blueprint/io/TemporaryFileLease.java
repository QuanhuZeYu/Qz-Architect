package club.heiqi.qz_architect.blueprint.io;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.UUID;

/**
 * 临时文件的独立清理责任。固定目录与固定文件名构成清理记录，不记录任意待删除路径。
 * 先持锁并强制写入归属标记，再交付数据路径；活租约的文件绝不会由恢复清理删除。
 * 调用方必须先关闭全部数据句柄，再 close。本方法删除失败时仅交接文件删除责任，
 * 不接管业务结算、世界资源或未结束的 IO。下一次恢复可重试，进程重启也不丢清理记录。
 */
public final class TemporaryFileLease implements AutoCloseable {
    private static final String ROOT = ".qz-architect-temporary";
    private static final long MAGIC = 0x515A54454D503031L;
    private final Path entry;
    private FileChannel marker;
    private FileLock lock;
    private boolean closed;

    private TemporaryFileLease(Path entry, FileChannel marker, FileLock lock) {
        this.entry = entry;
        this.marker = marker;
        this.lock = lock;
    }

    public static TemporaryFileLease create(Path parent) throws IOException {
        Path root = parent.resolve(ROOT);
        Files.createDirectories(root);
        if (Files.isSymbolicLink(root)) throw new IOException("Temporary ownership root cannot be a symbolic link");
        recover(parent, 16);
        Path entry = Files.createDirectory(root.resolve(UUID.randomUUID().toString()));
        FileChannel marker = FileChannel.open(entry.resolve("owner"), StandardOpenOption.CREATE_NEW,
            StandardOpenOption.READ, StandardOpenOption.WRITE);
        FileLock lock = null;
        try {
            lock = marker.lock();
            ByteBuffer bytes = ByteBuffer.allocate(Long.BYTES).putLong(MAGIC);
            bytes.flip();
            while (bytes.hasRemaining()) marker.write(bytes);
            marker.force(true);
            Files.createFile(entry.resolve("data"));
            return new TemporaryFileLease(entry, marker, lock);
        } catch (IOException | RuntimeException failure) {
            try { if (lock != null) lock.release(); } catch (IOException cleanup) { failure.addSuppressed(cleanup); }
            try { marker.close(); } catch (IOException cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    public Path path() {
        if (closed) throw new IllegalStateException("Temporary lease is closed");
        return entry.resolve("data");
    }

    /** 返回 false 表示删除责任已交给持久记录；数据句柄必须在调用前全部关闭。 */
    public boolean release() throws IOException {
        if (closed) return !Files.exists(entry, LinkOption.NOFOLLOW_LINKS);
        boolean deleted = false;
        try {
            Files.deleteIfExists(entry.resolve("data"));
            deleted = true;
        } catch (IOException deferred) {
            // 已 force 的 owner 记录仍在；不能递归删目录或吞掉尚未关闭的数据句柄。
        }
        if (lock != null) { lock.release(); lock = null; }
        if (marker != null) { marker.close(); marker = null; }
        closed = true;
        if (deleted) removeEmptyEntry(entry);
        return !Files.exists(entry, LinkOption.NOFOLLOW_LINKS);
    }

    @Override public void close() throws IOException { release(); }

    /** 有界恢复，只处理带本格式标记且不被活租约持有的条目；绝不递归删除外来内容。 */
    public static int recover(Path parent, int maxEntries) throws IOException {
        if (maxEntries <= 0) throw new IllegalArgumentException("Recovery budget must be positive");
        Path root = parent.resolve(ROOT);
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) return 0;
        int visited = 0;
        int cleaned = 0;
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(root)) {
            for (Path entry : entries) {
                if (visited++ >= maxEntries) break;
                if (!Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)) continue;
                try { UUID.fromString(entry.getFileName().toString()); }
                catch (IllegalArgumentException foreign) { continue; }
                Path owner = entry.resolve("owner");
                if (!Files.isRegularFile(owner, LinkOption.NOFOLLOW_LINKS)) continue;
                boolean deleted = false;
                try (FileChannel marker = FileChannel.open(owner, StandardOpenOption.READ, StandardOpenOption.WRITE,
                    LinkOption.NOFOLLOW_LINKS)) {
                    FileLock lease;
                    try { lease = marker.tryLock(); }
                    catch (OverlappingFileLockException active) { continue; }
                    if (lease == null) continue;
                    try {
                        ByteBuffer bytes = ByteBuffer.allocate(Long.BYTES);
                        if (marker.size() != Long.BYTES) continue;
                        while (bytes.hasRemaining() && marker.read(bytes) >= 0) { }
                        if (bytes.hasRemaining()) continue;
                        bytes.flip();
                        if (bytes.getLong() != MAGIC) continue;
                        Files.deleteIfExists(entry.resolve("data"));
                        deleted = true;
                    } finally { lease.release(); }
                } catch (IOException retryLater) {
                    // 一个条目的故障不能阻止其余条目收敛；保留记录供后续恢复。
                }
                if (deleted && removeEmptyEntry(entry)) cleaned++;
            }
        }
        return cleaned;
    }

    private static boolean removeEmptyEntry(Path entry) {
        try {
            // 额外文件存在时连归属标记也保留，否则障碍移除后将无法恢复空目录。
            try (DirectoryStream<Path> contents = Files.newDirectoryStream(entry)) {
                for (Path child : contents) {
                    if (!child.getFileName().toString().equals("owner")) return false;
                }
            }
            Files.deleteIfExists(entry.resolve("owner"));
            Files.deleteIfExists(entry);
            return true;
        } catch (IOException retryLater) { return false; }
    }
}
