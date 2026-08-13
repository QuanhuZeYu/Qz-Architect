package club.heiqi.qz_architect.integration.minecraft;

import java.util.Objects;

import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;

/**
 * 放置单个蓝图位置所需的一份物品堆：物品身份、物品损害值，以及对于携带 TileEntity NBT
 * 的方块，期望的 NBT 复合标签。
 *
 * <p>可选的 TileEntity NBT 与物品栏堆的 {@code BlockEntityTag} 复合标签比较
 *（1.8+ 的原版约定；原版 1.7.10 没有对应物，因此这是本模组自己的匹配约定）。
 * 不带 NBT 的需求匹配任何同物品同损害值的堆，忽略堆上的 NBT。
 */
public final class RequiredItemStack {

    /** 物品栏物品堆上存放 TileEntity 数据的 NBT 键。 */
    public static final String BLOCK_ENTITY_TAG = "BlockEntityTag";

    private final Item item;
    private final int damage;
    private final NBTTagCompound tileEntityNbt;

    private RequiredItemStack(Item item, int damage, NBTTagCompound tileEntityNbt) {
        this.item = item;
        this.damage = damage;
        this.tileEntityNbt = tileEntityNbt == null ? null : (NBTTagCompound) tileEntityNbt.copy();
    }

    public static RequiredItemStack of(Item item, int damage, NBTTagCompound tileEntityNbt) {
        Objects.requireNonNull(item, "item");
        if (damage < 0) {
            throw new IllegalArgumentException("Required item damage must be non-negative: " + damage);
        }
        return new RequiredItemStack(item, damage, tileEntityNbt);
    }

    public Item getItem() {
        return item;
    }

    public int getDamage() {
        return damage;
    }

    /** 所需 TileEntity NBT 的副本；该需求不携带 NBT 时为 null。 */
    public NBTTagCompound getTileEntityNbt() {
        return tileEntityNbt == null ? null : (NBTTagCompound) tileEntityNbt.copy();
    }

    /**
     * 匹配物品栏堆：物品与损害值相同，且当该需求携带 TileEntity NBT 时，堆上需要有
     * 相等的 {@code BlockEntityTag} 复合标签。不带 NBT 的需求忽略堆上的 NBT。
     */
    public boolean matches(ItemStack stack) {
        if (stack == null || stack.getItem() != item || stack.getItemDamage() != damage) {
            return false;
        }
        if (tileEntityNbt == null) {
            return true;
        }
        return stack.hasTagCompound()
            && tileEntityNbt.equals(stack.getTagCompound().getCompoundTag(BLOCK_ENTITY_TAG));
    }

    /** 聚合键：相等的需求共享相同的身份键（物品、损害值、NBT）。 */
    public Object identityKey() {
        return new Identity(item, damage, tileEntityNbt);
    }

    private static final class Identity {

        private final Item item;
        private final int damage;
        private final NBTTagCompound nbt;

        private Identity(Item item, int damage, NBTTagCompound nbt) {
            this.item = item;
            this.damage = damage;
            this.nbt = nbt;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof Identity)) return false;
            Identity that = (Identity) other;
            return item == that.item
                && damage == that.damage
                && Objects.equals(nbt, that.nbt);
        }

        @Override
        public int hashCode() {
            return 31 * (31 * item.hashCode() + damage) + Objects.hashCode(nbt);
        }
    }
}
