package club.heiqi.qz_architect.core.model;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.zip.CRC32;

import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.library.BlueprintSummary;
import club.heiqi.qz_architect.storage.png.PngCardReader;
import club.heiqi.qz_architect.storage.png.PngCardRewriter;

/**
 * 参数蓝图和节点组共用单文件：版本、带 CRC 的图头、按引用顺序排列的原始 PNG 长度与数据。
 * 单次后台任务独占；打开只读图头和区间，首次使用才提取并完整校验卡片。先关闭来源读者，再关闭归档。
 */
public final class ModelArchive implements Closeable, Function<BlueprintIdentity, Path> {
    private static final int MAGIC = 0x515A4D47; // QZMG
    private static final int VERSION = 1;
    private final Path file;
    private final BasicFileAttributes version;
    private final BooleanSupplier active;
    private final ModelGraph graph;
    private final Map<BlueprintIdentity, Entry> entries = new LinkedHashMap<>();
    private boolean closed;

    private static final class Entry {
        final ModelCard card;
        final long offset, length;
        Path cached;

        Entry(ModelCard card, long offset, long length) {
            this.card = card;
            this.offset = offset;
            this.length = length;
        }
    }

    public static ModelArchive open(Path file) throws IOException {
        return open(file, () -> true);
    }

    public static ModelArchive open(Path file, BooleanSupplier active) throws IOException {
        return new ModelArchive(file.toAbsolutePath(), active);
    }

    public static ModelGraph load(Path file) throws IOException {
        try (ModelArchive archive = open(file)) {
            return archive.graph();
        }
    }

    public ModelGraph graph() {
        return graph;
    }

    boolean contains(BlueprintIdentity identity) {
        return entries.containsKey(identity);
    }

