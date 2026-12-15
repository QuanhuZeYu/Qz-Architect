package club.heiqi.qz_architect.storage.png;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.zip.CRC32;

import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.library.BlueprintSummary;
import club.heiqi.qz_architect.storage.binary.BodyReader;
import club.heiqi.qz_architect.storage.binary.ValueCodec;

/** 根据定位头按需读取本体，逐段校验边界与 CRC。 */
public final class PngCardReader implements BodyByteSource {

    private final Path path;
    private FileChannel file;
    private CardFileAccess access;
    private boolean intermittent;
    private final ByteBuffer header = ByteBuffer.allocate(8);
    private final java.util.function.BooleanSupplier active;
    private BlueprintIdentity identity;
    private String name, world;
    private UUID owner;
    private long bodyLength, bodyOffset;
    private int blockSize;
    private ImageHeader image;
    private static final int SEGMENT_CACHE_LIMIT = 8;
    // 成功段与失败段共用固定容量 LRU；来源稳定由调用方的文件 stamp 检查保证。
    private final Map<Long, CachedSegment> segments = new LinkedHashMap<Long, CachedSegment>(
        SEGMENT_CACHE_LIMIT,
        0.75f,
        true);

    private static final class CachedSegment {

        private byte[] bytes;
        private IOException failure;
    }

    public PngCardReader(Path path) throws IOException {
        this(path, () -> true);
    }

    public PngCardReader(Path path, java.util.function.BooleanSupplier active) throws IOException {
        this.active = java.util.Objects.requireNonNull(active);
        this.path = path;
        openChannel();
        try {
            scan();
        } catch (IOException | RuntimeException | Error e) {
            try {
                closeChannel();
            } catch (IOException close) {
                e.addSuppressed(close);
            }
            throw e;
        }
    }

    private void openChannel() throws IOException {
        access = CardFileAccess.beginRead(path);
        try {
            file = FileChannel.open(path);
        } catch (IOException | RuntimeException | Error error) {
            access.endRead();
            access = null;
            throw error;
        }
    }

    private void closeChannel() throws IOException {
        if (access == null) return;
        try {
            file.close();
        } finally {
            access.endRead();
            access = null;
        }
    }

    /**
     * 打开时校验 PNG 头部布局、IHDR 与 qzHd；本体按访问段校验边界、类型与 CRC。
     * 校验范围为定位头及已访问段；局部损坏以 IOException 交由调用方处理。
     */
    public static PngCardReader openStreaming(Path path, java.util.function.BooleanSupplier active) throws IOException {
        return new PngCardReader(path, active);
    }

    /**
     * 长寿命预览由 SharedContentAccess 在每次读取前后核验版本。Windows 不允许替换仍有打开句柄的文件，
     * 因此只在段缓存未命中时重新打开；普通连续消费仍使用同一只读通道。
     */
    public static PngCardReader openShared(Path path, java.util.function.BooleanSupplier active) throws IOException {
        PngCardReader card = new PngCardReader(path, active);
        card.closeChannel();
        card.intermittent = true;
        return card;
    }

    /** 核对头部身份后交出本体读取权；目录或身份失败时由此释放文件。 */
    public static BodyReader openBody(Path path, BlueprintIdentity expected, java.util.function.BooleanSupplier active,
        int cacheLimit) throws IOException {
        PngCardReader card = new PngCardReader(path, active);
        try {
            if (!card.identity.equals(expected)) throw new IOException("蓝图身份已变化");
            return new BodyReader(card, cacheLimit, active);
        } catch (IOException | RuntimeException | Error e) {
            try {
                card.close();
            } catch (IOException close) {
                e.addSuppressed(close);
            }
            throw e;
        }
    }

    public BlueprintIdentity identity() {
        return identity;
    }

    public String name() {
        return name;
    }

    public String world() {
        return world;
    }

    public int imageWidth() {
        return image.width;
    }

    public int imageHeight() {
        return image.height;
    }

    public UUID owner() {
        return owner;
    }

    @Override
    public long length() {
        return bodyLength;
    }

    /** 跳过全部本体段，按需校验并返回独立的节点源图；普通投影返回 null。 */
    public byte[] model() throws IOException {
        checkActive();
        if (!intermittent && access == null) throw new IOException("卡片读取已关闭");
        if (intermittent) openChannel();
        try {
            return readModel();
        } finally {
            if (intermittent) closeChannel();
        }
    }

