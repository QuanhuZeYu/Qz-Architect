package club.heiqi.qz_architect.storage.png;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.zip.CRC32;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.storage.binary.ValueCodec;

/** 默认完整校验 PNG 边界与 CRC；流式入口按需校验本体段，均不解码封面。 */
public final class PngCardReader implements BodyByteSource {
    private final RandomAccessFile file;
    private final java.util.function.BooleanSupplier active;
    private BlueprintIdentity identity;
    private String name, world;
    private UUID owner;
    private long bodyLength, bodyOffset;
    private int blockSize;
    private final boolean streaming;
    private static final int SEGMENT_CACHE_LIMIT = 8;
    // 成功段与失败段共用固定容量 LRU；来源稳定由调用方的文件 stamp 检查保证。
    private final Map<Long, CachedSegment> segments = new LinkedHashMap<Long, CachedSegment>(SEGMENT_CACHE_LIMIT, 0.75f, true);
    private static final class CachedSegment {
        private byte[] bytes;
        private IOException failure;
    }
    public PngCardReader(Path path) throws IOException { this(path,true); }
    public PngCardReader(Path path, java.util.function.BooleanSupplier active) throws IOException { this(path, true, active); }
    private PngCardReader(Path path,boolean full) throws IOException { this(path, full, () -> true); }
    private PngCardReader(Path path,boolean full,java.util.function.BooleanSupplier active) throws IOException {
        this(path, full, active, false);
    }
    private PngCardReader(Path path, boolean full, java.util.function.BooleanSupplier active, boolean streaming) throws IOException {
        this.active = java.util.Objects.requireNonNull(active);
        this.streaming = streaming;
        file = new RandomAccessFile(path.toFile(), "r");
        try { scan(full); } catch (IOException | RuntimeException | Error e) { try { file.close(); } catch (IOException close) { e.addSuppressed(close); } throw e; }
    }
    /**
     * 只校验 PNG 头部布局、IHDR 与 qzHd，定位本体后立即返回，不遍历 qzBd。
     * 后续读取校验所访问段的边界、类型与 CRC；不承诺完整尾部或本体哈希有效。
     * 局部损坏以 IOException 交由调用方记录和跳过，不将损坏内容作为有效字节返回。
     */
    public static PngCardReader openStreaming(Path path, java.util.function.BooleanSupplier active) throws IOException {
        return new PngCardReader(path, false, active, true);
    }
    public BlueprintIdentity identity() { return identity; }
    public String name() { return name; }
    public String world() { return world; }
    public UUID owner() { return owner; }
    @Override public long length() { return bodyLength; }
    /** 列表说明只校验外层布局、说明CRC与主体目录描述，不代表主体哈希或语义完整有效。 */
    public static Summary summary(Path path)throws IOException{
        try(PngCardReader card=new PngCardReader(path,false);club.heiqi.qz_architect.storage.binary.BodyReader body=new club.heiqi.qz_architect.storage.binary.BodyReader(card)){
            return new Summary(card.identity,card.owner,card.name,card.world,card.bodyLength,body.sizeX(),body.sizeY(),body.sizeZ());
        }
    }
    public static final class Summary{
        public final BlueprintIdentity identity;public final UUID owner;public final String name,world;public final long bodyLength,sizeX,sizeY,sizeZ;
        private Summary(BlueprintIdentity identity,UUID owner,String name,String world,long bodyLength,long sizeX,long sizeY,long sizeZ){
            this.identity=identity;this.owner=owner;this.name=name;this.world=world;this.bodyLength=bodyLength;this.sizeX=sizeX;this.sizeY=sizeY;this.sizeZ=sizeZ;
        }
    }
    private void scan(boolean full) throws IOException {
        if (file.readLong() != PngCardWriter.PNG_SIGNATURE) throw new IOException("不是 PNG 文件");
        boolean imageHeader = false, imageData = false, imageDataEnded = false, paletteSeen = false, ended = false, bodyEnded = false;
        int colorType = -1;
        long bodySeen = 0, imageBytes = 0;
        byte[] buffer = new byte[64 * 1024];
        while (!ended) {
            checkActive();
            long position = file.getFilePointer();
            int length = file.readInt(); byte[] typeBytes = new byte[4]; file.readFully(typeBytes);
            String type = new String(typeBytes, StandardCharsets.US_ASCII);
            for (byte c : typeBytes) if (!((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z'))) throw new IOException("非法 PNG 块类型");
            if ((typeBytes[2] & 32) != 0 || length < 0 || length > file.length() - file.getFilePointer() - 4)
                throw new IOException("非法 PNG 块边界");
            if (!imageHeader && !type.equals("IHDR")) throw new IOException("IHDR 必须为首块");
            if (bodySeen > 0 && !type.equals("qzBd")) bodyEnded = true;
            if (imageData && !type.equals("IDAT")) imageDataEnded = true;
            if (type.equals("qzHd") && (identity != null || !imageData || bodySeen != 0 || length > PngCardWriter.MAX_HEADER))
                throw new IOException("非法卡片头位置或长度");
            if (type.equals("qzBd")) {
                if(identity==null)throw new IOException("本体段缺少定位头");
                long expectedPosition;try{expectedPosition=Math.addExact(bodyOffset,Math.multiplyExact(bodySeen/blockSize,blockSize+12L));}catch(ArithmeticException e){throw new IOException("本体段定位溢出",e);}
                if (identity == null || bodyEnded || bodySeen >= bodyLength || position != expectedPosition
                    || length != Math.min(blockSize, bodyLength - bodySeen)) throw new IOException("本体段定位或长度错误");
                bodySeen = Math.addExact(bodySeen,length);
            } else if (type.equals("IDAT")) {
                if (identity != null || imageDataEnded || (colorType == 3 && !paletteSeen)) throw new IOException("非法 IDAT 位置或缺少调色板");
                imageData = true; imageBytes += length;
                if (imageBytes > 64L * 1024 * 1024) throw new IOException("封面数据超过读取限额");
            } else if (type.equals("PLTE")) {
                if (paletteSeen || imageData || length == 0 || length > 768 || length % 3 != 0 || colorType == 0 || colorType == 4)
                    throw new IOException("非法 PLTE");
                paletteSeen = true;
            } else if (type.equals("IHDR")) {
                if (imageHeader || length != 13) throw new IOException("非法 IHDR");
                imageHeader = true;
            } else if (type.equals("IEND")) {
                if (length != 0 || !imageData) throw new IOException("非法 IEND");
                ended = true;
            } else if ((typeBytes[0] & 32) == 0) throw new IOException("未知 PNG 关键块：" + type);
            byte[] metadata = type.equals("qzHd") || type.equals("IHDR") ? new byte[length] : null;
            if(!full&&metadata==null){file.seek(Math.addExact(file.getFilePointer(),length));file.readInt();continue;}
            readChunk(typeBytes, length, buffer, metadata);
            if (type.equals("qzHd")) {
                readHeader(metadata);
                if (streaming) return;
            }
            if (type.equals("IHDR")) {
                DataInputStream header = new DataInputStream(new ByteArrayInputStream(metadata));
                int width = header.readInt(), height = header.readInt();
                if (width <= 0 || height <= 0 || width > 8192 || height > 8192) throw new IOException("封面尺寸超过读取限额");
                int depth = header.readUnsignedByte(); colorType = header.readUnsignedByte();
                boolean validDepth = (colorType == 0 && (depth == 1 || depth == 2 || depth == 4 || depth == 8 || depth == 16))
                    || (colorType == 3 && (depth == 1 || depth == 2 || depth == 4 || depth == 8))
                    || ((colorType == 2 || colorType == 4 || colorType == 6) && (depth == 8 || depth == 16));
                if (!validDepth || header.readUnsignedByte() != 0 || header.readUnsignedByte() != 0 || header.readUnsignedByte() > 1)
                    throw new IOException("非法 PNG 图像描述");
            }
        }
        if (file.getFilePointer() != file.length()) throw new IOException("PNG 末尾有多余数据");
        if (identity == null) throw new OrdinaryPngException();
        if (bodySeen != bodyLength) throw new IOException("本体段缺失");
    }
    /** 扫描与按需读取共用 CRC 校验；分步读取以保留取消响应。 */
    private void readChunk(byte[] typeBytes, int length, byte[] buffer, byte[] metadata) throws IOException {
        CRC32 crc = new CRC32(); crc.update(typeBytes);
        int used = 0;
        while (used < length) {
            checkActive();
            int n = Math.min(Math.min(buffer.length, 64 * 1024), length - used);
            byte[] target = metadata == null ? buffer : metadata;
            int start = metadata == null ? 0 : used;
            file.readFully(target, start, n); crc.update(target, start, n);
            used += n;
        }
        if (file.readInt() != (int) crc.getValue())
            throw new IOException("PNG CRC 错误：" + new String(typeBytes, StandardCharsets.US_ASCII));
    }
    private void readHeader(byte[] bytes) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes));
        UUID id = new UUID(in.readLong(), in.readLong()); byte[] hash = new byte[32]; in.readFully(hash);
        identity = new BlueprintIdentity(id, hash); bodyLength = in.readLong(); blockSize = in.readInt(); bodyOffset = in.readLong();
        owner = new UUID(in.readLong(), in.readLong()); name = ValueCodec.readText(in); world = ValueCodec.readText(in);
        if (in.available() != 0 || bodyLength < 64 || bodyLength > file.length() || blockSize != PngCardWriter.BLOCK_SIZE
            || bodyOffset != file.getFilePointer()) throw new IOException("非法卡片定位头");
    }
    private void checkActive() throws IOException {
        if (!active.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new IOException("卡片读取用途已结束");
    }
    @Override public void readFully(long offset, byte[] target, int start, int length) throws IOException {
        checkActive();
        if (offset < 0 || length < 0 || offset > bodyLength - length) throw new IOException("本体读取越界");
        while (length > 0) {
            checkActive();
            long segment = offset / blockSize; int local = (int) (offset % blockSize);
            int n = Math.min(length, blockSize - local);
            if (streaming) {
                byte[] bytes = loadSegment(segment);
                System.arraycopy(bytes, local, target, start, n);
            } else {
                file.seek(bodyOffset + segment * (blockSize + 12L) + 8 + local); file.readFully(target, start, n);
            }
            offset += n; start += n; length -= n;
        }
    }
    private byte[] loadSegment(long segment) throws IOException {
        CachedSegment cached = segments.get(segment);
        if (cached != null) {
            if (cached.failure != null) throw cached.failure;
            return cached.bytes;
        }
        if (segments.size() == SEGMENT_CACHE_LIMIT) {
            Iterator<CachedSegment> oldest = segments.values().iterator();
            cached = oldest.next(); oldest.remove();
            cached.failure = null;
        } else cached = new CachedSegment();
        try {
            readSegment(segment, cached);
        } catch (IOException e) {
            // 取消不是资料损坏；损坏段缓存错误，避免每个格位重复读取整段。
            checkActive();
            cached.failure = e; segments.put(segment, cached);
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
        } catch (ArithmeticException e) { throw new IOException("本体段定位溢出", e); }
        int length = (int) Math.min(blockSize, bodyLength - offset);
        if (position < 0 || position > file.length() - length - 12L) throw new IOException("本体段边界错误：" + segment);
        file.seek(position);
        int storedLength = file.readInt();
        byte[] typeBytes = new byte[4]; file.readFully(typeBytes);
        if (storedLength != length || typeBytes[0] != 'q' || typeBytes[1] != 'z' || typeBytes[2] != 'B' || typeBytes[3] != 'd')
            throw new IOException("本体段类型或长度错误：" + segment);
        // 淘汰项的缓冲原地复用，缓存最多持有固定数量的协议段缓冲。
        if (cached.bytes == null) cached.bytes = new byte[blockSize];
        readChunk(typeBytes, length, cached.bytes, cached.bytes);
    }
    @Override public void close() throws IOException { segments.clear(); file.close(); }
    public static final class OrdinaryPngException extends IOException {
        public OrdinaryPngException() { super("普通 PNG：不含蓝图本体"); }
    }
}
