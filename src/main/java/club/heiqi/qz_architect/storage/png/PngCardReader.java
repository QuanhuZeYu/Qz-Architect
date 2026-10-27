package club.heiqi.qz_architect.storage.png;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.zip.CRC32;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.storage.binary.ValueCodec;

/** 完整 PNG 边界与 CRC 校验不解码封面；本体读取通过等长段映射。 */
public final class PngCardReader implements BodyByteSource {
    private final RandomAccessFile file;
    private final java.util.function.BooleanSupplier active;
    private BlueprintIdentity identity;
    private String name, world;
    private UUID owner;
    private long bodyLength, bodyOffset;
    private int blockSize;
    public PngCardReader(Path path) throws IOException { this(path,true); }
    public PngCardReader(Path path, java.util.function.BooleanSupplier active) throws IOException { this(path, true, active); }
    private PngCardReader(Path path,boolean full) throws IOException { this(path, full, () -> true); }
    private PngCardReader(Path path,boolean full,java.util.function.BooleanSupplier active) throws IOException {
        this.active = java.util.Objects.requireNonNull(active);
        file = new RandomAccessFile(path.toFile(), "r");
        try { scan(full); } catch (IOException | RuntimeException e) { try { file.close(); } catch (IOException close) { e.addSuppressed(close); } throw e; }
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
            CRC32 crc = new CRC32(); crc.update(typeBytes);
            byte[] metadata = type.equals("qzHd") || type.equals("IHDR") ? new byte[length] : null;
            if(!full&&metadata==null){file.seek(Math.addExact(file.getFilePointer(),length));file.readInt();continue;}
            int used = 0;
            while (used < length) {
                checkActive();
                int n = Math.min(buffer.length, length - used); file.readFully(buffer, 0, n); crc.update(buffer, 0, n);
                if (metadata != null) System.arraycopy(buffer, 0, metadata, used, n);
                used += n;
            }
            if (file.readInt() != (int) crc.getValue()) throw new IOException("PNG CRC 错误：" + type);
            if (type.equals("qzHd")) readHeader(metadata);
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
            long segment = offset / blockSize; int local = (int) (offset % blockSize);
            int n = Math.min(length, blockSize - local);
            file.seek(bodyOffset + segment * (blockSize + 12L) + 8 + local); file.readFully(target, start, n);
            offset += n; start += n; length -= n;
        }
    }
    @Override public void close() throws IOException { file.close(); }
    public static final class OrdinaryPngException extends IOException {
        public OrdinaryPngException() { super("普通 PNG：不含蓝图本体"); }
    }
}
