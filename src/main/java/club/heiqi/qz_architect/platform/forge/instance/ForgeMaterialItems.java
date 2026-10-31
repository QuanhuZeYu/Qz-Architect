package club.heiqi.qz_architect.platform.forge.instance;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Map;
import java.util.TreeMap;

import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;

import club.heiqi.qz_architect.platform.forge.content.NbtSnapshot;

/**
 * 平台以注册名、damage 和完整标签确定物品身份，数量单独结算。
 * 标准 NBT 的 compound 写入顺序可变，生成物品键前先按命名项排序。
 * 规范化保留列表顺序、类型、数值位模式与数组内容，输出为 NbtSnapshot 可读取的标准根 compound。
 * 无标签与空标签分别保留。
 */
public final class ForgeMaterialItems {

    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private ForgeMaterialItems() {}

    public static byte[] tag(ItemStack stack) throws IOException {
        if (stack == null) throw new IllegalArgumentException("物品栈为空");
        return stack.getTagCompound() == null ? null : canonicalTag(NbtSnapshot.encode(stack.getTagCompound()));
    }

    public static String key(String identity, int damage, byte[] tag) {
        if (identity == null || identity.isEmpty()) throw new IllegalArgumentException("物品身份为空");
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            DataOutputStream out = new DataOutputStream(new DigestOutputStream(new java.io.OutputStream() {

                @Override
                public void write(int value) {}

                @Override
                public void write(byte[] bytes, int offset, int length) {}
            }, digest));
            byte[] name = identity.getBytes(StandardCharsets.UTF_8);
            out.writeInt(name.length);
            out.write(name);
            out.writeInt(damage);
            out.writeBoolean(tag != null);
            if (tag != null) {
                out.writeInt(tag.length);
                out.write(tag);
            }
            out.flush();
            byte[] hash = digest.digest();
            char[] text = new char[hash.length * 2];
            for (int i = 0; i < hash.length; i++) {
                int value = hash[i] & 255;
                text[i * 2] = HEX[value >>> 4];
                text[i * 2 + 1] = HEX[value & 15];
            }
            return new String(text);
        } catch (IOException | NoSuchAlgorithmException failure) {
            throw new IllegalStateException("物品身份计算失败", failure);
        }
    }

    public static ItemStack stack(String identity, int damage, byte[] tag, int amount) throws IOException {
        Object registered = Item.itemRegistry.getObject(identity);
        if (!(registered instanceof Item) || !identity.equals(Item.itemRegistry.getNameForObject(registered)))
            throw new IOException("物品注册身份当前不可用：" + identity);
        if (amount <= 0) throw new IllegalArgumentException("物品数量须为正整数");
        ItemStack stack = new ItemStack((Item) registered, amount, damage);
        // 原版构造器会将负 damage 改为 0；精确恢复失败时报告原因并保留库存。
        if (stack.getItemDamage() != damage) throw new IOException("当前物品无法精确恢复damage：" + identity);
        if (tag != null) stack.setTagCompound(NbtSnapshot.decode(tag));
        if (amount > stack.getMaxStackSize()) throw new IllegalArgumentException("数量超过当前物品栈上限");
        return stack;
    }

    public static boolean matches(ItemStack stack, String identity, int damage, byte[] tag) throws IOException {
        return stack != null && stack.getItem() != null
            && identity.equals(Item.itemRegistry.getNameForObject(stack.getItem()))
            && stack.getItemDamage() == damage
            && Arrays.equals(tag, tag(stack));
    }

    /** 输入采用宿主取得的独立 NBT 快照，库存生成权归服务器宿主。 */
    public static byte[] canonicalTag(byte[] encoded) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(encoded));
        if (in.readUnsignedByte() != 10) throw new IOException("物品标签必须为根compound");
        in.readUTF();
        byte[] payload = payload(in, 10, 0);
        if (in.available() != 0) throw new IOException("物品标签含尾随字节");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeByte(10);
        out.writeUTF("");
        out.write(payload);
        return bytes.toByteArray();
    }

    private static byte[] payload(DataInputStream in, int type, int depth) throws IOException {
        // 嵌套深度沿用平台 NBT 边界；未知标签类型以解释失败报告。
        if (depth > 512) throw new IOException("物品标签嵌套过深");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        switch (type) {
            case 1:
                out.writeByte(in.readByte());
                break;
            case 2:
                out.writeShort(in.readShort());
                break;
            case 3:
            case 5:
                out.writeInt(in.readInt());
                break;
            case 4:
            case 6:
                out.writeLong(in.readLong());
                break;
            case 7: {
                int length = length(in, 1);
                out.writeInt(length);
                copy(in, out, length);
                break;
            }
            case 8:
                out.writeUTF(in.readUTF());
                break;
            case 9: {
                int element = in.readUnsignedByte(), count = in.readInt();
                if (count < 0 || element > 11 || (element == 0 && count != 0) || count > in.available())
                    throw new IOException("物品标签列表无效");
                out.writeByte(element);
                out.writeInt(count);
                for (int i = 0; i < count; i++) out.write(payload(in, element, depth + 1));
                break;
            }
            case 10: {
                Map<String, byte[]> children = new TreeMap<>();
                int child;
                while ((child = in.readUnsignedByte()) != 0) {
                    String name = in.readUTF();
                    byte[] value = payload(in, child, depth + 1);
                    ByteArrayOutputStream named = new ByteArrayOutputStream();
                    DataOutputStream item = new DataOutputStream(named);
                    item.writeByte(child);
                    item.writeUTF(name);
                    item.write(value);
                    if (children.put(name, named.toByteArray()) != null) throw new IOException("物品标签compound含重复键");
                }
                for (byte[] value : children.values()) out.write(value);
                out.writeByte(0);
                break;
            }
            case 11: {
                int length = length(in, 4);
                out.writeInt(length);
                copy(in, out, length * 4);
                break;
            }
            default:
                throw new IOException("物品标签类型无法解释：" + type);
        }
        return bytes.toByteArray();
    }

    private static int length(DataInputStream in, int width) throws IOException {
        int length = in.readInt();
        if (length < 0 || length > in.available() / width) throw new IOException("物品标签数组长度无效");
        return length;
    }

    private static void copy(DataInputStream in, DataOutputStream out, int length) throws IOException {
        byte[] bytes = new byte[length];
        in.readFully(bytes);
        out.write(bytes);
    }
}
