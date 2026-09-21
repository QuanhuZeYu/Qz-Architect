package club.heiqi.qz_architect.integration.minecraft;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Base64;
import java.util.Objects;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.blueprint.projection.MaterialKey;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTBase;
import net.minecraft.nbt.NBTTagCompound;

/**
 * 物品身份在 MC 侧与容器侧之间的映射：容器只存三个与平台无关的值（注册名 + 损害值 + NBT 指纹），
 * 这里负责把 {@link RequiredItemStack} 翻译成它。
 *
 * <p><b>为什么口径必须唯一</b>：容器是"玩家材料的托管账"。同一件东西在登记（填充）与查询（建造扣减）
 * 时必须落到同一个身份上，否则会出现"填进去了却扣不动"。取名、指纹、损害值三个口径都只在本类定义一次。</p>
 *
 * <p><b>指纹是 NBT 的二进制 Base64</b>（需求侧存 TE NBT；精确堆身份另加 {@code stack:} 前缀，见下）：
 * 与"相同内容 ⇒ 相同身份"等价且可无损反解。早先用过
 * {@code NBTTagCompound.toString()}，独立审查实测它<b>既非无损也非单射</b>——字节数组被写成
 * {@code [3 bytes]} 导致两份不同内容指纹相同、含引号的字符串反解抛异常、{@code [3 bytes]} 还能被反解成
 * 错误 NBT 而不报错。历史值一律视为"无法还原"（降级为无 NBT 物品并记 WARN），不做兼容。</p>
 *
 * <p><b>身份有两种语义，靠指纹前缀区分</b>：<b>需求侧身份</b>（{@link #keyOf(RequiredItemStack)}）用
 * TE NBT 指纹表示"我要一个装着这种内容的方块"，还原时写进 {@link RequiredItemStack#BLOCK_ENTITY_TAG}；
 * <b>精确堆身份</b>（{@link #keyOf(ItemStack)}）用 {@code stack:} 前缀 + 物品自身 NBT 的 Base64 表示
 * "就是这一件带 NBT 的物品"，还原时原样写回物品根标签。移除投影清扫容器时，玩家自己放进去的东西
 *（附魔 / 自定义名）是后者——托管语义之外，必须原样还回去，不能降级成无 NBT 的物品。</p>
 */
public final class MaterialIdentities {

    /**
     * 精确堆身份指纹的前缀：{@code stack:} + 物品自身 NBT 的二进制 Base64。
     *
     * <p><b>为什么要前缀</b>：容器条目的指纹有两种语义——需求侧身份（TE NBT，还原时写进
     * {@code BlockEntityTag}）与精确堆身份（物品自身 NBT，还原时原样写回物品根标签）。两者都是
     * "NBT 的二进制 Base64"，只看内容分不出来。Base64 字母表不含 {@code :}，因此 TE 指纹永远不会
     * 以本前缀开头，判据是单射的。</p>
     */
    static final String STACK_FINGERPRINT_PREFIX = "stack:";

    /** 指纹编解码：Base64 让 NBT 二进制能以文本形态进存档与协议。 */
    private static final Base64.Encoder FINGERPRINT_ENCODER = Base64.getEncoder();
    private static final Base64.Decoder FINGERPRINT_DECODER = Base64.getDecoder();

    private MaterialIdentities() {}

    /** 来源匹配沿用需求身份语义，直接比较实际物品，不依赖注册表反解。 */
    public static boolean matches(MaterialKey key, ItemStack stack) {
        if (stack == null || stack.stackSize <= 0 || !key.getName().equals(registryName(stack.getItem()))
            || key.getDamage() != stack.getItemDamage()) {
            return false;
        }
        String fingerprint = key.getNbtFingerprint();
        if (fingerprint == null) return true;
        boolean exact = fingerprint.startsWith(STACK_FINGERPRINT_PREFIX);
        NBTTagCompound expected = parseFingerprint(exact
            ? fingerprint.substring(STACK_FINGERPRINT_PREFIX.length()) : fingerprint);
        if (expected == null || !stack.hasTagCompound()) return false;
        return expected.equals(exact ? stack.getTagCompound()
            : stack.getTagCompound().getCompoundTag(RequiredItemStack.BLOCK_ENTITY_TAG));
    }

