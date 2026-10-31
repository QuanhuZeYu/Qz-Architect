package club.heiqi.qz_architect.storage.material;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInput;
import java.io.DataInputStream;
import java.io.DataOutput;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.BooleanSupplier;

import club.heiqi.qz_architect.core.material.MaterialDemand;

/** 有界批次与平衡外部归并共用可续进状态；写 run 和归并均逐行消耗工作片预算。 */
final class MaterialDemandRows implements AutoCloseable {

    private static final int MAX_KEYS = 4096, MAX_KEY_BYTES = 1024 * 1024;
    private final Path directory;
    private final BooleanSupplier active;
    private final TreeMap<MaterialDemand.Row, Long> batch = new TreeMap<>(MaterialDemand.Row::compareItem);
    private final List<Run> levels = new ArrayList<>();
    private final Set<Path> temporary = new HashSet<>();
    private final Map<String, Preview> previews = new LinkedHashMap<>();
    private long keyBytes, processedMergeRows;
    private boolean flushRequested, finishing, finished, finalMerge;
    private int carryLevel, finalLevel;
    private Run carry, result;
    private Flush flush;
    private Merge merge;

    MaterialDemandRows(Path directory, BooleanSupplier active) {
        this.directory = directory;
        this.active = active;
    }

    private void check() throws IOException {
        if (!active.getAsBoolean() || Thread.currentThread()
            .isInterrupted()) throw new IOException("材料汇总用途已结束");
    }

    /** false 表示本行尚未接纳，调用者先推进 spill，再原样重试这一行。 */
    boolean add(MaterialDemand.Row row) throws IOException {
        check();
        if (finishing || hasWork()) throw new IllegalStateException("材料行写入阶段无效");
        Long previous = batch.get(row);
        long bytes = row.memoryBytes();
        if (previous == null && !batch.isEmpty() && (batch.size() == MAX_KEYS || keyBytes + bytes > MAX_KEY_BYTES)) {
            flushRequested = true;
            return false;
        }
        batch.put(row, previous == null ? row.count : Math.addExact(previous, row.count));
        if (previous == null) keyBytes += bytes;
        for (Preview preview : previews.values()) preview.add(row, row.count);
        return true;
    }

    Preview observe(String query) {
        Preview preview = previews.get(query);
        if (preview == null) {
            preview = new Preview(query);
            previews.put(query, preview);
            // 后订阅只从当前批次补种，先前落盘量不重扫；其数量仍是合法下界。
            for (Map.Entry<MaterialDemand.Row, Long> entry : batch.entrySet())
                preview.add(entry.getKey(), entry.getValue());
        }
        preview.users++;
        return preview;
    }

    void release(Preview preview) {
        if (preview != null && --preview.users == 0) {
            previews.remove(preview.query);
            preview.rows.clear();
        }
    }

    static final class Preview {

        final String query;
        final TreeMap<MaterialDemand.Row, Long> rows = new TreeMap<>(MaterialDemand.Row::compareItem);
        int users;
        long bytes;

        Preview(String query) {
            this.query = query;
        }

        void add(MaterialDemand.Row row, long count) {
            if (!row.identity.toLowerCase(Locale.ROOT)
                .contains(query)) return;
            Long previous = rows.get(row);
            if (previous != null) {
                rows.put(row, Math.addExact(previous, count));
                return;
            }
            if (rows.size() == MaterialDemand.MAX_ROWS && row.compareItem(rows.lastKey()) > 0) return;
            rows.put(row, count);
            bytes += row.memoryBytes();
            while (rows.size() > MaterialDemand.MAX_ROWS || bytes > MaterialDemand.MAX_PAGE_BYTES) {
                MaterialDemand.Row last = rows.lastKey();
                rows.remove(last);
                bytes -= last.memoryBytes();
            }
        }

        List<MaterialDemand.Row> snapshot() {
            List<MaterialDemand.Row> result = new ArrayList<>(rows.size());
            for (Map.Entry<MaterialDemand.Row, Long> entry : rows.entrySet()) result.add(
                entry.getKey()
                    .withCount(entry.getValue()));
            return result;
        }
    }

