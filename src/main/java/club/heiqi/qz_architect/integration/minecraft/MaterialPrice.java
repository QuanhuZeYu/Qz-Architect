package club.heiqi.qz_architect.integration.minecraft;

import net.minecraft.item.Item;

/** 宿主成本能力的明确免费/物品结果；NBT门控仍由框架处理，不由计价贡献者覆盖。 */
public final class MaterialPrice {
    private static final MaterialPrice FREE = new MaterialPrice(null, 0);
    private final Item item;
    private final int damage;
    private MaterialPrice(Item item, int damage) { this.item = item; this.damage = damage; }
    public static MaterialPrice free() { return FREE; }
    public static MaterialPrice of(Item item, int damage) {
        if (item == null || damage < 0) throw new IllegalArgumentException("Invalid material price");
        return new MaterialPrice(item, damage);
    }
    public boolean isFree() { return item == null; }
    public Item getItem() {
        if (isFree()) throw new IllegalStateException("Free price has no item");
        return item;
    }
    public int getDamage() {
        if (isFree()) throw new IllegalStateException("Free price has no damage");
        return damage;
    }
}
