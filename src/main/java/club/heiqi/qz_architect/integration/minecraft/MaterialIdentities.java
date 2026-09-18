package club.heiqi.qz_architect.integration.minecraft;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.blueprint.projection.MaterialBuffer;
import club.heiqi.qz_architect.blueprint.projection.MaterialKey;
import club.heiqi.qz_architect.blueprint.projection.MaterialManifest;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.JsonToNBT;
import net.minecraft.nbt.NBTBase;
import net.minecraft.nbt.NBTException;
import net.minecraft.nbt.NBTTagCompound;

/**
 * 物品身份在 MC 侧与容器侧之间的映射：<b>容器只存三个与平台无关的值</b>（注册名 + 损害值 + NBT 指纹），
 * 这里负责把它们与 {@link RequiredItemStack} / {@link ItemStack} 互相翻译。
 *
 * <p><b>指口径为什么必须唯一</b>：容器是"玩家材料的托管账"，同一件东西在登记（填充）与查询（建造、
 * 归还）时必须落到同一个身份上，否则会出现"填进去了却查不到"。因此取名、指纹、损害值三个口径都只在本类
 * 定义一次，其他调用点一律通过这里。</p>
 *
 * <p><b>指纹用 TE NBT 的文本形式</b>：与"相同内容 ⇒ 相同身份"完全等价（哈希会碰撞），且能反解回
 * {@link NBTTagCompound}（{@link JsonToNBT#func_150315_a(String)} 接受的正是这个文本形式）——
 * 归还材料时靠它把容器条目还原成可入库的堆。</p>
 */
public final class MaterialIdentities {