    private byte[] readModel() throws IOException {
        long blocks = (bodyLength - 1) / blockSize + 1;
        long start;
        try {
            start = Math.addExact(bodyOffset, Math.addExact(bodyLength, Math.multiplyExact(blocks, 12L)));
        } catch (ArithmeticException e) {
            throw new IOException("节点源图定位溢出", e);
        }
        long size = file.size();
        if (start > size - 12L) throw new IOException("卡片尾部缺失");
        file.position(start);
        byte[] model = null;
        byte[] typeBytes = new byte[4];
        while (true) {
            checkActive();
            int length = chunkHeader(typeBytes, size);
            String type = new String(typeBytes, StandardCharsets.US_ASCII);
            if (type.equals("IEND")) {
                if (length != 0 || file.position() != size - 4L) throw new IOException("非法 IEND");
                readChunk(typeBytes, new byte[0], 0);
                return model;
            }
            if (type.equals("qzMd")) {
                if (model != null || length > PngCardWriter.MAX_MODEL || length > size - file.position() - 16L)
                    throw new IOException("非法节点源图位置或长度");
                model = new byte[length];
                readChunk(typeBytes, model, length);
            } else {
                if ((typeBytes[0] & 32) == 0 || type.equals("qzBd") || type.equals("qzHd"))
                    throw new IOException("非法卡片尾部块：" + type);
                file.position(file.position() + length + 4L);
            }
        }
    }

    /** 列表说明与正文共用流式入口，只读取定位头与本体目录描述。 */
    public static BlueprintSummary summary(Path path) throws IOException {
        try (PngCardReader card = new PngCardReader(path); BodyReader body = new BodyReader(card)) {
            return new BlueprintSummary(
                card.identity,
                card.owner,
                card.name,
                card.world,
                card.bodyLength,
                body.sizeX(),
                body.sizeY(),
                body.sizeZ());
        }
    }

    private void readFully(ByteBuffer target) throws IOException {
        while (target.hasRemaining()) {
            if (file.read(target) < 0) throw new java.io.EOFException("卡片数据提前结束");
        }
    }

    private ByteBuffer header(int bytes) throws IOException {
        header.clear();
        header.limit(bytes);
        readFully(header);
        header.flip();
        return header;
    }

    private int chunkHeader(byte[] typeBytes, long size) throws IOException {
        int length = header(8).getInt();
        header.get(typeBytes);
        for (byte c : typeBytes)
            if (!((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z'))) throw new IOException("非法 PNG 块类型");
        if ((typeBytes[2] & 32) != 0 || length < 0 || length > size - file.position() - 4L)
            throw new IOException("非法 PNG 块边界");
        return length;
    }

    private void scan() throws IOException {
        if (header(8).getLong() != PngCardWriter.PNG_SIGNATURE) throw new IOException("不是 PNG 文件");
        boolean imageData = false, imageDataEnded = false, paletteSeen = false;
        long imageBytes = 0;
        byte[] typeBytes = new byte[4];
        while (true) {
            checkActive();
            int length = chunkHeader(typeBytes, file.size());
            String type = new String(typeBytes, StandardCharsets.US_ASCII);
            if (image == null && !type.equals("IHDR")) throw new IOException("IHDR 必须为首块");
            if (imageData && !type.equals("IDAT")) imageDataEnded = true;
            if (type.equals("qzHd")) {
                if (!imageData || length > PngCardWriter.MAX_HEADER) throw new IOException("非法卡片头位置或长度");
            } else if (type.equals("qzBd")) {
                throw new IOException("本体段缺少定位头");
            } else if (type.equals("qzMd")) {
                throw new IOException("节点源图缺少前置本体");
            } else if (type.equals("IDAT")) {
                if (imageDataEnded || (image.colorType == 3 && !paletteSeen)) throw new IOException("非法 IDAT 位置或缺少调色板");
                imageData = true;
                imageBytes += length;
                if (imageBytes > 64L * 1024 * 1024) throw new IOException("封面数据超过读取限额");
            } else if (type.equals("PLTE")) {
                if (paletteSeen || imageData
                    || length == 0
                    || length > 768
                    || length % 3 != 0
                    || image.colorType == 0
                    || image.colorType == 4) throw new IOException("非法 PLTE");
                paletteSeen = true;
            } else if (type.equals("IHDR")) {
                if (image != null || length != 13) throw new IOException("非法 IHDR");
            } else if (type.equals("IEND")) {
                if (length != 0 || !imageData) throw new IOException("非法 IEND");
                throw new OrdinaryPngException();
            } else if ((typeBytes[0] & 32) == 0) throw new IOException("未知 PNG 关键块：" + type);
            if (!type.equals("qzHd") && !type.equals("IHDR")) {
                file.position(file.position() + length + 4L);
                continue;
            }
            byte[] metadata = new byte[length];
            readChunk(typeBytes, metadata, length);
            if (type.equals("qzHd")) {
                readHeader(metadata);
                return;
            }
            image = new ImageHeader(metadata);
        }
    }

    /** 读取与重写共用已通过块长度和 CRC 检查的图像描述。 */
    static final class ImageHeader {

        final int width, height, depth, colorType, interlace;

        ImageHeader(byte[] metadata) throws IOException {
            DataInputStream header = new DataInputStream(new ByteArrayInputStream(metadata));
            width = header.readInt();
            height = header.readInt();
            if (width <= 0 || height <= 0 || width > 8192 || height > 8192) throw new IOException("封面尺寸超过读取限额");
            depth = header.readUnsignedByte();
            colorType = header.readUnsignedByte();
            boolean validDepth = (colorType == 0
                && (depth == 1 || depth == 2 || depth == 4 || depth == 8 || depth == 16))
                || (colorType == 3 && (depth == 1 || depth == 2 || depth == 4 || depth == 8))
                || ((colorType == 2 || colorType == 4 || colorType == 6) && (depth == 8 || depth == 16));
            int compression = header.readUnsignedByte();
            int filter = header.readUnsignedByte();
            interlace = header.readUnsignedByte();
            if (!validDepth || compression != 0 || filter != 0 || interlace > 1) throw new IOException("非法 PNG 图像描述");
        }
    }

    /** 定位头与按需本体段共用 CRC 校验；分步读取以保留取消响应。 */
    private void readChunk(byte[] typeBytes, byte[] bytes, int length) throws IOException {
        CRC32 crc = new CRC32();
        crc.update(typeBytes);
        int used = 0;
        while (used < length) {
            checkActive();
            int n = Math.min(64 * 1024, length - used);
            readFully(ByteBuffer.wrap(bytes, used, n));
            crc.update(bytes, used, n);
            used += n;
        }
        if (header(4).getInt() != (int) crc.getValue())
            throw new IOException("PNG CRC 错误：" + new String(typeBytes, StandardCharsets.US_ASCII));
    }

    private void readHeader(byte[] bytes) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes));
        UUID id = new UUID(in.readLong(), in.readLong());
        byte[] hash = new byte[32];
        in.readFully(hash);
        identity = new BlueprintIdentity(id, hash);
        bodyLength = in.readLong();
        blockSize = in.readInt();
        bodyOffset = in.readLong();
        owner = new UUID(in.readLong(), in.readLong());
        name = ValueCodec.readText(in);
        world = ValueCodec.readText(in);
        if (in.available() != 0 || bodyLength < 64
            || bodyLength > file.size()
            || blockSize != PngCardWriter.BLOCK_SIZE
            || bodyOffset != file.position()) throw new IOException("非法卡片定位头");
    }

