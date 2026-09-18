package club.heiqi.qz_architect.integration.minecraft;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.blueprint.projection.MaterialKey;
import club.heiqi.qz_architect.blueprint.projection.MaterialManifest;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.JsonToNBT;
import net.minecraft.nbt.NBTBase;
import net.minecraft.nbt.NBTException;
import net.minecraft.nbt.NBTTagCompound;

/**
 * 物品身份在 MC 侧与容器侧之间的映射：容器只存三个与平台无关的值（注册名 + 损害值 + NBT 指纹），
 * 这里负责把 {@link RequiredItemStack} 翻译成它。
 *
 * <p><b>为什么口径必须唯一</b>：容器是"玩家材料的托管账"。同一件东西在登记（填充）与查询（建造扣减）
 * 时必须落到同一个身份上，否则会出现"填进去了却扣不动"。取名、指纹、损害值三个口径都只在本类定义一次。</p>
 *
 * <p><b>指纹用 TE NBT 的文本形式</b>：与"相同内容 ⇒ 相同身份"完全等价（哈希会碰撞），并且是可持久化、
 * 可人工核对的字符串。</p>
 *
 * <p><b>身份取需求侧</b>：不带 NBT 的需求匹配任何同物品同损害值的堆（见 {@link RequiredItemStack#matches}），
 * 因此容器条目按<b>该条需求</b>的身份记账，而不是按堆的自然身份。<b>代价</b>：堆上多余的 NBT
 *（例如玩家给箱子物品起的自定义名）不随容器保留——托管即视为交出该堆。取消投影按蓝图 §1.2
 * 不返还材料，因此当前没有"按身份还原成物品"的路径；批 B 的「移除投影」要做掉落返还时，
 * 必须一并决定是接受这个降级、还是把容器记账改成记堆侧身份。</p>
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
     * @param manifest 材料清单
     * @param required 需求（按身份聚合）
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
     * 容器身份 → 物品堆（移除投影时把剩余材料掉落返还用）。
     *
     * <p><b>NBT 反解失败时降级为不带 NBT 的堆并如实记 WARN</b>：把带内容的容器退成空容器是信息损失，
     * 但整条材料丢掉更糟。两种结果都要能从日志里看到发生过什么——静默降级比丢失更难排查。</p>
     *
     * <p><b>已知降级</b>：容器按<b>需求侧</b>身份记账（见 {@link #keyOf}），因此"无 NBT 需求 + 玩家交了
     * 带 NBT 的堆"这条路会退成无 NBT 的物品。它是托管语义的直接后果，不是本方法能补救的——
     * 要精确到堆，得让容器记堆侧身份。</p>
     *
     * @param key   容器身份
     * @param count 数量（&gt; 0）
     * @return 物品堆；身份无法还原成物品时返回 null（本方法已记 ERROR）
     */
    public static ItemStack toStack(MaterialKey key, long count) {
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
            (Item) resolved, (int) Math.min(count, (long) Integer.MAX_VALUE), key.getDamage());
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
}