    boolean hasWork() {
        return flushRequested || flush != null || carry != null || merge != null || finishing && !finished;
    }

    void finish() {
        finishing = true;
    }

    boolean finished() {
        return finished;
    }

    long processedMergeRows() {
        return processedMergeRows;
    }

    Run takeResult() {
        if (!finished || result == null) throw new IllegalStateException("材料最终行尚未完成");
        Run retained = result;
        temporary.remove(retained.path);
        result = null;
        return retained;
    }

    private Path create() throws IOException {
        Path file = Files.createTempFile(directory, "materials-", ".tmp");
        temporary.add(file);
        return file;
    }

    private void remove(Run run) throws IOException {
        Files.deleteIfExists(run.path);
        temporary.remove(run.path);
    }

    void advance(MaterialDemandWork work) throws IOException {
        while (hasWork() && work.available()) {
            check();
            if (merge != null) {
                if (!merge.advance(work)) return;
                Run merged = new Run(merge.path, merge.written);
                Run left = merge.leftRun, right = merge.rightRun;
                merge.close();
                merge = null;
                remove(left);
                remove(right);
                if (finalMerge) result = merged;
                else {
                    carry = merged;
                    carryLevel++;
                }
                continue;
            }
            if (flush != null) {
                if (!flush.advance(work)) return;
                carry = new Run(flush.path, flush.written);
                carryLevel = 0;
                flush.close();
                flush = null;
                batch.clear();
                keyBytes = 0;
                continue;
            }
            if (carry != null) {
                if (carryLevel < levels.size() && levels.get(carryLevel) != null) {
                    merge = new Merge(levels.get(carryLevel), carry);
                    levels.set(carryLevel, null);
                    carry = null;
                    finalMerge = false;
                } else {
                    if (carryLevel == levels.size()) levels.add(carry);
                    else levels.set(carryLevel, carry);
                    carry = null;
                }
                continue;
            }
            if (flushRequested) {
                flushRequested = false;
                if (!batch.isEmpty()) flush = new Flush();
                continue;
            }
            if (finishing) {
                if (!batch.isEmpty()) {
                    flushRequested = true;
                    continue;
                }
                while (finalLevel < levels.size() && levels.get(finalLevel) == null) finalLevel++;
                if (finalLevel == levels.size()) {
                    if (result == null) result = new Run(create(), 0);
                    levels.clear();
                    finished = true;
                    continue;
                }
                Run next = levels.get(finalLevel);
                levels.set(finalLevel++, null);
                if (result == null) result = next;
                else {
                    merge = new Merge(result, next);
                    result = null;
                    finalMerge = true;
                }
            }
        }
    }

    static final class Run {

        final Path path;
        final long rows;

        Run(Path path, long rows) {
            this.path = path;
            this.rows = rows;
        }
    }

    private final class Flush implements AutoCloseable {

        final Path path;
        final DataOutputStream out;
        final Iterator<Map.Entry<MaterialDemand.Row, Long>> iterator = batch.entrySet()
            .iterator();
        long written;