    /**
     * 需求 → 容器身份。
     *
     * <p>不带 NBT 的需求指纹为 null（"不按 NBT 匹配"），与 {@link RequiredItemStack} 的匹配语义一致。</p>
     *
     * @param requirement 需求条目
     * @return 容器身份
     */
    public static MaterialKey keyOf(RequiredItemStack requirement) {
        NBTTagCompound nbt = requirement.getTileEntityNbt();
        return new MaterialKey(
            registryName(requirement.getItem()),
            requirement.getDamage(),
            nbt == null ? null : fingerprintOf(nbt));
    }

    /**
     * 物品堆 → 容器身份（<b>精确堆身份</b>：完整编码物品自身 NBT，而不是当作 TE NBT）。
     *
     * <p><b>用途</b>：清扫容器时把玩家自己放进箱子的东西并进容器责任。它们带的是物品自身 NBT
     *（附魔 / 自定义名 / 任意标签），交付时要原样还原，因此不能塞进 {@code BlockEntityTag}。</p>
     *
     * <p><b>无 NBT 时指纹为 null</b>：此时"物品 + 损害值"已完整表达身份，与需求侧的无 NBT 条目同键
     * 也是正确的（两者还原出的堆完全相同）。</p>
     *
     * @param stack 物品堆（非 null；数量由调用方另行计入容器）
     * @return 容器身份
     */
    public static MaterialKey keyOf(ItemStack stack) {
        Objects.requireNonNull(stack, "stack");
        NBTTagCompound tag = stack.getTagCompound();
        return new MaterialKey(
            registryName(stack.getItem()),
            stack.getItemDamage(),
            tag == null ? null : STACK_FINGERPRINT_PREFIX + fingerprintOf(tag));
    }

    /**
     * 物品注册名（不是本地化名）：只用于容器记账与展示，客户端不据此判定。
     *
     * <p><b>为什么要兜底</b>：注册表在早期启动阶段或纯 JVM 用例里可能是<b>空表</b>（{@code Item.itemRegistry}
     * 指向 FML 的空注册表，物品尚未登记），或注册表对象本身不可用。这时回落到未本地化名——它同样是稳定
     * 标识；直接抛出会让"算一下需要什么材料"这种纯数据动作在极端环境下失败。</p>
     *
     * @param item 物品
     * @return 注册名；取不到时回落未本地化名
     */
    public static String registryName(Item item) {
        try {
            Object name = Item.itemRegistry.getNameForObject(item);
            if (name != null) {
                return name.toString();
            }
        } catch (RuntimeException | LinkageError failure) {
            QzArchitect.LOG.warn("Item registry is unavailable while identifying blueprint material;"
                + " falling back to the unlocalized name", failure);
        }
        return item.getUnlocalizedName();
    }

