package club.heiqi.qz_architect.content.vanilla;

import java.util.Map;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.qz_architect.core.material.MaterialDemandResolver;
import club.heiqi.qz_architect.core.material.MaterialDemandResolver.Member;
import club.heiqi.qz_architect.core.material.MaterialDemandResolver.Resolution;
import club.heiqi.qz_architect.core.material.MaterialDemandResolver.Unit;

/** 原版已声明语义的总材料需求；朝向和占用状态不引入现场或安装可行性判断。 */
public final class VanillaMaterialDemand {
    private VanillaMaterialDemand() {}
    public static void register(MaterialDemandResolver resolver, Map<String, MaterialDemand.Row> items) {
        for (String identity : VanillaContracts.FULL_BLOCKS)
            resolver.register(ContentRecord.ENTRY, identity, "qz:vanilla", null,
                unit -> block(unit, items.get(identity), 0, "minecraft:air".equals(identity)));
        for (String identity : VanillaContracts.STAIRS)
            resolver.register(ContentRecord.ENTRY, identity, "qz:vanilla", null,
                unit -> block(unit, items.get(identity), 2, false));
        for (String identity : new String[] { VanillaContracts.CHEST, "minecraft:trapped_chest" })
            resolver.register(ContentRecord.ENTRY, identity, "qz:vanilla", null,
                unit -> block(unit, items.get(identity), 1, false));
        MaterialDemand.Row bed = items.get(VanillaContracts.BED);
        resolver.register(ContentRecord.COMPOSITE, VanillaContracts.BED, "qz:vanilla", null, unit -> bed(unit, bed));
        // 库存、残余来源和实体未声明材料，不把其中 Item 或 NBT 猜成主体材料。
    }
    private static Resolution block(Unit unit, MaterialDemand.Row item, int fields, boolean air) {
        if (!unit.members.isEmpty() || unit.content.value.type != SemanticValue.Type.PROPERTIES) return Resolution.unresolved();
        Map<String, SemanticValue> values = unit.content.value.propertyValues();
        if (values.size() != fields || fields != 0 && !facing(text(unit.content, "facing"))) return Resolution.unresolved();
        if (fields == 2 && !"bottom".equals(text(unit.content, "half")) && !"top".equals(text(unit.content, "half")))
            return Resolution.unresolved();
        return air ? Resolution.empty() : item == null ? Resolution.unresolved() : Resolution.of(item);
    }
    private static Resolution bed(Unit unit, MaterialDemand.Row item) {
        if (unit.members.size() != 2 || unit.content.value.type != SemanticValue.Type.PROPERTIES
            || unit.content.value.propertyValues().size() != 1 || item == null) return Resolution.unresolved();
        Member foot = null, head = null;
        for (Member member : unit.members) {
            ContentRecord content = member.content;
            if (!ContentRecord.ENTRY.equals(content.ref.partition) || !VanillaContracts.BED.equals(content.contract)
                || content.value.type != SemanticValue.Type.PROPERTIES || content.value.propertyValues().size() != 3
                || !facing(text(content, "facing")) || !member.role.equals(text(content, "role"))) return Resolution.unresolved();
            SemanticValue occupied = content.value.propertyValues().get("occupied");
            if (occupied == null || occupied.type != SemanticValue.Type.BOOLEAN) return Resolution.unresolved();
            if (VanillaContracts.FOOT.equals(member.role)) { if (foot != null) return Resolution.unresolved(); foot = member; }
            else if (VanillaContracts.HEAD.equals(member.role)) { if (head != null) return Resolution.unresolved(); head = member; }
            else return Resolution.unresolved();
        }
        if (foot == null || head == null) return Resolution.unresolved();
        String facing = text(foot.content, "facing");
        long dx = "east".equals(facing) ? 1 : "west".equals(facing) ? -1 : 0;
        long dz = "south".equals(facing) ? 1 : "north".equals(facing) ? -1 : 0;
        if (!facing.equals(text(head.content, "facing")) || head.x - foot.x != dx || head.y != foot.y || head.z - foot.z != dz)
            return Resolution.unresolved();
        return Resolution.of(item);
    }
    private static boolean facing(String value) {
        return "north".equals(value) || "south".equals(value) || "west".equals(value) || "east".equals(value);
    }
    private static String text(ContentRecord record, String key) {
        SemanticValue value = record.value.propertyValues().get(key);
        return value != null && value.type == SemanticValue.Type.TEXT ? value.text() : null;
    }
}
