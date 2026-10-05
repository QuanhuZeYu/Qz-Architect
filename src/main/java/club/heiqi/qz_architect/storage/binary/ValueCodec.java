package club.heiqi.qz_architect.storage.binary;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import club.heiqi.qz_architect.core.content.SemanticValue;

/** 首版类型标签等于 Type 的固定声明顺序；不提供旧格式迁移。限额作用于单个片段。 */
public final class ValueCodec {
    public static final int MAX_BYTES = 16 * 1024 * 1024;
    private static final int MAX_DEPTH = 64;
    private ValueCodec() {}
    public static void writeText(DataOutput out, String text) throws IOException {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_BYTES) throw new IOException("文本超过片段限额");
        out.writeInt(bytes.length); out.write(bytes);
    }
    public static String readText(DataInput in) throws IOException {
        byte[] bytes = new byte[length(in.readInt())]; in.readFully(bytes);
        try { return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString(); }
        catch (CharacterCodingException e) { throw new IOException("非法 UTF-8", e); }
    }
    private static int length(int value) throws IOException {
        if (value < 0 || value > MAX_BYTES) throw new IOException("非法值长度：" + value);
        return value;
    }
    public static void write(DataOutput out, SemanticValue value) throws IOException { write(out, value, 0); }
    private static void write(DataOutput out, SemanticValue value, int depth) throws IOException {
        if (depth > MAX_DEPTH) throw new IOException("语义嵌套过深");
        out.writeByte(value.type.ordinal());
        switch (value.type) {
            case NULL: break;
            case BOOLEAN: out.writeBoolean(value.bits() != 0); break;
            case BYTE: out.writeByte((byte) value.bits()); break;
            case SHORT: out.writeShort((short) value.bits()); break;
            case INT: case FLOAT: out.writeInt((int) value.bits()); break;
            case LONG: case DOUBLE: out.writeLong(value.bits()); break;
            case TEXT: writeText(out, value.text()); break;
            case BYTES:
                byte[] bytes = value.bytes(); out.writeInt(length(bytes.length)); out.write(bytes); break;
            case LIST:
                out.writeInt(length(value.list().size()));
                for (SemanticValue item : value.list()) write(out, item, depth + 1);
                break;
            case PROPERTIES:
                out.writeInt(length(value.propertyValues().size()));
                for (Map.Entry<String, SemanticValue> property : value.propertyValues().entrySet()) {
                    writeText(out, property.getKey()); write(out, property.getValue(), depth + 1);
                }
                break;
            default: throw new IOException("未知值类型");
        }
    }
    public static SemanticValue read(DataInput in) throws IOException { return read(in, 0); }
    private static SemanticValue read(DataInput in, int depth) throws IOException {
        if (depth > MAX_DEPTH) throw new IOException("语义嵌套过深");
        int tag = in.readUnsignedByte();
        if (tag >= SemanticValue.Type.values().length) throw new IOException("未知值标签：" + tag);
        switch (SemanticValue.Type.values()[tag]) {
            case NULL: return SemanticValue.nullValue();
            case BOOLEAN:
                int flag = in.readUnsignedByte();
                if (flag > 1) throw new IOException("非法布尔值");
                return SemanticValue.bool(flag == 1);
            case BYTE: return SemanticValue.byteValue(in.readByte());
            case SHORT: return SemanticValue.shortValue(in.readShort());
            case INT: return SemanticValue.intValue(in.readInt());
            case LONG: return SemanticValue.longValue(in.readLong());
            case FLOAT: return SemanticValue.floatBits(in.readInt());
            case DOUBLE: return SemanticValue.doubleBits(in.readLong());
            case TEXT: return SemanticValue.text(readText(in));
            case BYTES:
                byte[] bytes = new byte[length(in.readInt())]; in.readFully(bytes); return SemanticValue.bytes(bytes);
            case LIST:
                int count = length(in.readInt()); List<SemanticValue> list = new ArrayList<>();
                for (int i = 0; i < count; i++) list.add(read(in, depth + 1));
                return SemanticValue.list(list);
            case PROPERTIES:
                int size = length(in.readInt()); List<SemanticValue.Property> properties = new ArrayList<>();
                for (int i = 0; i < size; i++) properties.add(SemanticValue.property(readText(in), read(in, depth + 1)));
                try { return SemanticValue.properties(properties.toArray(new SemanticValue.Property[0])); }
                catch (IllegalArgumentException e) { throw new IOException("重复属性", e); }
            default: throw new IOException("未知值类型");
        }
    }
}
