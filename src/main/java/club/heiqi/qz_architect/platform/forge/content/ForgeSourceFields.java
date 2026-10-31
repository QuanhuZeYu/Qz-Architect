package club.heiqi.qz_architect.platform.forge.content;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

import club.heiqi.qz_architect.core.content.SemanticValue;

/**
 * 按字节游标扫描未压缩 NBT 根 compound，按白名单提取外观字段，未知内容经校验后跳过。
 * 声明长度先与真实剩余输入比较，容器嵌套有界；read 保留文本最多 64 字符，所有文本均校验 modified UTF。
 * 解析与分配以实际输入和字段白名单为界，平台状态由调用方解释；错误输入带偏移抛出 IOException。
 */
public final class ForgeSourceFields {

    private static final int MAX_DEPTH = 64;
    private static final int MAX_TEXT = 64;
    private static final int[] MIN_PAYLOAD = { 0, 1, 2, 4, 8, 4, 8, 4, 2, 5, 1, 4 };
    private final byte[] input;
    private int position;

    private ForgeSourceFields(byte[] input) {
        this.input = input;
    }

    public static SemanticValue read(byte[] input, String expected, String[] bytes, String[] ints, String[] floats)
        throws IOException {
        ForgeSourceFields reader = new ForgeSourceFields(input);
        if (reader.u8() != 10) throw reader.invalid("外观 NBT 根标签不是 compound");
        reader.utf(false);
        Map<String, SemanticValue> fields = new LinkedHashMap<>();
        while (true) {
            int type = reader.u8();
            if (type == 0) break;
            reader.type(type);
            String key = reader.utf(true);
            boolean id = "id".equals(key), byteField = contains(bytes, key), intField = contains(ints, key),
                floatField = contains(floats, key);
            // 同名后项覆盖前项；后项类型错误时移除前项标量，与 NBT compound 语义一致。
            if (id || byteField || intField || floatField) fields.remove(key);
            if (id && type == 8) {
                String value = reader.utf(true);
                if (value != null) fields.put(key, SemanticValue.text(value));
            } else if (byteField && type == 1) fields.put(key, SemanticValue.byteValue((byte) reader.u8()));
            else if (intField && type == 3) fields.put(key, SemanticValue.intValue(reader.i32()));
            else if (floatField && type == 5) fields.put(key, SemanticValue.floatBits(reader.i32()));
            else reader.skip(type, 1);
        }
        if (reader.position != input.length) throw reader.invalid("外观 NBT 根 compound 有尾随字节");
        SemanticValue id = fields.get("id");
        if (id == null || !expected.equals(id.text())) return null;
        SemanticValue.Property[] output = new SemanticValue.Property[fields.size()];
        int cursor = 0;
        for (Map.Entry<String, SemanticValue> field : fields.entrySet())
            output[cursor++] = SemanticValue.property(field.getKey(), field.getValue());
        return SemanticValue.properties(output);
    }

    /** 保留明确外观字段的独立 NBT；所有声明长度先按真实输入校验，容器只递归允许的子字段。 */
    public static byte[] select(byte[] input, String[] names) throws IOException {
        return select(input, names, false);
    }

    /** 共同安装只提取有限标量，文本限于 read 同一上限；外观字段沿用原有完整文本能力。 */
    public static byte[] selectScalars(byte[] input, String[] names) throws IOException {
        return select(input, names, true);
    }

    private static byte[] select(byte[] input, String[] names, boolean boundedText) throws IOException {
        ForgeSourceFields reader = new ForgeSourceFields(input);
        if (reader.u8() != 10) throw reader.invalid("外观 NBT 根标签不是 compound");
        reader.utf(false);
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        java.io.DataOutputStream output = new java.io.DataOutputStream(bytes);
        output.writeByte(10);
        output.writeUTF("");
        reader.selectCompound(output, names, 0, boundedText);
        if (reader.position != input.length) throw reader.invalid("外观 NBT 根 compound 有尾随字节");
        return bytes.toByteArray();
    }

