package club.heiqi.qz_architect.integration.minecraft;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import club.heiqi.qz_architect.blueprint.projection.MaterialRequirement;
import club.heiqi.qz_architect.blueprint.fluid.FluidRequirement;
import net.minecraft.item.Item;
import net.minecraft.nbt.NBTTagCompound;

/** 一个安装单元的不可变需求集合；空集合仅表示明确免费。 */
public final class MaterialPrice {
    private static final MaterialPrice FREE = new MaterialPrice(Collections.<RequiredItemStack>emptyList(),
        Collections.<FluidRequirement>emptyList());
    private final List<RequiredItemStack> items;
    private final List<FluidRequirement> fluids;
    private MaterialPrice(List<RequiredItemStack> items) {
        this(items, Collections.<FluidRequirement>emptyList());
    }
    private MaterialPrice(List<RequiredItemStack> items, List<FluidRequirement> fluids) {
        List<RequiredItemStack> itemCopy = new ArrayList<RequiredItemStack>(items.size());
        for (RequiredItemStack item : items) itemCopy.add(Objects.requireNonNull(item, "required item"));
        List<FluidRequirement> fluidCopy = new ArrayList<FluidRequirement>(fluids.size());
        for (FluidRequirement fluid : fluids) fluidCopy.add(Objects.requireNonNull(fluid, "fluid requirement"));
        this.items = Collections.unmodifiableList(itemCopy);
        this.fluids = Collections.unmodifiableList(fluidCopy);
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
    public static MaterialPrice ofFluid(FluidRequirement fluid) {
        return ofFluids(Collections.singletonList(Objects.requireNonNull(fluid, "fluid")));
    }
    public static MaterialPrice ofFluids(List<FluidRequirement> fluids) {
        Objects.requireNonNull(fluids, "fluids");
        return fluids.isEmpty() ? FREE : new MaterialPrice(Collections.<RequiredItemStack>emptyList(), fluids);
    }
    public boolean isFree() { return items.isEmpty() && fluids.isEmpty(); }
    public List<RequiredItemStack> items() { return items; }
    public List<FluidRequirement> fluidRequirements() { return fluids; }
    public List<FluidRequirement> getFluidRequirements() { return fluids; }
    public Map<MaterialRequirement, Long> requirements() {
        Map<MaterialRequirement, Long> amounts = new LinkedHashMap<MaterialRequirement, Long>();
        for (RequiredItemStack item : items) {
            MaterialRequirement key = item.requirement();
            amounts.put(key, Math.addExact(amounts.getOrDefault(key, 0L), (long) item.getCount()));
        }
        return Collections.unmodifiableMap(amounts);
    }
}
