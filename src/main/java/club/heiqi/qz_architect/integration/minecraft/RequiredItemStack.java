package club.heiqi.qz_architect.integration.minecraft;

import java.util.Objects;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;

/** 一项物品需求；数量只参与计账，不能成为物品身份或匹配条件。 */
public final class RequiredItemStack {
    public static final String BLOCK_ENTITY_TAG = "BlockEntityTag";
    private final Item item;
    private final int damage;
    private final int count;
    private final NBTTagCompound itemTag;
    private final boolean tileEntityOnly;

    private RequiredItemStack(Item item, int damage, int count, NBTTagCompound tag, boolean tileEntityOnly) {
        this.item = Objects.requireNonNull(item, "item");
        if (damage < 0 || count <= 0) throw new IllegalArgumentException("Invalid required item damage or count");
        this.damage = damage;
        this.count = count;
        this.itemTag = tag == null ? null : (NBTTagCompound) tag.copy();
        this.tileEntityOnly = tileEntityOnly;
    }

    /** 保留宿主兜底的 BlockEntityTag 子组件匹配约定；原版物品数据用 ofItemTag。 */
    public static RequiredItemStack of(Item item, int damage, NBTTagCompound tileEntityNbt) {
        return of(item, damage, 1, tileEntityNbt);
    }

    public static RequiredItemStack of(Item item, int damage, int count, NBTTagCompound tileEntityNbt) {
        NBTTagCompound root = null;
        if (tileEntityNbt != null) {
            root = new NBTTagCompound();
            root.setTag(BLOCK_ENTITY_TAG, tileEntityNbt);
        }
        return new RequiredItemStack(item, damage, count, root, true);
    }

    public static RequiredItemStack ofItemTag(Item item, int damage, int count, NBTTagCompound itemTag) {
        return new RequiredItemStack(item, damage, count, itemTag, false);
    }

    public Item getItem() { return item; }
    public int getDamage() { return damage; }
    public int getCount() { return count; }
    public NBTTagCompound getItemTag() { return itemTag == null ? null : (NBTTagCompound) itemTag.copy(); }
    public NBTTagCompound getTileEntityNbt() {
        return itemTag == null || !itemTag.hasKey(BLOCK_ENTITY_TAG, 10) ? null
            : (NBTTagCompound) itemTag.getCompoundTag(BLOCK_ENTITY_TAG).copy();
    }
    boolean matchesTileEntityOnly() { return tileEntityOnly; }

    public boolean matches(ItemStack stack) {
        if (stack == null || stack.getItem() != item || stack.getItemDamage() != damage) return false;
        if (itemTag == null) return true;
        if (!stack.hasTagCompound()) return false;
        return tileEntityOnly
            ? itemTag.getCompoundTag(BLOCK_ENTITY_TAG).equals(stack.getTagCompound().getCompoundTag(BLOCK_ENTITY_TAG))
            : itemTag.equals(stack.getTagCompound());
    }

    /** 需求谓词不含数量；精确余额与退款仍由 MaterialIdentity 表达。 */
    public club.heiqi.qz_architect.blueprint.projection.MaterialRequirement requirement() {
        return MaterialIdentities.requirementOf(this);
    }
}
