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
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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
    /**
     * 恢复扫描轮转水位：键=临时根规范化路径，值=上次恢复实际访问到的最后一个条目名。
     * 只存进程内存、生命周期随进程；键数量受调用方传入的 parent 数约束，不会无界增长。
     */
    private static final Map<Path, String> SCAN_WATERMARK = new HashMap<Path, String>();
    /** 恢复扫描互斥：水位的读取与推进必须和一次窗口扫描原子交错，避免并发调用互相回退水位。 */
    private static final Object SCAN_GUARD = new Object();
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

    /**
     * 有界恢复，只处理带本格式标记且不被活租约持有的条目；绝不递归删除外来内容。
     *
     * <p>公平性依据与饥饿消除机制（轮转水位扫描）：目录枚举序不受本实现控制，若每次固定从
     * 枚举序前缀开始消费预算，长期卡在前缀的保活租约或回收失败项会把每次的预算耗在同一批
     * 条目上，排在后缀的老孤儿永远轮不到（前缀饥饿）。这里把条目按文件名字典序排成与枚举序
     * 无关的稳定全序，每次调用从「上次访问终点」的后继开始取环绕窗口（越过末尾回到开头）。
     * 每个被访问的候选——无论回收、保活跳过还是失败——都推进水位，窗口终点因此每轮严格
     * 前进；有限条目集上绕环一周内每个条目必落入某轮窗口，故持续调用下每个孤儿最终都会被
     * 轮到。前缀的卡壳项只会在其后的轮次被周期性重试，不再永久挡住后缀。
     *
     * <p>回收语义不变：单次仍然有界（至多 maxEntries 个候选），每个候选仍走 owner 文件锁 +
     * MAGIC 校验 + data 删除 + 空条目收尾；保活锁跳过、失败保留记录供后续恢复，均不递归删除
     * 外来内容。枚举阶段只收集条目名以建立全序（无逐条目文件操作），逐候选的文件操作仍受预算
     * 约束。水位只存进程内存，进程重启后从头扫描；进程死亡会释放 FileLock，原保活项随之变成
     * 可回收孤儿，不会产生永久饥饿。
     */
    public static int recover(Path parent, int maxEntries) throws IOException {
        if (maxEntries <= 0) throw new IllegalArgumentException("Recovery budget must be positive");
        Path root = parent.resolve(ROOT);
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) return 0;
        synchronized (SCAN_GUARD) {
            List<Path> entries = new ArrayList<Path>();
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(root)) {
                for (Path entry : stream) entries.add(entry);
            }
            entries.sort(Comparator.comparing(entry -> entry.getFileName().toString()));
            Path key = root.toAbsolutePath().normalize();
            String watermark = SCAN_WATERMARK.get(key);
            int start = 0;
            if (watermark != null) {
                // 水位是当前最大名或指向已删除条目时按字典序比较仍有效，环绕回开头继续。
                for (int i = 0; i < entries.size(); i++) {
                    if (entries.get(i).getFileName().toString().compareTo(watermark) > 0) { start = i; break; }
                }
            }
            int size = entries.size();
            int visited = 0;
            int cleaned = 0;
            // 环绕窗口：从水位后继取起，越过末尾回到开头，本轮内不重复访问同一候选。
            for (int offset = 0; offset < size && visited < maxEntries; offset++) {
                Path entry = entries.get((start + offset) % size);
                visited++;
                if (reclaim(entry)) cleaned++;
                SCAN_WATERMARK.put(key, entry.getFileName().toString());
            }
            return cleaned;
        }
    }

    /** 单个候选的回收语义：跳过（外来/无标记/保活持有）与失败（IO 故障/障碍）均返回 false 保留记录。 */
    private static boolean reclaim(Path entry) {
        if (!Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)) return false;
        try { UUID.fromString(entry.getFileName().toString()); }
        catch (IllegalArgumentException foreign) { return false; }
        Path owner = entry.resolve("owner");
        if (!Files.isRegularFile(owner, LinkOption.NOFOLLOW_LINKS)) return false;
        boolean deleted = false;
        try (FileChannel marker = FileChannel.open(owner, StandardOpenOption.READ, StandardOpenOption.WRITE,
            LinkOption.NOFOLLOW_LINKS)) {
            FileLock lease;
            try { lease = marker.tryLock(); }
            catch (OverlappingFileLockException active) { return false; }
            if (lease == null) return false;
            try {
                ByteBuffer bytes = ByteBuffer.allocate(Long.BYTES);
                if (marker.size() != Long.BYTES) return false;
                while (bytes.hasRemaining() && marker.read(bytes) >= 0) { }
                if (bytes.hasRemaining()) return false;
                bytes.flip();
                if (bytes.getLong() != MAGIC) return false;
                Files.deleteIfExists(entry.resolve("data"));
                deleted = true;
            } finally { lease.release(); }
        } catch (IOException retryLater) {
            // 一个条目的故障不能阻止其余条目收敛；保留记录供后续恢复。
        }
        return deleted && removeEmptyEntry(entry);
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