    private void checkActive() throws IOException {
        if (!active.getAsBoolean() || Thread.currentThread()
            .isInterrupted()) throw new IOException("卡片读取用途已结束");
    }

    @Override
    public void readFully(long offset, byte[] target, int start, int length) throws IOException {
        checkActive();
        if (offset < 0 || length < 0 || offset > bodyLength - length) throw new IOException("本体读取越界");
        while (length > 0) {
            checkActive();
            long segment = offset / blockSize;
            int local = (int) (offset % blockSize);
            int n = Math.min(length, blockSize - local);
            byte[] bytes = loadSegment(segment);
            System.arraycopy(bytes, local, target, start, n);
            offset += n;
            start += n;
            length -= n;
        }
    }

    private byte[] loadSegment(long segment) throws IOException {
        CachedSegment cached = segments.get(segment);
        if (cached != null) {
            if (cached.failure != null) throw cached.failure;
            return cached.bytes;
        }
        if (segments.size() == SEGMENT_CACHE_LIMIT) {
            Iterator<CachedSegment> oldest = segments.values()
                .iterator();
            cached = oldest.next();
            oldest.remove();
            cached.failure = null;
        } else cached = new CachedSegment();
        try {
            if (intermittent) {
                CachedSegment target = cached;
                CardFileAccess.segment(path, () -> {
                    try (FileChannel input = FileChannel.open(path)) {
                        file = input;
                        readSegment(segment, target);
                    }
                });
            } else readSegment(segment, cached);
        } catch (IOException e) {
            // 先处理取消；活动读取中的损坏段缓存错误，后续访问复用同一结果。
            checkActive();
            cached.failure = e;
            segments.put(segment, cached);
            throw e;
        }
        segments.put(segment, cached);
        return cached.bytes;
    }

    private void readSegment(long segment, CachedSegment cached) throws IOException {
        long position, offset;
        try {
            position = Math.addExact(bodyOffset, Math.multiplyExact(segment, blockSize + 12L));
            offset = Math.multiplyExact(segment, (long) blockSize);
        } catch (ArithmeticException e) {
            throw new IOException("本体段定位溢出", e);
        }
        int length = (int) Math.min(blockSize, bodyLength - offset);
        if (position < 0 || position > file.size() - length - 12L) throw new IOException("本体段边界错误：" + segment);
        file.position(position);
        int storedLength = header(8).getInt();
        byte[] typeBytes = new byte[4];
        header.get(typeBytes);
        if (storedLength != length || typeBytes[0] != 'q'
            || typeBytes[1] != 'z'
            || typeBytes[2] != 'B'
            || typeBytes[3] != 'd') throw new IOException("本体段类型或长度错误：" + segment);
        // 淘汰项的缓冲原地复用，缓存最多持有固定数量的协议段缓冲。
        if (cached.bytes == null) cached.bytes = new byte[blockSize];
        readChunk(typeBytes, cached.bytes, length);
    }

    @Override
    public void close() throws IOException {
        intermittent = false;
        segments.clear();
        closeChannel();
    }

    public static final class OrdinaryPngException extends IOException {

        public OrdinaryPngException() {
            super("普通 PNG：不含蓝图本体");
        }
    }
}
