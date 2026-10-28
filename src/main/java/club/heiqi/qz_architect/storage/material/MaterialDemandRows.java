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
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.BooleanSupplier;
import club.heiqi.qz_architect.core.material.MaterialDemand;

/** 有界批次先合并相同物品，再做平衡外部归并；最终文件每个精确身份只有一行。 */
final class MaterialDemandRows implements AutoCloseable {
    private static final int MAX_KEYS = 4096, MAX_KEY_BYTES = 1024 * 1024;
    private final Path directory;
    private final BooleanSupplier active;
    private final TreeMap<MaterialDemand.Row, Long> batch = new TreeMap<>(MaterialDemandRows::compare);
    private final List<Path> levels = new ArrayList<>();
    private final Set<Path> temporary = new HashSet<>();
    private int keyBytes;
    MaterialDemandRows(Path directory, BooleanSupplier active) { this.directory = directory; this.active = active; }
    static int compare(MaterialDemand.Row a, MaterialDemand.Row b) {
        return a.compareItem(b);
    }
    private void check() throws IOException {
        if (!active.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new IOException("材料汇总用途已结束");
    }
    void add(MaterialDemand.Row row) throws IOException {
        check();
        Long previous = batch.get(row);
        if (previous != null) { batch.put(row, Math.addExact(previous, row.count)); return; }
        int bytes = Math.toIntExact(row.memoryBytes());
        if (batch.size() == MAX_KEYS || keyBytes + bytes > MAX_KEY_BYTES) flush();
        batch.put(row, row.count); keyBytes += bytes;
    }
    private Path create() throws IOException {
        Path file = Files.createTempFile(directory, "materials-", ".tmp"); temporary.add(file); return file;
    }
    private void remove(Path file) throws IOException { Files.delete(file); temporary.remove(file); }
    private void flush() throws IOException {
        if (batch.isEmpty()) return;
        Path run = create();
        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(run)))) {
            for (Map.Entry<MaterialDemand.Row, Long> entry : batch.entrySet()) {
                check(); MaterialDemand.Row key = entry.getKey();
                write(out, key.withCount(entry.getValue()));
            }
        }
        batch.clear(); keyBytes = 0;
        int level = 0;
        while (level < levels.size() && levels.get(level) != null) {
            Path previous = levels.get(level), merged = merge(previous, run);
            remove(previous); remove(run); levels.set(level, null); run = merged; level++;
        }
        if (level == levels.size()) levels.add(run); else levels.set(level, run);
    }
    Path finish() throws IOException {
        flush(); Path result = null;
        for (Path level : levels) if (level != null) {
            if (result == null) result = level;
            else { Path previous = result; result = merge(previous, level); remove(previous); remove(level); }
        }
        levels.clear();
        if (result == null) result = create();
        temporary.remove(result); return result;
    }
    private Path merge(Path a, Path b) throws IOException {
        Path merged = create();
        try (DataInputStream left = new DataInputStream(new BufferedInputStream(Files.newInputStream(a)));
             DataInputStream right = new DataInputStream(new BufferedInputStream(Files.newInputStream(b)));
             DataOutputStream out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(merged)))) {
            MaterialDemand.Row x = read(left), y = read(right);
            while (x != null || y != null) {
                check(); int order = x == null ? 1 : y == null ? -1 : compare(x, y);
                if (order == 0) {
                    write(out, x.withCount(Math.addExact(x.count, y.count)));
                    x = read(left); y = read(right);
                } else if (order < 0) { write(out, x); x = read(left); }
                else { write(out, y); y = read(right); }
            }
        }
        return merged;
    }
    private static void write(DataOutput out, MaterialDemand.Row row) throws IOException {
        byte[] bytes = row.identity.getBytes(StandardCharsets.UTF_8);
        out.writeInt(bytes.length); out.write(bytes); out.writeInt(row.damage); out.writeLong(row.count);
        byte[] data = row.data(); out.writeInt(data == null ? -1 : data.length);
        if (data != null) out.write(data);
    }
    private static MaterialDemand.Row read(DataInputStream in) throws IOException { return read(in, in.read()); }
    static MaterialDemand.Row read(RandomAccessFile in) throws IOException { return read(in, in.read()); }
    private static MaterialDemand.Row read(DataInput in, int first) throws IOException {
        if (first < 0) return null;
        int length = first << 24 | in.readUnsignedByte() << 16 | in.readUnsignedByte() << 8 | in.readUnsignedByte();
        if (length <= 0 || length > MaterialDemand.MAX_IDENTITY_LENGTH * 4) throw new IOException("材料索引身份长度无效");
        byte[] bytes = new byte[length]; in.readFully(bytes);
        try {
            String identity = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            int damage = in.readInt(); long count = in.readLong(); int dataLength = in.readInt();
            if (dataLength < -1 || dataLength > MaterialDemand.MAX_DATA_BYTES) throw new IOException("材料物品资料长度无效");
            byte[] data = dataLength == -1 ? null : new byte[dataLength];
            if (data != null) in.readFully(data);
            return new MaterialDemand.Row(identity, damage, count, data);
        } catch (CharacterCodingException | IllegalArgumentException failure) { throw new IOException("材料索引行无效", failure); }
    }
    @Override public void close() throws IOException {
        batch.clear(); levels.clear(); IOException failure = null;
        for (Path file : temporary) try { Files.deleteIfExists(file); }
        catch (IOException error) { if (failure == null) failure = error; else failure.addSuppressed(error); }
        temporary.clear(); if (failure != null) throw failure;
    }
}
