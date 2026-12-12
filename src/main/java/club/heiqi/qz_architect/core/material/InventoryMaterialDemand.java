package club.heiqi.qz_architect.core.material;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import club.heiqi.qz_architect.core.construction.ConstructionConfig.InitialContents;
import club.heiqi.qz_architect.core.construction.InventoryConstruction;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.material.MaterialDemandResolver.Resolution;
import club.heiqi.qz_architect.core.material.MaterialDemandResolver.Unit;

/**
 * 消费正式普通库存；平台解释完整物品资料并提供等同性身份。
 * 每条库存附件独立归属并解算；注册版本驱动材料缓存失效。
 */
public final class InventoryMaterialDemand {

    private static final int MAX_ITEMS = 4096;

    private InventoryMaterialDemand() {}

    public interface Items {

        MaterialDemand.Row resolve(SemanticValue item) throws IOException;
    }

    public static void register(MaterialDemandResolver resolver, String contract, String provider, String replaces,
        Items items) {
        resolver.register(
            ContentRecord.ANNEX,
            contract,
            provider,
            replaces,
            new InventoryCapability(items));
    }

    private static final class InventoryCapability implements MaterialDemandResolver.Capability {
        private final Items items;
        private final MaterialDemandResolver.Capability zeroMaterials;

        InventoryCapability(Items items) {
            this.items = items;
            zeroMaterials = new MaterialDemandResolver.Capability() {
                @Override public Resolution resolve(Unit unit) { return Resolution.empty(); }
                @Override public long resolutionBytes(Unit unit) { return 192; }
                @Override public MaterialDemandResolver.Capability forConstruction(InitialContents contents) {
                    return contents.inventory ? InventoryCapability.this : this;
                }
            };
        }

        @Override public Resolution resolve(Unit unit) throws IOException {
            return InventoryMaterialDemand.resolve(unit, items);
        }

        @Override
        public boolean requiresProjection() { return true; }

        /** 关闭普通库存时直接交付空需求，配置实物仍由各自能力处理。 */
        @Override public MaterialDemandResolver.Capability forConstruction(InitialContents contents) {
            return contents.inventory ? this : zeroMaterials;
        }
    }

    private static Resolution resolve(Unit unit, Items itemResolver) throws IOException {
        if (!unit.members.isEmpty()) return Resolution.unresolved();
        ContentRecord projected = unit.target == null ? unit.content : unit.target.content;
        if (!InventoryConstruction.CONTRACT.equals(projected.contract)) {
            return Resolution.unresolved();
        }
        return resolveInventory(field(projected.value, "inventory", SemanticValue.Type.PROPERTIES), itemResolver);
    }

    public static Resolution resolveInventory(SemanticValue inventory, Items itemResolver) throws IOException {
        SemanticValue slots = field(inventory, "slots", SemanticValue.Type.INT);
        SemanticValue items = field(inventory, "items", SemanticValue.Type.LIST);
        if (slots == null || slots.bits() < 0
            || items == null
            || inventory.propertyValues()
                .size() != 2)
            return Resolution.unresolved();
        List<SemanticValue> contents = items.list();
        // 工作集超额时整次查询失败，完整需求由成功查询交付。
        if (contents.size() > MAX_ITEMS) throw new IOException("库存材料解算超过条目工作集额度");
        Set<Integer> occupied = new HashSet<>();
        Map<MaterialDemand.Row, Long> rows = new TreeMap<>(MaterialDemand.Row::compareItem);
        long bytes = 0;
        boolean resolved = true;
        for (SemanticValue entry : contents) {
            if (Thread.currentThread()
                .isInterrupted()) throw new IOException("库存材料解算已取消");
            SemanticValue slot = field(entry, "slot", SemanticValue.Type.INT);
            if (slot == null || slot.bits() < 0 || slot.bits() >= slots.bits() || !occupied.add((int) slot.bits()))
                return Resolution.unresolved();
            MaterialDemand.Row item = itemResolver.resolve(field(entry, "item", SemanticValue.Type.PROPERTIES));
            if (item == null) {
                resolved = false;
                continue;
            }
            Long previous = rows.get(item);
            if (previous == null) bytes = Math.addExact(bytes, item.memoryBytes());
            if (bytes > MaterialDemand.MAX_PAGE_BYTES) throw new IOException("库存物品资料超过工作集额度");
            if (previous == null && rows.size() == MaterialDemand.MAX_ROWS) throw new IOException("库存材料解算超过单元材料行额度");
            rows.put(item, Math.addExact(previous == null ? 0 : previous, item.count));
        }
        // 库存记录物品能力缺口，同时汇总已明确物品的精确需求。
        List<MaterialDemand.Row> result = new ArrayList<>(rows.size());
        for (Map.Entry<MaterialDemand.Row, Long> entry : rows.entrySet()) result.add(
            entry.getKey()
                .withCount(entry.getValue()));
        return new Resolution(result, resolved);
    }

    private static SemanticValue field(SemanticValue value, String name, SemanticValue.Type type) {
        SemanticValue found = value != null && value.type == SemanticValue.Type.PROPERTIES ? value.propertyValues()
            .get(name) : null;
        return found != null && found.type == type ? found : null;
    }
}