    private void selectCompound(java.io.DataOutputStream output, String[] names, int depth, boolean boundedText)
        throws IOException {
        if (depth > MAX_DEPTH) throw invalid("外观 NBT 嵌套深度超过上限");
        while (true) {
            int start = position, child = u8();
            if (child == 0) {
                output.writeByte(0);
                return;
            }
            type(child);
            String name = utf(true);
            boolean retain = name != null && contains(names, name);
            if (retain && child == 10) {
                output.writeByte(child);
                output.writeUTF(name);
                selectCompound(output, names, depth + 1, boundedText);
            } else if (retain && child == 8 && boundedText) {
                String text = utf(true);
                if (text != null) {
                    output.writeByte(8);
                    output.writeUTF(name);
                    output.writeUTF(text);
                } else {
                    output.writeByte(1);
                    output.writeUTF(name + "__unavailable");
                    output.writeByte(1);
                }
            } else {
                skip(child, depth + 1);
                // 输出限于白名单数值、文本与过滤后的 compound；数组和列表经校验后由游标跳过。
                if (retain && child <= 8 && child != 7) output.write(input, start, position - start);
            }
        }
    }

    private static boolean contains(String[] names, String key) {
        for (String name : names) if (name.equals(key)) return true;
        return false;
    }

    private IOException invalid(String reason) {
        return new IOException(reason + "（输入偏移 " + position + "）");
    }

    private void require(long count) throws IOException {
        if (count < 0 || count > (long) input.length - position) throw invalid("外观 NBT 长度超过实际剩余输入");
    }

    private int u8() throws IOException {
        require(1);
        return input[position++] & 255;
    }

    private int u16() throws IOException {
        return (u8() << 8) | u8();
    }

    private int i32() throws IOException {
        return (u8() << 24) | (u8() << 16) | (u8() << 8) | u8();
    }

    private int length() throws IOException {
        int count = i32();
        if (count < 0) throw invalid("外观 NBT 长度为负数");
        return count;
    }

    private void advance(long count) throws IOException {
        require(count);
        position += (int) count;
    }

    private void type(int type) throws IOException {
        if (type < 1 || type > 11) throw invalid("外观 NBT 标签类型不属于 1.7.10 的 0..11");
    }

    /** 按 DataInput modified UTF 逐字符校验，有界累积保留文本，超限返回空。 */
    private String utf(boolean retain) throws IOException {
        int count = u16();
        require(count);
        int end = position + count;
        StringBuilder text = retain ? new StringBuilder() : null;
        boolean overflow = false;
        while (position < end) {
            int first = input[position++] & 255;
            int value;
            if (first < 128) value = first;
            else if ((first & 224) == 192) {
                if (end - position < 1) throw invalid("外观 NBT modified UTF 双字节字符被截断");
                int next = input[position++] & 255;
                if ((next & 192) != 128) throw invalid("外观 NBT modified UTF 后续字节无效");
                value = ((first & 31) << 6) | (next & 63);
            } else if ((first & 240) == 224) {
                if (end - position < 2) throw invalid("外观 NBT modified UTF 三字节字符被截断");
                int second = input[position++] & 255, third = input[position++] & 255;
                if ((second & 192) != 128 || (third & 192) != 128) throw invalid("外观 NBT modified UTF 后续字节无效");
                value = ((first & 15) << 12) | ((second & 63) << 6) | (third & 63);
            } else throw invalid("外观 NBT modified UTF 首字节无效");
            if (retain && !overflow) {
                if (text.length() < MAX_TEXT) text.append((char) value);
                else overflow = true;
            }
        }
        return retain && !overflow ? text.toString() : null;
    }

    private void skip(int type, int depth) throws IOException {
        if (depth > MAX_DEPTH) throw invalid("外观 NBT 嵌套深度超过上限");
        type(type);
        switch (type) {
            case 1:
                advance(1);
                return;
            case 2:
                advance(2);
                return;
            case 3:
            case 5:
                advance(4);
                return;
            case 4:
            case 6:
                advance(8);
                return;
            case 7:
                advance(length());
                return;
            case 8:
                utf(false);
                return;
            case 9: {
                int child = u8(), count = length();
                if (child == 0) {
                    if (count != 0) throw invalid("外观 NBT 非空 list 不能使用 END 元素类型");
                    return;
                }
                type(child);
                require((long) count * MIN_PAYLOAD[child]);
                // 固定宽度数值序列整段跳过，变长容器沿字节游标逐项校验。
                if (child >= 1 && child <= 6) {
                    advance((long) count * MIN_PAYLOAD[child]);
                    return;
                }
                for (int i = 0; i < count; i++) skip(child, depth + 1);
                return;
            }
            case 10:
                while (true) {
                    int child = u8();
                    if (child == 0) return;
                    type(child);
                    utf(false);
                    skip(child, depth + 1);
                }
            case 11:
                advance((long) length() * 4);
                return;
            default:
                throw invalid("外观 NBT 不支持的标签类型");
        }
    }
}
