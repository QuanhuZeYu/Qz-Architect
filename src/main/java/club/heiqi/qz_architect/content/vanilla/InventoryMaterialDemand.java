package club.heiqi.qz_architect.content.vanilla;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.qz_architect.core.material.MaterialDemandResolver;
import club.heiqi.qz_architect.core.material.MaterialDemandResolver.Resolution;
import club.heiqi.qz_architect.core.material.MaterialDemandResolver.Unit;

/** 仅消费已声明的普通库存；不读 source，不把带标签物品降级成无标签材料。
 * 每条库存附件独立解算，主体或组合的去重不改变库存归属；注册版本沿用材料缓存失效通道。 */
public final class InventoryMaterialDemand {
    private static final int MAX_ITEMS = 4096;
    private InventoryMaterialDemand() {}

    public static void register(MaterialDemandResolver resolver) {
        resolver.register(ContentRecord.ANNEX, VanillaContracts.INVENTORY, "qz:vanilla", null,
            InventoryMaterialDemand::resolve);
    }

    private static Resolution resolve(Unit unit) throws IOException {
        if (!unit.members.isEmpty()) return Resolution.unresolved();
        SemanticValue inventory = field(unit.content.value, "data", SemanticValue.Type.PROPERTIES);
        SemanticValue slots = field(inventory, "slots", SemanticValue.Type.INT);
        SemanticValue items = field(inventory, "items", SemanticValue.Type.LIST);
        if (slots == null || slots.bits() < 0 || items == null || inventory.propertyValues().size() != 2)
            return Resolution.unresolved();
        List<SemanticValue> contents = items.list();
        // 工作集超额属于查询失败；不能截断或把尚未访问的库存冒充空需求。
        if (contents.size() > MAX_ITEMS) throw new IOException("库存材料解算超过条目工作集额度");
        Set<Integer> occupied = new HashSet<>();
        Map<String, MaterialDemand.Row> rows = new LinkedHashMap<>();
        boolean resolved = true;
        for (SemanticValue entry : contents) {
            if (Thread.currentThread().isInterrupted()) throw new IOException("库存材料解算已取消");
            SemanticValue slot = field(entry, "slot", SemanticValue.Type.INT);
            if (slot == null || slot.bits() < 0 || slot.bits() >= slots.bits()
                || !occupied.add((int) slot.bits())) return Resolution.unresolved();
            MaterialDemand.Row item = item(field(entry, "item", SemanticValue.Type.PROPERTIES));
            if (item == null) { resolved = false; continue; }
            String key = item.identity + ":" + item.damage;
            MaterialDemand.Row previous = rows.get(key);
            if (previous == null && rows.size() == MaterialDemand.MAX_ROWS)
                throw new IOException("库存材料解算超过单元材料行额度");
            rows.put(key, previous == null ? item : new MaterialDemand.Row(item.identity, item.damage,
                Math.addExact(previous.count, item.count)));
        }
        // 未知物品只留下该库存的未解算标记；其余已明确的物品仍贡献精确需求。
        return new Resolution(new ArrayList<>(rows.values()), resolved);
    }

    private static MaterialDemand.Row item(SemanticValue item) {
        SemanticValue plain = field(item, "plain", SemanticValue.Type.BOOLEAN);
        SemanticValue identity = field(item, "identity", SemanticValue.Type.TEXT);
        SemanticValue count = field(item, "count", SemanticValue.Type.INT);
        SemanticValue damage = field(item, "damage", SemanticValue.Type.INT);
        // 旧数据缺少 plain 时不根据来源字节推断标签是否为空。
        if (plain == null || plain.bits() == 0 || identity == null || count == null || damage == null
            || !identity.text().contains(":") || identity.text().length() > MaterialDemand.MAX_IDENTITY_LENGTH
            || count.bits() <= 0 || damage.bits() < 0) return null;
        return new MaterialDemand.Row(identity.text(), (int) damage.bits(), count.bits());
    }

    private static SemanticValue field(SemanticValue value, String name, SemanticValue.Type type) {
        SemanticValue found = value != null && value.type == SemanticValue.Type.PROPERTIES
            ? value.propertyValues().get(name) : null;
        return found != null && found.type == type ? found : null;
    }
}
