package club.heiqi.qz_architect.content.vanilla;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.qz_architect.core.material.MaterialDemandResolver;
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

    public static void register(MaterialDemandResolver resolver, Items items) {
        resolver.register(
            ContentRecord.ANNEX,
            VanillaContracts.INVENTORY,
            "qz:vanilla",
            null,
            unit -> resolve(unit, items));
    }

    private static Resolution resolve(Unit unit, Items itemResolver) throws IOException {
        if (!unit.members.isEmpty()) return Resolution.unresolved();
        return resolveInventory(field(unit.content.value, "data", SemanticValue.Type.PROPERTIES), itemResolver);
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
