package club.heiqi.qz_architect.integration.minecraft.vanilla;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import net.minecraft.block.Block;
import net.minecraft.item.Item;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.integration.minecraft.MinecraftRegistryView;
import club.heiqi.qz_architect.integration.minecraft.MinecraftTileEntityDataAdapter;

/** 绑定观察中的每个原版对象必须恰有一个定义；失败不发布也不缓存空目录。 */
public final class VanillaContentCatalog {
    private final Map<ContentId, VanillaContentDefinition> definitions;
    public static VanillaContentCatalog bind(MinecraftRegistryView registry, MinecraftTileEntityDataAdapter trusted) {
        return new VanillaContentCatalog(VanillaIdentities.observe(), registry.blocks(), registry.items(), trusted);
    }
    VanillaContentCatalog(Map<ContentId, Block> vanilla, Map<ContentId, Block> observed, Map<ContentId, Item> items) {
        this(vanilla, observed, items, new MinecraftTileEntityDataAdapter());
    }
    VanillaContentCatalog(Map<ContentId, Block> vanilla, Map<ContentId, Block> observed, Map<ContentId, Item> items, MinecraftTileEntityDataAdapter trusted) {
        this(vanilla, observed, definitions(vanilla, new VanillaMaterialRules(items, trusted), trusted));
    }
    private static Collection<VanillaContentDefinition> definitions(Map<ContentId, Block> vanilla, VanillaMaterialRules materials, MinecraftTileEntityDataAdapter trusted) {
        Collection<VanillaContentDefinition> definitions = new ArrayList<>();
        for (Map.Entry<ContentId, Block> entry : vanilla.entrySet()) {
            if (entry.getValue() == null) throw new IllegalStateException("Vanilla registry is not ready: " + entry.getKey());
            VanillaStateRule rule = uniqueStateRule(entry.getKey());
            if (rule.legalMetadata(entry.getKey()).length == 0) {
                throw new IllegalStateException("Vanilla state rule declares no legal metadata: " + entry.getKey());
            }
            definitions.add(VanillaContentDefinition.withStates(entry.getKey(), entry.getValue(), rule, materials, trusted));
        }
        return definitions;
    }
    private static VanillaStateRule uniqueStateRule(ContentId id) {
        VanillaStateRule[] candidates = {
            BasicStateFamily.ruleFor(id), VariantStateFamily.ruleFor(id), GrowthStateFamily.ruleFor(id),
            LiquidStateFamily.contains(id) ? new LiquidStateFamily() : null,
            AxisShapeFamily.contains(id) ? new AxisShapeFamily() : null,
            DirectionalFamily.contains(id) ? new DirectionalFamily() : null,
            AttachmentFamily.ruleFor(id), RailFamily.ruleFor(id), PairedStructureFamily.ruleFor(id)
        };
        VanillaStateRule selected = null;
        for (VanillaStateRule candidate : candidates) {
            if (candidate == null) continue;
            if (selected != null) throw new IllegalStateException("Duplicate vanilla state rules: " + id
                + " (" + selected.getClass().getName() + ", " + candidate.getClass().getName() + ")");
            selected = candidate;
        }
        if (selected == null) throw new IllegalStateException("Missing vanilla state rule: " + id);
        return selected;
    }
    VanillaContentCatalog(Map<ContentId, Block> vanilla, Map<ContentId, Block> observed,
        Collection<VanillaContentDefinition> entries) {
        if (vanilla.isEmpty()) throw new IllegalStateException("Vanilla identities are not ready");
        Set<Block> objects = Collections.newSetFromMap(new IdentityHashMap<Block, Boolean>());
        for (Map.Entry<ContentId, Block> entry : vanilla.entrySet()) {
            Block block = entry.getValue();
            if (block == null || observed.get(entry.getKey()) != block) {
                throw new IllegalStateException("Vanilla registry identity mismatch or not ready: " + entry.getKey());
            }
            if (!objects.add(block)) throw new IllegalStateException("Duplicate vanilla object identity: " + entry.getKey());
        }
        Map<ContentId, VanillaContentDefinition> bound = new LinkedHashMap<ContentId, VanillaContentDefinition>();
        for (VanillaContentDefinition entry : entries) {
            if (vanilla.get(entry.id()) != entry.block()) throw new IllegalStateException("Foreign vanilla definition: " + entry.id());
            if (bound.put(entry.id(), entry) != null) throw new IllegalStateException("Duplicate vanilla definition: " + entry.id());
        }
        if (!bound.keySet().equals(vanilla.keySet())) throw new IllegalStateException("Missing vanilla definitions");
        definitions = Collections.unmodifiableMap(bound);
    }
    public VanillaContentDefinition definition(ContentId id) { return definitions.get(id); }
    public Set<ContentId> ids() { return definitions.keySet(); }
}
