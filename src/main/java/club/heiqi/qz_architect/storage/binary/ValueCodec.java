package club.heiqi.qz_architect.storage.binary;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import club.heiqi.qz_architect.core.content.SemanticValue;

/** 类型标签沿用 Type 的固定声明顺序，限额作用于单个片段。 */
public final class ValueCodec {

    public static final int MAX_BYTES = 16 * 1024 * 1024;
    private static final int MAX_DEPTH = 64;
    private static final SemanticValue.Type[] TYPES = SemanticValue.Type.values();

    private ValueCodec() {}

    public static void writeText(DataOutput out, String text) throws IOException {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_BYTES) throw new IOException("文本超过片段限额");
        out.writeInt(bytes.length);
        out.write(bytes);
    }

    public static String readText(DataInput in) throws IOException {
        byte[] bytes = new byte[length(in.readInt())];
        in.readFully(bytes);
        try {
            return StandardCharsets.UTF_8.newDecoder()
                .decode(ByteBuffer.wrap(bytes))
                .toString();
        } catch (CharacterCodingException e) {
            throw new IOException("非法 UTF-8", e);
        }
    }

    /** 来源分类只比较声明的 UTF-8 文本，输入正文始终由固定小缓冲消费。 */
    static boolean textEquals(DataInput in, String expected) throws IOException {
        int length = length(in.readInt());
        byte[] wanted = expected.getBytes(StandardCharsets.UTF_8);
        if (length != wanted.length) return false;
        byte[] buffer = new byte[Math.min(8192, length)];
        for (int offset = 0; offset < length;) {
            int count = Math.min(buffer.length, length - offset);
            in.readFully(buffer, 0, count);
            for (int i = 0; i < count; i++)
                if (buffer[i] != wanted[offset + i]) return false;
            offset += count;
        }
        return true;
    }

    private static int length(int value) throws IOException {
        if (value < 0 || value > MAX_BYTES) throw new IOException("非法值长度：" + value);
        return value;
    }

    public static void write(DataOutput out, SemanticValue value) throws IOException {
        write(out, value, 0);
    }

    private static void write(DataOutput out, SemanticValue value, int depth) throws IOException {
        if (depth > MAX_DEPTH) throw new IOException("语义嵌套过深");
        out.writeByte(value.type.ordinal());
        switch (value.type) {
            case NULL:
                break;
            case BOOLEAN:
                out.writeBoolean(value.bits() != 0);
                break;
            case BYTE:
                out.writeByte((byte) value.bits());
                break;
            case SHORT:
                out.writeShort((short) value.bits());
                break;
            case INT:
            case FLOAT:
                out.writeInt((int) value.bits());
                break;
            case LONG:
            case DOUBLE:
                out.writeLong(value.bits());
                break;
            case TEXT:
                writeText(out, value.text());
                break;
            case BYTES:
                byte[] bytes = value.bytes();
                out.writeInt(length(bytes.length));
                out.write(bytes);
                break;
            case LIST:
                out.writeInt(
                    length(
                        value.list()
                            .size()));
                for (SemanticValue item : value.list()) write(out, item, depth + 1);
                break;
            case PROPERTIES:
                out.writeInt(
                    length(
                        value.propertyValues()
                            .size()));
                for (Map.Entry<String, SemanticValue> property : value.propertyValues()
                    .entrySet()) {
                    writeText(out, property.getKey());
                    write(out, property.getValue(), depth + 1);
                }
                break;
            default:
                throw new IOException("未知值类型");
        }
    }

    /**
     * 与SemanticValue.memoryBytes逐类型同口径；只保留计数，不创建值树或按输入长度分配数组。
     * 文本以字节数保守计费。短文本和有序短键可完成等价校验，其余输入仍由正文读取验证。
     */
    public static final class MemorySize {

        public long retainedBytes, temporaryBytes;
        private boolean fullyValidated;
        long x, y, z;
        private int positionAxes;

        boolean hasPosition() { return fullyValidated && positionAxes == 7; }

        private void coordinate(String name, long value) {
            if (name == null) return;
            if ("x".equals(name)) {
                x = value;
                positionAxes |= 1;
            } else if ("y".equals(name)) {
                y = value;
                positionAxes |= 2;
            } else if ("z".equals(name)) {
                z = value;
                positionAxes |= 4;
            }
        }

        private String text(DataInput in, long overhead) throws IOException {
            TextScan scan = fullyValidated ? scanText(in, 256, true) : null;
            int bytes = scan == null ? skipText(in) : scan.bytes;
            retainedBytes = Math.addExact(retainedBytes, overhead + 2L * bytes);
            temporaryBytes = Math.addExact(temporaryBytes, 3L * bytes);
            if (scan == null) return null;
            if (scan.text == null) fullyValidated = false;
            return scan.text;
        }

        private void properties(DataInput in, int depth) throws IOException {
            int count = length(in.readInt());
            retainedBytes = Math.addExact(retainedBytes, 96);
            // 临时属性对象和复制数组；最终的键与映射节点计入保留量。
            temporaryBytes = Math.addExact(temporaryBytes, 64L + 64L * count);
            String previous = null;
            for (int i = 0; i < count; i++) {
                String name = text(in, 128L);
                // 一层只保留前一个键；乱序或重复键回退到正式解码。
                if (name != null && previous != null && previous.compareTo(name) >= 0) fullyValidated = false;
                previous = name;
                scanMemory(in, depth + 1, this, depth == 0 ? name : null);
            }
        }
    }

    /** 有界扫描文本头；超过保留上限时只计长度，正文准入仍由调用方声明。 */
    public static final class TextScan {

        public final int bytes;
        public final String text;

        private TextScan(int bytes, String text) {
            this.bytes = bytes;
            this.text = text;
        }
    }

    public static TextScan scanText(DataInput in, int maximumBytes) throws IOException {
        return scanText(in, maximumBytes, false);
    }

    private static TextScan scanText(DataInput in, int maximumBytes, boolean deferInvalidText) throws IOException {
        if (maximumBytes < 0) throw new IllegalArgumentException("文本扫描上限不能为负");
        int count = length(in.readInt());
        if (count > maximumBytes) {
            skip(in, count);
            return new TextScan(count, null);
        }
        byte[] bytes = new byte[count];
        in.readFully(bytes);
        try {
            return new TextScan(count, StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString());
        } catch (CharacterCodingException error) {
            if (deferInvalidText) return new TextScan(count, null);
            throw new IOException("非法 UTF-8", error);
        }
    }

    public static int skipText(DataInput in) throws IOException {
        int bytes = length(in.readInt());
        skip(in, bytes);
        return bytes;
    }

    private static void skip(DataInput in, int bytes) throws IOException {
        while (bytes > 0) {
            int n = in.skipBytes(bytes);
            if (n <= 0) {
                in.readByte();
                n = 1;
            }
            bytes -= n;
        }
    }

    public static MemorySize scanMemory(DataInput in) throws IOException {
        return scanMemory(in, false);
    }

    /** 仅为有机会复用验证的附件扫描短文本；一旦需正文复核，余下字段恢复只计费。 */
    static MemorySize scanMemory(DataInput in, boolean validate) throws IOException {
        MemorySize size = new MemorySize();
        size.fullyValidated = validate;
        scanMemory(in, 0, size, null);
        return size;
    }

    private static void scanMemory(DataInput in, int depth, MemorySize size, String field) throws IOException {
        if (depth > MAX_DEPTH) throw new IOException("语义嵌套过深");
        int tag = in.readUnsignedByte();
        if (tag >= TYPES.length) throw new IOException("未知值标签：" + tag);
        size.retainedBytes = Math.addExact(size.retainedBytes, 80);
        switch (TYPES[tag]) {
            case NULL:
                break;
            case BOOLEAN:
                int flag = in.readUnsignedByte();
                if (flag > 1) throw new IOException("非法布尔值");
                break;
            case BYTE:
                in.readByte();
                break;
            case SHORT:
                in.readShort();
                break;
            case INT:
            case FLOAT:
                in.readInt();
                break;
            case LONG:
                size.coordinate(field, in.readLong());
                break;
            case DOUBLE:
                in.readLong();
                break;
            case TEXT:
                size.text(in, 48L);
                break;
            case BYTES: {
                int bytes = length(in.readInt());
                skip(in, bytes);
                size.retainedBytes = Math.addExact(size.retainedBytes, 32L + bytes);
                size.temporaryBytes = Math.addExact(size.temporaryBytes, bytes);
                break;
            }
            case LIST: {
                int count = length(in.readInt());
                size.retainedBytes = Math.addExact(size.retainedBytes, 48L + 8L * count);
                // 读取时的增长数组和容器，与最终不可变列表的复制数组分别预留。
                size.temporaryBytes = Math.addExact(size.temporaryBytes, 64L + 16L * count);
                for (int i = 0; i < count; i++) scanMemory(in, depth + 1, size, null);
                break;
            }
            case PROPERTIES:
                size.properties(in, depth);
                break;
            default:
                throw new IOException("未知值类型");
        }
    }

    public static SemanticValue read(DataInput in) throws IOException {
        return read(in, 0);
    }

    private static SemanticValue read(DataInput in, int depth) throws IOException {
        if (depth > MAX_DEPTH) throw new IOException("语义嵌套过深");
        int tag = in.readUnsignedByte();
        if (tag >= TYPES.length) throw new IOException("未知值标签：" + tag);
        switch (TYPES[tag]) {
            case NULL:
                return SemanticValue.nullValue();
            case BOOLEAN:
                int flag = in.readUnsignedByte();
                if (flag > 1) throw new IOException("非法布尔值");
                return SemanticValue.bool(flag == 1);
            case BYTE:
                return SemanticValue.byteValue(in.readByte());
            case SHORT:
                return SemanticValue.shortValue(in.readShort());
            case INT:
                return SemanticValue.intValue(in.readInt());
            case LONG:
                return SemanticValue.longValue(in.readLong());
            case FLOAT:
                return SemanticValue.floatBits(in.readInt());
            case DOUBLE:
                return SemanticValue.doubleBits(in.readLong());
            case TEXT:
                return SemanticValue.text(readText(in));
            case BYTES:
                byte[] bytes = new byte[length(in.readInt())];
                in.readFully(bytes);
                return SemanticValue.bytes(bytes);
            case LIST:
                int count = length(in.readInt());
                List<SemanticValue> list = new ArrayList<>();
                for (int i = 0; i < count; i++) list.add(read(in, depth + 1));
                return SemanticValue.list(list);
            case PROPERTIES:
                int size = length(in.readInt());
                List<SemanticValue.Property> properties = new ArrayList<>();
                for (int i = 0; i < size; i++)
                    properties.add(SemanticValue.property(readText(in), read(in, depth + 1)));
                try {
                    return SemanticValue.properties(properties.toArray(new SemanticValue.Property[0]));
                } catch (IllegalArgumentException e) {
                    throw new IOException("重复属性", e);
                }
            default:
                throw new IOException("未知值类型");
        }
    }
}
