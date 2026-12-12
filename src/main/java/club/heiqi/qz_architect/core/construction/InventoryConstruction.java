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
        InlineContents contents = selectInline(target);
        return contents == null ? null : contents.record();
    }

    /** 只选取既有字段引用；需要事前准入的调用方先报价，再生成施工记录。 */
    public static InlineContents selectInline(Target target) {
        if (target.interpretation == null) return null;
        SemanticValue state = target.interpretation.state, inventory = inventory(state);
        SemanticValue recordItem = SemanticFields.get(state, "record_item");
        return inventory == null && recordItem == null ? null : new InlineContents(target, inventory, recordItem);
    }

    public static final class InlineContents {
        private final Target owner;
        private final SemanticValue inventory, recordItem;

        private InlineContents(Target owner, SemanticValue inventory, SemanticValue recordItem) {
            this.owner = owner;
            this.inventory = inventory;
            this.recordItem = recordItem;
        }

        /** 事前准入沿用保守包装上界；准入后的计账以实际记录为准。 */
        public long workBound() {
            long value = 2048L + 2L * owner.interpretation.identity.length();
            if (inventory != null) value = Math.addExact(value, inventory.memoryBytes());
            if (recordItem != null) value = Math.addExact(value, recordItem.memoryBytes());
            return workBytes(value);
        }

        public ContentRecord record() {
            SemanticValue value = SemanticValue.properties(
                SemanticValue.property("owner", SemanticValue.text(owner.interpretation.identity)));
            if (inventory != null) value = SemanticFields.with(value, "inventory", inventory);
            if (recordItem != null) value = SemanticFields.with(value, "record_item", recordItem);
            return new ContentRecord(ContentRecord.ENTITY.equals(owner.ref.partition) ? owner.ref
                : new RecordRef(ContentRecord.ANNEX, owner.ref.id), CONTRACT, value);
        }
    }

    public static Target target(Target owner, ContentRecord record) {
        return new Target(owner.x, owner.y, owner.z, record.ref, record, Collections.emptyList(),
            record.value.memoryBytes(), owner.interpretation);
    }

    /** 组成准备可能返回主成员；库存始终属于附件实际捕获的格位。 */
    public static Target ownerAt(Target target, long x, long y, long z) {
        if (target.x == x && target.y == y && target.z == z) return target;
        for (Target member : target.members) {
            if (member.x == x && member.y == y && member.z == z) return member;
        }
        throw new IllegalStateException("库存解释丢失来源格位");
    }

    public static Target owned(Target owner, ContentRecord inventory) {
        if (!CONTRACT.equals(inventory.contract)) {
            throw new IllegalArgumentException("库存所属准备只接受正式库存投影");
        }
        String identity = owner.interpretation == null ? owner.content.contract : owner.interpretation.identity;
        ContentRecord content = new ContentRecord(inventory.ref, CONTRACT,
            SemanticFields.with(inventory.value, "owner", SemanticValue.text(identity)));
        return target(owner, content);
    }

    public static long ownedWorkBound(Target owner, ContentRecord inventory) {
        String identity = owner.interpretation == null ? owner.content.contract : owner.interpretation.identity;
        long valueBytes = Math.addExact(inventory.value.memoryBytes(), 2048L + 2L * identity.length());
        return workBytes(valueBytes);
    }

    /** 一格库存工作集包括目标、两次现场快照、规范化物品及动作回执。 */
    public static long workBytes(ContentRecord record) {
        return workBytes(record.value.memoryBytes());
    }

    private static long workBytes(long valueBytes) {
        return Math.addExact(4096L, Math.multiplyExact(valueBytes, 12L));
    }
}