        Flush() throws IOException {
            path = create();
            out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(path)));
        }

        boolean advance(MaterialDemandWork work) throws IOException {
            while (iterator.hasNext()) {
                if (!work.take()) return false;
                check();
                Map.Entry<MaterialDemand.Row, Long> entry = iterator.next();
                write(
                    out,
                    entry.getKey()
                        .withCount(entry.getValue()));
                written++;
            }
            return true;
        }

        @Override
        public void close() throws IOException {
            out.close();
        }
    }

    private final class Merge implements AutoCloseable {

        final Run leftRun, rightRun;
        final Path path;
        DataInputStream left, right;
        DataOutputStream out;
        MaterialDemand.Row x, y;
        boolean loaded;
        long written;

        Merge(Run a, Run b) throws IOException {
            leftRun = a;
            rightRun = b;
            path = create();
            try {
                left = new DataInputStream(new BufferedInputStream(Files.newInputStream(a.path)));
                right = new DataInputStream(new BufferedInputStream(Files.newInputStream(b.path)));
                out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(path)));
            } catch (IOException | RuntimeException | Error failure) {
                try {
                    close();
                } catch (IOException cleanup) {
                    failure.addSuppressed(cleanup);
                }
                throw failure;
            }
        }

        boolean advance(MaterialDemandWork work) throws IOException {
            while (work.take()) {
                check();
                if (!loaded) {
                    x = read(left);
                    y = read(right);
                    loaded = true;
                }
                if (x == null && y == null) return true;
                int order = x == null ? 1 : y == null ? -1 : x.compareItem(y);
                if (order == 0) {
                    write(out, x.withCount(Math.addExact(x.count, y.count)));
                    x = read(left);
                    y = read(right);
                    processedMergeRows = Math.addExact(processedMergeRows, 2);
                } else if (order < 0) {
                    write(out, x);
                    x = read(left);
                    processedMergeRows = Math.incrementExact(processedMergeRows);
                } else {
                    write(out, y);
                    y = read(right);
                    processedMergeRows = Math.incrementExact(processedMergeRows);
                }
                written++;
                if (x == null && y == null) return true;
            }
            return false;
        }

        @Override
        public void close() throws IOException {
            IOException failure = null;
            if (left != null) try {
                left.close();
            } catch (IOException error) {
                failure = error;
            }
            if (right != null) try {
                right.close();
            } catch (IOException error) {
                if (failure == null) failure = error;
                else failure.addSuppressed(error);
            }
            if (out != null) try {
                out.close();
            } catch (IOException error) {
                if (failure == null) failure = error;
                else failure.addSuppressed(error);
            }
            left = null;
            right = null;
            out = null;
            x = null;
            y = null;
            if (failure != null) throw failure;
        }
    }

    private static void write(DataOutput out, MaterialDemand.Row row) throws IOException {
        byte[] bytes = row.identity.getBytes(StandardCharsets.UTF_8);
        out.writeInt(bytes.length);
        out.write(bytes);
        out.writeInt(row.damage);
        out.writeLong(row.count);
        byte[] data = row.data();
        out.writeInt(data == null ? -1 : data.length);
        if (data != null) out.write(data);
    }

    private static MaterialDemand.Row read(DataInputStream in) throws IOException {
        return read(in, in.read());
    }

    static MaterialDemand.Row read(RandomAccessFile in) throws IOException {
        return read(in, in.read());
    }

    private static MaterialDemand.Row read(DataInput in, int first) throws IOException {
        if (first < 0) return null;
        int length = first << 24 | in.readUnsignedByte() << 16 | in.readUnsignedByte() << 8 | in.readUnsignedByte();
        if (length <= 0 || length > MaterialDemand.MAX_IDENTITY_LENGTH * 4) throw new IOException("材料索引身份长度无效");
        byte[] bytes = new byte[length];
        in.readFully(bytes);
        try {
            String identity = StandardCharsets.UTF_8.newDecoder()
                .decode(ByteBuffer.wrap(bytes))
                .toString();
            int damage = in.readInt();
            long count = in.readLong();
            int dataLength = in.readInt();
            if (dataLength < -1 || dataLength > MaterialDemand.MAX_DATA_BYTES) throw new IOException("材料物品资料长度无效");
            byte[] data = dataLength == -1 ? null : new byte[dataLength];
            if (data != null) in.readFully(data);
            return new MaterialDemand.Row(identity, damage, count, data);
        } catch (CharacterCodingException | IllegalArgumentException failure) {
            throw new IOException("材料索引行无效", failure);
        }
    }

    @Override
    public void close() throws IOException {
        IOException failure = null;
        if (flush != null) try {
            flush.close();
        } catch (IOException error) {
            failure = error;
        }
        if (merge != null) try {
            merge.close();
        } catch (IOException error) {
            if (failure == null) failure = error;
            else failure.addSuppressed(error);
        }
        flush = null;
        merge = null;
        batch.clear();
        levels.clear();
        previews.clear();
        carry = null;
        result = null;
        for (Path file : temporary) try {
            Files.deleteIfExists(file);
        } catch (IOException error) {
            if (failure == null) failure = error;
            else failure.addSuppressed(error);
        }
        temporary.clear();
        if (failure != null) throw failure;
    }
}
