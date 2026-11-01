package club.heiqi.qz_architect.platform.forge;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import club.heiqi.qz_architect.core.construction.ConstructionData.Material;
import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.qz_architect.core.material.MaterialDemandResolver.Resolution;

/** 主体与库存分别消费自己的材料份额，保留完整物品身份与原能力缺口。 */
final class InventoryDemand {
    private InventoryDemand() {}

    static Resolution remaining(Resolution full, boolean placed, boolean filled) {
        if (!full.separated) return placed ? full.afterPlacement() : full;
        List<MaterialDemand.Row> result = new ArrayList<>();
        if (!placed) result.addAll(body(full));
        if (!filled) result.addAll(full.additional);
        return new Resolution(result, full.resolved, filled ? java.util.Collections.emptyList() : full.additional);
    }

    static List<MaterialDemand.Row> body(Resolution full) {
        Map<MaterialDemand.Row, Long> counts = new TreeMap<>(MaterialDemand.Row::compareItem);
        for (MaterialDemand.Row row : full.rows) counts.merge(row, row.count, Math::addExact);
        for (MaterialDemand.Row row : full.additional) {
            long count = Math.subtractExact(counts.getOrDefault(row, 0L), row.count);
            if (count < 0) throw new IllegalStateException("附加材料超出完整材料需求");
            if (count == 0) counts.remove(row); else counts.put(row, count);
        }
        List<MaterialDemand.Row> result = new ArrayList<>();
        counts.forEach((row, count) -> result.add(row.withCount(count)));
        return result;
    }

    static List<MaterialDemand.Row> rows(List<Material> materials) {
        List<MaterialDemand.Row> rows = new ArrayList<>();
        for (Material item : materials) rows.add(new MaterialDemand.Row(item.identity, item.damage, item.count, item.data()));
        return rows;
    }
}
