package club.heiqi.qz_architect.platform.forge.content;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Map;
import java.util.TreeMap;

import net.minecraft.nbt.NBTBase;
import net.minecraft.nbt.NBTTagByte;
import net.minecraft.nbt.NBTTagByteArray;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagDouble;
import net.minecraft.nbt.NBTTagFloat;
import net.minecraft.nbt.NBTTagInt;
import net.minecraft.nbt.NBTTagIntArray;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.nbt.NBTTagLong;
import net.minecraft.nbt.NBTTagShort;
import net.minecraft.nbt.NBTTagString;

import club.heiqi.qz_architect.core.content.SemanticFields;
import club.heiqi.qz_architect.core.content.SemanticValue;

/** 来源属性在输入边界转为正式值树；源字节独立保留，不再承担属性的读取权威。 */
public final class ForgeSemanticNbt {

    private static final java.lang.reflect.Field TAGS = cpw.mods.fml.relauncher.ReflectionHelper
        .findField(NBTTagList.class, "tagList", "field_74747_a");

    private ForgeSemanticNbt() {}

    @SuppressWarnings("unchecked")
    private static java.util.List<NBTBase> values(NBTTagList list) throws IOException {
        try {
            return (java.util.List<NBTBase>) TAGS.get(list);
        } catch (IllegalAccessException error) {
            throw new IOException("读取NBT列表成员失败", error);
        }
    }

    /** 在构造属性树前仅扫描真实字节，按同一SemanticValue内存口径准入。 */
    public static long projectedBytes(byte[] bytes) throws IOException {
        Size reader = new Size(bytes);
        int type = reader.input.readUnsignedByte();
        reader.input.readUTF();
        if (type != 10) throw new IOException("来源根属性不是compound");
        long size = reader.value(type, 0);
        if (reader.input.available() != 0) throw new IOException("来源属性有尾随字节");
        return Math.addExact(size, reader.duplicated);
    }

    private static final class Size {

        final java.io.DataInputStream input;
        long duplicated;

        Size(byte[] bytes) {
            input = new java.io.DataInputStream(new java.io.ByteArrayInputStream(bytes));
        }

        void skip(int count) throws IOException {
            if (count < 0 || count > input.available()) throw new IOException("来源属性声明长度超过真实输入");
            input.skipBytes(count);
        }

        long value(int type, int depth) throws IOException {
            if (depth > 64) throw new IOException("来源属性深度超过语义工作集额度");
            switch (type) {
                case 1:
                    skip(1);
                    return 80;
                case 2:
                    skip(2);
                    return 80;
                case 3:
                case 5:
                    skip(4);
                    return 80;
                case 4:
                case 6:
                    skip(8);
                    return 80;
                case 7: {
                    int count = input.readInt();
                    skip(count);
                    return 112L + count;
                }
                case 8:
                    return Math.addExact(
                        128L,
                        input.readUTF()
                            .length() * 2L);
                case 9: {
                    int element = input.readUnsignedByte(), count = input.readInt();
                    if (count < 0 || count > input.available()
                        || element < 0
                        || element > 11
                        || element == 0 && count != 0) throw new IOException("来源列表声明非法");
                    long result = Math.addExact(962L, Math.multiplyExact(count, 8L));
                    for (int i = 0; i < count; i++) result = Math.addExact(result, value(element, depth + 1));
                    return result;
                }
                case 10: {
                    long result = 176;
                    boolean escaped = false;
                    for (;;) {
                        int child = input.readUnsignedByte();
                        if (child == 0) break;
                        String key = input.readUTF();
                        escaped |= key.equals("qz:nbt_kind");
                        long memory = value(child, depth + 1);
                        if (key.equals("copiedTileEntity") || key.equals("multiBlock") || key.equals("Directions"))
                            duplicated = Math.addExact(duplicated, memory);
                        result = Math.addExact(result, Math.addExact(128L + key.length() * 2L, memory));
                    }
                    return escaped ? Math.addExact(610L, result) : result;
                }
                case 11: {
                    int count = input.readInt();
                    if (count < 0 || count > input.available() / 4) throw new IOException("来源整数数组声明非法");
                    skip(Math.multiplyExact(count, 4));
                    return Math.addExact(740L, Math.multiplyExact(count, 88L));
                }
                default:
                    throw new IOException("未知来源属性类型：" + type);
            }
        }
    }

    public static SemanticValue project(NBTBase tag) throws IOException {
        return project(tag, 0);
    }

