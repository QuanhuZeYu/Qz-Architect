package club.heiqi.qz_architect.server;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/** 仅由日志工作器访问。固定三个自有槽，绝不遍历或清扫目录中的其他文件。 */
final class RefundObservationStore {
    static final int HARD_FILE_BYTES = 256 * 1024;
    private final Path directory;
    private final ArrayDeque<Integer> oldestFirst = new ArrayDeque<Integer>();
    private int fileBytes;
    private int current;
    private boolean initialized;

    RefundObservationStore(Path directory) { this.directory = directory; }

    void configure(int limit) throws IOException {
        if (limit < RefundObservation.MAX_RECORD_BYTES || limit > HARD_FILE_BYTES) {
            throw new IllegalArgumentException("Invalid refund file limit");
        }
        initialized = false;
        Files.createDirectories(directory);
        if (Files.isSymbolicLink(directory)) throw new IOException("Symbolic observation directory");
        List<Integer> slots = new ArrayList<Integer>();
        FileTime[] times = new FileTime[3];
        for (int i = 0; i < 3; i++) {
            slots.add(Integer.valueOf(i));
            Path path = slot(i);
            if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
                times[i] = Files.getLastModifiedTime(path, LinkOption.NOFOLLOW_LINKS);
                try (FileChannel channel = open(path)) {
                    // 收紧配置只淘汰自有诊断槽；不留半条 JSON。超大旧槽不读入内存。
                    if (channel.size() > limit) channel.truncate(0);
                    else repairTail(channel);
                }
            } else times[i] = FileTime.fromMillis(Long.MIN_VALUE);
        }
        if (oldestFirst.isEmpty()) {
            // 仅启动时依据高精度时间排序，平局按槽号。会话内不再猜测时间先后。
            slots.sort((a, b) -> {
                int byTime = times[a.intValue()].compareTo(times[b.intValue()]);
                return byTime == 0 ? Integer.compare(a.intValue(), b.intValue()) : byTime;
            });
            oldestFirst.addAll(slots);
            current = oldestFirst.getLast().intValue();
        }
        fileBytes = limit;
        initialized = true;
    }

    void append(byte[] record) throws IOException {
        if (!initialized || record.length == 0 || record.length > RefundObservation.MAX_RECORD_BYTES
            || record.length > fileBytes || record[record.length - 1] != '\n') {
            throw new IOException("Invalid observation record size or state");
        }
        try {
            try (FileChannel channel = open(slot(current))) {
                if (channel.size() + record.length <= fileBytes) {
                    channel.position(channel.size());
                    write(channel, record);
                    return;
                }
            }
            current = oldestFirst.removeFirst().intValue();
            oldestFirst.addLast(Integer.valueOf(current));
            try (FileChannel channel = open(slot(current))) {
                channel.truncate(0);
                write(channel, record);
            }
        } catch (IOException | RuntimeException failure) {
            // 写入可能只完成前缀；禁止继续向不明边界追加。下一次配置/会话才有界修复残尾。
            initialized = false;
            throw failure;
        }
    }

    /** 只扫描硬上限以内的自有槽，固定小缓冲寻找最后一条完整 JSONL 边界。 */
    private static void repairTail(FileChannel channel) throws IOException {
        long end = channel.size();
        ByteBuffer buffer = ByteBuffer.allocate(4096);
        while (end > 0) {
            int length = (int) Math.min(end, buffer.capacity());
            long start = end - length;
            buffer.clear();
            buffer.limit(length);
            channel.position(start);
            while (buffer.hasRemaining()) {
                if (channel.read(buffer) < 0) throw new IOException("Observation slot changed while reading");
            }
            for (int i = length - 1; i >= 0; i--) {
                if (buffer.get(i) == '\n') {
                    channel.truncate(start + i + 1);
                    return;
                }
            }
            end = start;
        }
        channel.truncate(0);
    }

    private static void write(FileChannel channel, byte[] record) throws IOException {
        ByteBuffer buffer = ByteBuffer.wrap(record);
        while (buffer.hasRemaining()) channel.write(buffer);
    }

    private static FileChannel open(Path path) throws IOException {
        return FileChannel.open(path, StandardOpenOption.CREATE, StandardOpenOption.READ,
            StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
    }

    private Path slot(int index) { return directory.resolve("refund-" + index + ".jsonl"); }
}
