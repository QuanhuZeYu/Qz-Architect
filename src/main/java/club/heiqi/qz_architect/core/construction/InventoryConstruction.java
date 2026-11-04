package club.heiqi.qz_architect.core.construction;

import java.util.Collections;

import club.heiqi.qz_architect.core.construction.ConstructionData.Target;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.RecordRef;
import club.heiqi.qz_architect.core.content.SemanticFields;
import club.heiqi.qz_architect.core.content.SemanticValue;

/** 库存内容是独立施工单元；箱子附件与主体内嵌库存共用同一权威选择。 */
public final class InventoryConstruction {
    public static final String CONTRACT = "qz:construction_inventory";
    private InventoryConstruction() {}

    public static SemanticValue inventory(SemanticValue state) {
        SemanticValue inventory = SemanticFields.get(state, "inventory");
        if (inventory != null) return inventory;
        return SemanticFields.flag(state, "inventory_external") ? null
            : SemanticFields.get(state, "ordinary_inventory");
    }

    public static ContentRecord inline(Target target) {
        if (target.interpretation == null) return null;
        SemanticValue state = target.interpretation.state, inventory = inventory(state);
        SemanticValue record = SemanticFields.get(state, "record_item");
        if (inventory == null && record == null) return null;
        SemanticValue value = SemanticValue.properties(
            SemanticValue.property("owner", SemanticValue.text(target.interpretation.identity)));
        if (inventory != null) value = SemanticFields.with(value, "inventory", inventory);
        if (record != null) value = SemanticFields.with(value, "record_item", record);
        return new ContentRecord(ContentRecord.ENTITY.equals(target.ref.partition) ? target.ref
            : new RecordRef(ContentRecord.ANNEX, target.ref.id), CONTRACT, value);
    }

    public static Target target(Target owner, ContentRecord record) {
        return new Target(owner.x, owner.y, owner.z, record.ref, record, Collections.emptyList(),
            record.value.memoryBytes(), owner.interpretation);
    }

    /** 一格库存工作集包括目标、两次现场快照、规范化物品及动作回执。 */
    public static long workBytes(ContentRecord record) {
        return Math.addExact(4096L, Math.multiplyExact(record.value.memoryBytes(), 12L));
    }
}
