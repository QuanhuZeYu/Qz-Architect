package club.heiqi.qz_architect.blueprint.projection;

import java.util.Objects;

/**
 * 虚拟容器里的物品身份：<b>注册名 + 损害值 + NBT 指纹</b>。
 *
 * <p><b>为什么与 MC 解耦</b>：容器是核心概念（不变量 P5：材料只能经"填充"进入、经"建造"消耗），
 * 它不该认识 {@code Item} / {@code ItemStack} / {@code NBTTagCompound}。身份因此被压成三个
 * 与平台无关的值，MC 侧的映射只发生在适配器里：注册名由 {@code Item.itemRegistry} 取，
 * NBT 指纹由 {@code NBTTagCompound#toString()} 取。</p>
 *
 * <p><b>指纹为什么是字符串而不是哈希</b>：指纹要能持久化进存档，且必须与"同一个 NBT 内容 ⇒ 同一个
 * 身份"这个判据完全等价。哈希会碰撞，而碰撞的后果是两份不同的材料需求被并成一条——玩家填充了一份、
 * 建造时却发现另一份不足。字符串以空间换确定性，容器条目数与物品种类同阶，代价可忽略。</p>
 *
 * <p><b>指纹为 null 表示"不按 NBT 匹配"</b>：与 {@code RequiredItemStack} 的语义一致——不带 NBT 的
 * 需求匹配任何同物品同损害值的堆。</p>
 */
public final class MaterialKey implements Comparable<MaterialKey> {

    /** 注册名（例如 {@code minecraft:stone}）；核心层只当不透明字符串。 */
    private final String name;
    private final int damage;
    /** NBT 指纹；null 表示不要求 NBT 匹配。 */
    private final String nbtFingerprint;

    /**
     * @param name           注册名
     * @param damage         损害值（>= 0）
     * @param nbtFingerprint NBT 指纹；null 表示不按 NBT 匹配
     */
    public MaterialKey(String name, int damage, String nbtFingerprint) {
        this.name = Objects.requireNonNull(name, "name");
        if (damage < 0) {
            throw new IllegalArgumentException("Material damage must be non-negative: " + damage);
        }
        this.damage = damage;
        this.nbtFingerprint = nbtFingerprint;
    }

    public String getName() {
        return name;
    }

    public int getDamage() {
        return damage;
    }

    /** @return NBT 指纹；null 表示不按 NBT 匹配 */
    public String getNbtFingerprint() {
        return nbtFingerprint;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof MaterialKey)) {
            return false;
        }
        MaterialKey that = (MaterialKey) other;
        return damage == that.damage
            && name.equals(that.name)
            && Objects.equals(nbtFingerprint, that.nbtFingerprint);
    }

    @Override
    public int hashCode() {
        return Objects.hash(name, Integer.valueOf(damage), nbtFingerprint);
    }

    @Override
    public int compareTo(MaterialKey other) {
        int byName = name.compareTo(other.name);
        if (byName != 0) {
            return byName;
        }
        int byDamage = Integer.compare(damage, other.damage);
        if (byDamage != 0) {
            return byDamage;
        }
        if (nbtFingerprint == null) {
            return other.nbtFingerprint == null ? 0 : -1;
        }
        return other.nbtFingerprint == null ? 1 : nbtFingerprint.compareTo(other.nbtFingerprint);
    }

    @Override
    public String toString() {
        return "MaterialKey[" + name + "@" + damage + (nbtFingerprint == null ? "" : "+nbt") + "]";
    }
}