    private ModelArchive(Path file, BooleanSupplier active) throws IOException {
        this.file = file;
        this.active = active;
        check(active);
        version = attributes(file);
        try (RandomAccessFile source = new RandomAccessFile(file.toFile(), "r")) {
            if (source.readInt() != MAGIC || source.readInt() != VERSION) {
                throw new IOException("无法识别的参数蓝图格式或版本");
            }
            int size = source.readInt();
            if (size <= 0 || size > ModelArchiveGraph.MAX_BYTES) {
                throw new IOException("参数蓝图头长度无效");
            }
            byte[] header = new byte[size];
            source.readFully(header);
            if (source.readInt() != checksum(header)) {
                throw new IOException("参数蓝图头校验失败");
            }
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(header));
            ModelArchiveGraph codec = new ModelArchiveGraph();
            int mode = in.readUnsignedByte();
            graph = codec.read(in, 1);
            if (mode > 1 || in.available() != 0) {
                throw new IOException("参数蓝图头格式无效");
            }
            if (mode == 1) {
                index(source, codec);
            }
            if (source.getFilePointer() != version.size()) {
                throw new IOException("参数蓝图含多余数据");
            }
        } catch (IllegalArgumentException invalid) {
            throw new IOException("参数蓝图节点数据无效", invalid);
        }
        unchanged(file, version);
    }

    private void index(RandomAccessFile source, ModelArchiveGraph codec) throws IOException {
        for (ModelCard card : codec.cards.values()) {
            check(active);
            long length = source.readLong();
            long offset = source.getFilePointer();
            if (length <= 0 || length > version.size() - offset) {
                throw new IOException("内嵌蓝图区间越界");
            }
            entries.put(card.identity, new Entry(card, offset, length));
            source.seek(offset + length);
        }
    }

    /** 没有打包该身份时返回 null，损坏和任务取消通过 UncheckedIOException 透传。 */
    @Override
    public Path apply(BlueprintIdentity identity) {
        if (closed) {
            throw new IllegalStateException("参数蓝图已关闭");
        }
        Entry entry = entries.get(identity);
        if (entry == null) {
            return null;
        }
        try {
            check(active);
            if (entry.cached == null) {
                extract(entry);
            }
            return entry.cached;
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private void extract(Entry entry) throws IOException {
        unchanged(file, version);
        Path cache = Files.createTempFile("qz-model-", ".png");
        try {
            try (RandomAccessFile source = new RandomAccessFile(file.toFile(), "r");
                OutputStream out = Files.newOutputStream(cache)) {
                source.seek(entry.offset);
                copy(source, out, entry.length, active);
            }
            unchanged(file, version);
            verify(cache, entry.card, active);
            entry.cached = cache;
        } finally {
            if (entry.cached == null) {
                Files.deleteIfExists(cache);
            }
        }
    }

    @Override
    public void close() throws IOException {
        closed = true;
        IOException failure = null;
        for (Entry entry : entries.values()) {
            if (entry.cached == null) {
                continue;
            }
            try {
                Files.deleteIfExists(entry.cached);
                entry.cached = null;
            } catch (IOException error) {
                if (failure == null) {
                    failure = error;
                } else {
                    failure.addSuppressed(error);
                }
            }
        }
        if (failure != null) {
            throw failure;
        }
    }

    /** files 为空时仅保存引用；否则必须取得每个来源。完整写入后才原子替换目标。 */
    public static void save(Path file, ModelGraph graph, Function<BlueprintIdentity, Path> files,
        BooleanSupplier active) throws IOException {
        check(active);
        Path target = file.toAbsolutePath();
        Files.createDirectories(target.getParent());
        Path staged = Files.createTempFile(target.getParent(), "qz-model-", ".tmp");
        try {
            try (DataOutputStream out = new DataOutputStream(Files.newOutputStream(staged))) {
                ModelArchiveGraph codec = new ModelArchiveGraph();
                writeHeader(out, codec, graph, files != null);
                if (files != null) {
                    for (ModelCard card : codec.cards.values()) {
                        check(active);
                        append(out, files.apply(card.identity), card, target, active);
                    }
                }
            } catch (UncheckedIOException error) {
                throw error.getCause();
            }
            check(active);
            Files.move(staged, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(staged);
        }
    }

    private static void writeHeader(DataOutputStream out, ModelArchiveGraph codec, ModelGraph graph,
        boolean packed) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream data = new DataOutputStream(bytes);
        data.writeBoolean(packed);
        codec.write(data, graph);
        if (bytes.size() > ModelArchiveGraph.MAX_BYTES) {
            throw new IOException("参数蓝图头过大");
        }
        byte[] header = bytes.toByteArray();
        out.writeInt(MAGIC);
        out.writeInt(VERSION);
        out.writeInt(header.length);
        out.write(header);
        out.writeInt(checksum(header));
    }

    private static int checksum(byte[] header) {
        CRC32 crc = new CRC32();
        crc.update(header);
        return (int) crc.getValue();
    }

    private static void append(DataOutputStream out, Path path, ModelCard card, Path target, BooleanSupplier active)
        throws IOException {
        if (path == null) {
            throw new IOException("缺少打包来源：" + card.name);
        }
        if (Files.exists(target) && Files.isSameFile(path, target)) {
            throw new IOException("保存路径与来源蓝图相同");
        }
        BasicFileAttributes stamp = attributes(path);
        verify(path, card, active);
        try (RandomAccessFile source = new RandomAccessFile(path.toFile(), "r")) {
            out.writeLong(stamp.size());
            copy(source, out, stamp.size(), active);
        }
        unchanged(path, stamp);
    }

    private static void verify(Path path, ModelCard card, BooleanSupplier active) throws IOException {
        PngCardRewriter.verify(path, card.identity, active);
        BlueprintSummary summary = PngCardReader.summary(path);
        if (summary.sizeX != card.sizeX || summary.sizeY != card.sizeY || summary.sizeZ != card.sizeZ) {
            throw new IOException("内嵌蓝图尺寸不符：" + card.name);
        }
    }

    private static BasicFileAttributes attributes(Path path) throws IOException {
        BasicFileAttributes stamp = Files.readAttributes(path, BasicFileAttributes.class);
        if (!stamp.isRegularFile()) {
            throw new IOException("需要普通文件");
        }
        return stamp;
    }

    private static void unchanged(Path path, BasicFileAttributes stamp) throws IOException {
        BasicFileAttributes now = attributes(path);
        if (now.size() != stamp.size() || !now.lastModifiedTime().equals(stamp.lastModifiedTime())
            || !now.creationTime().equals(stamp.creationTime()) || !Objects.equals(now.fileKey(), stamp.fileKey())) {
            throw new IOException("建模来源已变化");
        }
    }

    private static void copy(RandomAccessFile source, OutputStream out, long remaining, BooleanSupplier active)
        throws IOException {
        byte[] buffer = new byte[64 * 1024];
        while (remaining > 0) {
            check(active);
            int count = (int) Math.min(remaining, buffer.length);
            source.readFully(buffer, 0, count);
            out.write(buffer, 0, count);
            remaining -= count;
        }
    }

    private static void check(BooleanSupplier active) throws IOException {
        if (!active.getAsBoolean() || Thread.currentThread().isInterrupted()) {
            throw new IOException("参数蓝图操作已取消");
        }
    }
}