    /**
     * 容器身份 → 物品堆（移除投影时把剩余材料掉落返还用）。
     *
     * <p><b>两种指纹的还原位置不同</b>：<b>精确堆身份</b>（{@code stack:} 前缀，见 {@link #keyOf(ItemStack)}）
     * 的 NBT 属于物品自己，原样写回物品根标签（{@code setTagCompound}）；<b>需求侧身份</b>的 NBT 是
     * 方块实体数据，按既有约定写进 {@link RequiredItemStack#BLOCK_ENTITY_TAG}。</p>
     *
     * <p><b>精确堆指纹反解失败必须返回 null，不得降级</b>：它的整份意义就是"把这件带 NBT 的物品原样
     * 还回去"。降级成无 NBT 的堆等于丢掉附魔 / 自定义名，而调用方会把这当成"已交付"并把责任从容器
     * 里扣掉——那是真实丢物。返回 null 让调用方不扣账、责任留在容器里。</p>
     *
     * <p><b>需求侧指纹反解失败同样保留责任</b>：无法还原完整身份时不能降级交付后销账。</p>
     *
     * @param key   容器身份
     * @param count 数量（&gt; 0）
     * @return 物品堆；身份无法还原成物品、或精确堆指纹损坏时返回 null（本方法已记 ERROR）
     */
    public static ItemStack toStack(MaterialKey key, long count) {
        if (count <= 0L || count > Integer.MAX_VALUE) {
            QzArchitect.LOG.error("终结数量超出单堆 int 表示范围，保留责任: " + count + "x " + key);
            return null;
        }
        Object resolved;
        try {
            resolved = Item.itemRegistry.getObject(key.getName());
        } catch (RuntimeException | LinkageError failure) {
            QzArchitect.LOG.error("Item registry is unavailable while restoring blueprint material "
                + key.getName(), failure);
            return null;
        }
        if (!(resolved instanceof Item)) {
            QzArchitect.LOG.error("Blueprint material " + key.getName() + "@" + key.getDamage()
                + " does not resolve to an item; " + count + "x cannot be returned");
            return null;
        }
        ItemStack stack = new ItemStack(
            (Item) resolved, (int) count, key.getDamage());
        String fingerprint = key.getNbtFingerprint();
        if (fingerprint == null) {
            return stack;
        }
        if (fingerprint.startsWith(STACK_FINGERPRINT_PREFIX)) {
            NBTTagCompound own = parseFingerprint(
                fingerprint.substring(STACK_FINGERPRINT_PREFIX.length()));
            if (own == null) {
                QzArchitect.LOG.error("Blueprint material " + key.getName() + "@" + key.getDamage()
                    + " carried an exact stack fingerprint that could not be parsed back; " + count
                    + "x cannot be returned without losing its own NBT and stays in the container");
                return null;
            }
            // 精确堆身份：整份 NBT 就是物品根标签，不包 BlockEntityTag
            stack.setTagCompound(own);
            return stack;
        }
        NBTTagCompound tag = parseFingerprint(fingerprint);
        if (tag == null) {
            QzArchitect.LOG.error("无法还原材料 NBT，保留完整身份责任: " + key);
            return null;
        } else {
            stack.setTagInfo(RequiredItemStack.BLOCK_ENTITY_TAG, tag);
        }
        return stack;
    }

    /**
     * NBT → 指纹（二进制 Base64）。
     *
     * @param nbt TE NBT（非 null）
     * @return Base64 指纹
     */
    public static String fingerprintOf(NBTTagCompound nbt) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try {
            // write(NBTTagCompound, DataOutput)：不压缩的二进制形式，与 read 成对且无损
            CompressedStreamTools.write(nbt, new DataOutputStream(bytes));
        } catch (IOException failure) {
            // 写内存流不会因 I/O 失败；走到这里只可能是 NBT 自身损坏
            throw new IllegalStateException("Could not encode a blueprint material fingerprint", failure);
        }
        return FINGERPRINT_ENCODER.encodeToString(bytes.toByteArray());
    }

    /**
     * 指纹 → NBT。
     *
     * <p>包内可见而非私有：它是"指纹契约"的另一半（可逆性），而契约要靠用例钉住——这种编码错误
     * 不给安全网，就只能等玩家丢材料来发现。</p>
     *
     * @param fingerprint Base64 指纹
     * @return NBT；指纹损坏、不是复合标签、或来自已废弃的文本形态时返回 null（调用方按"无法还原"处理）
     */
    static NBTTagCompound parseFingerprint(String fingerprint) {
        try {
            byte[] raw = FINGERPRINT_DECODER.decode(fingerprint);
            NBTBase parsed = CompressedStreamTools.read(new DataInputStream(new ByteArrayInputStream(raw)));
            return parsed instanceof NBTTagCompound ? (NBTTagCompound) parsed : null;
        } catch (IOException | RuntimeException | LinkageError failure) {
            return null;
        }
    }
}