    private MaterialIdentities() {}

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
            nbt == null ? null : nbt.toString());
    }

    /**
     * 把一份需求清单记入投影的材料清单。
     *
     * @param manifest   材料清单
     * @param required   需求（按身份聚合）
     */
    public static void recordManifest(MaterialManifest manifest, MaterialRequirements required) {
        for (MaterialRequirements.Entry entry : required.entries()) {
            manifest.record(keyOf(entry.getRequirement()), entry.getCount());
        }
    }

    /**
     * 物品注册名（不是本地化名）：只用于容器记账与展示，客户端不据此判定。
     *
     * <p><b>为什么要兜底</b>：注册表在早期启动阶段或纯 JVM 用例里取不到（{@code Item.itemRegistry}
     * 的静态初始化依赖 FML 的 GameData）。这时回落到未本地化名——它同样是稳定标识；直接抛出会让
     * "算一下需要什么材料"这种纯数据动作在极端环境下失败。</p>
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
     * 身份 → 物品堆的还原入口。
     *
     * <p><b>为什么留一条可注入的缝</b>：还原要走原版物品注册表，而纯 JVM 里注册表既查不到也注册不进
     *（{@code FMLControlledNamespacedRegistry.addObject} 会拉起 FML Loader）——没有这条缝，
     * "归还材料"整条链（拆堆、背包满则掉落、还原不出来则跳过）就永远不会有自动化证据。
     * 生产路径只有无参调用（走注册表），与计价侧的 {@code PlacementItemCostResolver.ItemLookup} 同款。</p>
     */
    interface StackResolver {

        /** @return 可入库的物品堆（数量 1）；身份无法还原成物品时返回 null */
        ItemStack toStack(MaterialKey key);
    }

    /** 生产解析器：走原版物品注册表。 */
    private static final StackResolver REGISTRY_RESOLVER = new StackResolver() {

        @Override
        public ItemStack toStack(MaterialKey key) {
            return resolveFromRegistry(key);
        }
    };

    /**
     * 容器身份 → 可入库的物品堆（数量 1，供归还时按上限拆分）。
     *
     * <p><b>NBT 反解失败时降级为不带 NBT 的堆并如实记 WARN</b>：把带内容的容器退成空容器是信息损失，
     * 但整条材料丢掉更糟；两种结果都要让玩家能从日志里看到发生过什么（静默损失不可接受）。</p>
     *
     * @param key 容器身份
     * @return 物品堆；身份无法还原成物品时返回 null（调用方负责告知玩家）
     */
    private static ItemStack resolveFromRegistry(MaterialKey key) {
        Object resolved;
        try {
            resolved = Item.itemRegistry.getObject(key.getName());
        } catch (RuntimeException | LinkageError failure) {
            QzArchitect.LOG.error("Item registry is unavailable while restoring blueprint material "
                + key.getName(), failure);
            return null;
        }
        if (!(resolved instanceof Item)) {
            QzArchitect.LOG.error("Blueprint material " + key.getName()
                + " does not resolve to an item; " + key.getDamage()
                + "x cannot be returned to the player");
            return null;
        }
        ItemStack stack = new ItemStack((Item) resolved, 1, key.getDamage());
        String fingerprint = key.getNbtFingerprint();
        if (fingerprint != null) {
            NBTTagCompound tag = parseFingerprint(fingerprint);
            if (tag == null) {
                QzArchitect.LOG.warn("Blueprint material " + key.getName()
                    + " carried NBT that could not be parsed back; returning the plain item");
            } else {
                stack.setTagInfo(RequiredItemStack.BLOCK_ENTITY_TAG, tag);
            }
        }
        return stack;
    }

    private static NBTTagCompound parseFingerprint(String fingerprint) {
        try {
            NBTBase parsed = JsonToNBT.func_150315_a(fingerprint);
            return parsed instanceof NBTTagCompound ? (NBTTagCompound) parsed : null;
        } catch (NBTException | RuntimeException | LinkageError failure) {
            return null;
        }
    }

    /**
     * 把容器存量退还给玩家：能入背包就入背包，放不下就掉在脚下。
     *
     * @param player 接收玩家
     * @param buffer 投影虚拟容器
     * @return 实际退还的物品总数（无法还原的身份不计入）
     */
    public static long refund(final EntityPlayerMP player, MaterialBuffer buffer) {
        return refund(new RefundSink() {

            @Override
            public boolean give(ItemStack stack) {
                return player.inventory.addItemStackToInventory(stack);
            }

            @Override
            public void drop(ItemStack stack) {
                player.dropPlayerItemWithRandomChoice(stack, false);
            }
        }, buffer);
    }

    /**
     * 退还的去向端口：<b>背包优先、放不下则掉落</b>。两条去向都是真实需求（背包会满），
     * 因此这里是抽象而不是给用例开的缝——用例只是顺带能驱动它。
     */
    public interface RefundSink {

        /** @return 是否已收下；false 表示放不下，调用方转交 {@link #drop(ItemStack)} */
        boolean give(ItemStack stack);

        /** 释出到世界（玩家脚下）。 */
        void drop(ItemStack stack);
    }

    /**
     * 按容器条目逐条归还，数量超过单堆上限时自动拆堆。
     *
     * @param sink   去向端口
     * @param buffer 投影虚拟容器
     * @return 实际退还的物品总数
     */
    public static long refund(RefundSink sink, MaterialBuffer buffer) {
        return refund(sink, buffer, REGISTRY_RESOLVER);
    }

    /** 与 {@link #refund(RefundSink, MaterialBuffer)} 同义，但身份的还原走调用方给的入口。 */
    static long refund(RefundSink sink, MaterialBuffer buffer, StackResolver resolver) {
        long refunded = 0L;
        for (MaterialBuffer.Entry entry : buffer.entries()) {
            ItemStack template = resolver.toStack(entry.getKey());
            if (template == null) {
                continue;
            }
            long remaining = entry.getAmount();
            int limit = Math.max(1, template.getMaxStackSize());
            while (remaining > 0L) {
                int size = (int) Math.min(remaining, (long) limit);
                ItemStack stack = new ItemStack(
                    template.getItem(), size, template.getItemDamage());
                if (template.getTagCompound() != null) {
                    stack.setTagCompound((NBTTagCompound) template.getTagCompound().copy());
                }
                if (!sink.give(stack)) {
                    sink.drop(stack);
                }
                remaining -= size;
                refunded += size;
            }
        }
        return refunded;
    }
}