    private static SemanticValue project(NBTBase tag, int depth) throws IOException {
        if (depth > 64) throw new IOException("来源属性深度超过语义工作集额度");
        switch (tag.getId()) {
            case 1:
                return SemanticValue.byteValue(((NBTTagByte) tag).func_150290_f());
            case 2:
                return SemanticValue.shortValue(((NBTTagShort) tag).func_150289_e());
            case 3:
                return SemanticValue.intValue(((NBTTagInt) tag).func_150287_d());
            case 4:
                return SemanticValue.longValue(((NBTTagLong) tag).func_150291_c());
            case 5:
                return SemanticValue.floatBits(Float.floatToRawIntBits(((NBTTagFloat) tag).func_150288_h()));
            case 6:
                return SemanticValue.doubleBits(Double.doubleToRawLongBits(((NBTTagDouble) tag).func_150286_g()));
            case 7:
                return SemanticValue.bytes(((NBTTagByteArray) tag).func_150292_c());
            case 8:
                return SemanticValue.text(((NBTTagString) tag).func_150285_a_());
            case 9: {
                NBTTagList list = (NBTTagList) tag;
                java.util.List<SemanticValue> values = new ArrayList<>();
                for (NBTBase child : values(list)) values.add(project(child, depth + 1));
                return SemanticValue.properties(
                    SemanticValue.property("qz:nbt_kind", SemanticValue.text("list")),
                    SemanticValue.property("element_type", SemanticValue.intValue(list.func_150303_d())),
                    SemanticValue.property("values", SemanticValue.list(values)));
            }
            case 10: {
                NBTTagCompound compound = (NBTTagCompound) tag;
                Map<String, SemanticValue> fields = new TreeMap<>();
                for (Object key : compound.func_150296_c())
                    fields.put((String) key, project(compound.getTag((String) key), depth + 1));
                SemanticValue value = SemanticFields.value(fields);
                return fields.containsKey("qz:nbt_kind") ? SemanticValue.properties(
                    SemanticValue.property("qz:nbt_kind", SemanticValue.text("compound")),
                    SemanticValue.property("fields", value)) : value;
            }
            case 11: {
                java.util.List<SemanticValue> values = new ArrayList<>();
                for (int value : ((NBTTagIntArray) tag).func_150302_c()) values.add(SemanticValue.intValue(value));
                return SemanticValue.properties(
                    SemanticValue.property("qz:nbt_kind", SemanticValue.text("int_array")),
                    SemanticValue.property("values", SemanticValue.list(values)));
            }
            default:
                throw new IOException("不支持的来源属性类型：" + tag.getId());
        }
    }

    public static NBTTagCompound compound(SemanticValue value) throws IOException {
        NBTBase result = restore(value, 0);
        if (!(result instanceof NBTTagCompound)) throw new IOException("正式来源属性需要compound结构");
        return (NBTTagCompound) result;
    }

    private static NBTBase restore(SemanticValue value, int depth) throws IOException {
        if (depth > 64) throw new IOException("正式属性深度超过输入工作集额度");
        switch (value.type) {
            case BOOLEAN:
            case BYTE:
                return new NBTTagByte((byte) value.bits());
            case SHORT:
                return new NBTTagShort((short) value.bits());
            case INT:
                return new NBTTagInt((int) value.bits());
            case LONG:
                return new NBTTagLong(value.bits());
            case FLOAT:
                return new NBTTagFloat(Float.intBitsToFloat((int) value.bits()));
            case DOUBLE:
                return new NBTTagDouble(Double.longBitsToDouble(value.bits()));
            case TEXT:
                return new NBTTagString(value.text());
            case BYTES:
                return new NBTTagByteArray(value.bytes());
            case PROPERTIES: {
                String kind = SemanticFields.text(value, "qz:nbt_kind");
                SemanticValue list = SemanticFields.get(value, "values"),
                    type = SemanticFields.get(value, "element_type");
                if ("compound".equals(kind)) {
                    SemanticValue fields = SemanticFields.get(value, "fields");
                    if (fields == null || fields.type != SemanticValue.Type.PROPERTIES)
                        throw new IOException("正式compound包装缺少字段");
                    NBTTagCompound result = new NBTTagCompound();
                    for (Map.Entry<String, SemanticValue> entry : fields.propertyValues()
                        .entrySet()) result.setTag(entry.getKey(), restore(entry.getValue(), depth + 1));
                    return result;
                }
                if ("list".equals(kind) && value.propertyValues()
                    .size() == 3 && list != null && type != null) {
                    NBTTagList result = new NBTTagList();
                    for (SemanticValue child : list.list()) {
                        NBTBase tag = restore(child, depth + 1);
                        if (tag.getId() != type.bits()) throw new IOException("正式列表元素类型不一致");
                        result.appendTag(tag);
                    }
                    return result;
                }
                if ("int_array".equals(kind) && value.propertyValues()
                    .size() == 2 && list != null) {
                    int[] result = new int[list.list()
                        .size()];
                    for (int i = 0; i < result.length; i++) result[i] = (int) list.list()
                        .get(i)
                        .bits();
                    return new NBTTagIntArray(result);
                }
                if (kind != null) throw new IOException("未知正式来源容器类别：" + kind);
                NBTTagCompound result = new NBTTagCompound();
                for (Map.Entry<String, SemanticValue> entry : value.propertyValues()
                    .entrySet()) result.setTag(entry.getKey(), restore(entry.getValue(), depth + 1));
                return result;
            }
            default:
                throw new IOException("正式属性不能编码为来源字段：" + value.type);
        }
    }
}
