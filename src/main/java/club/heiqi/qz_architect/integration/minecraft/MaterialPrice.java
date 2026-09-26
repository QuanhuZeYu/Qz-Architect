package club.heiqi.qz_architect.integration.minecraft;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import club.heiqi.qz_architect.blueprint.projection.MaterialRequirement;
import net.minecraft.item.Item;
import net.minecraft.nbt.NBTTagCompound;

/** 一个安装单元的不可变需求集合；空集合仅表示明确免费。 */
public final class MaterialPrice {
    private static final MaterialPrice FREE = new MaterialPrice(Collections.<RequiredItemStack>emptyList());
    private final List<RequiredItemStack> items;
    private MaterialPrice(List<RequiredItemStack> items) {
        List<RequiredItemStack> copy = new ArrayList<RequiredItemStack>(items.size());
        for (RequiredItemStack item : items) copy.add(Objects.requireNonNull(item, "required item"));
        this.items = Collections.unmodifiableList(copy);
    }
    public static MaterialPrice free() { return FREE; }
    public static MaterialPrice of(Item item, int damage) { return of(item, damage, 1, null); }
    public static MaterialPrice of(Item item, int damage, int count, NBTTagCompound itemTag) {
        return ofItems(Collections.singletonList(RequiredItemStack.ofItemTag(item, damage, count, itemTag)));
    }
    public static MaterialPrice ofItems(List<RequiredItemStack> items) {
        Objects.requireNonNull(items, "items");
        return items.isEmpty() ? FREE : new MaterialPrice(items);
    }
    public boolean isFree() { return items.isEmpty(); }
    public List<RequiredItemStack> items() { return items; }
    public Map<MaterialRequirement, Long> requirements() {
        Map<MaterialRequirement, Long> amounts = new LinkedHashMap<MaterialRequirement, Long>();
        for (RequiredItemStack item : items) {
            MaterialRequirement key = item.requirement();
            amounts.put(key, Math.addExact(amounts.getOrDefault(key, 0L), (long) item.getCount()));
        }
        return Collections.unmodifiableMap(amounts);
    }
}
