package club.heiqi.qz_architect.storage.construction;

import java.io.IOException;
import java.util.Collections;

import club.heiqi.qz_architect.core.construction.ConstructionData;
import club.heiqi.qz_architect.core.construction.InventoryConstruction;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.core.storage.ContentReader;

/** 正式库存投影沿共同格位准备查找所属成员，施工和材料观察共享同一归属。 */
public final class InventoryPreparation {

    private final ConstructionPreparation preparation = new ConstructionPreparation(false);
    private ConstructionData.Target candidate;
    private ConstructionData.Target owner;
    private ConstructionData.Target ready;
    private long ownerBytes;

    public long retainedBytes() {
        return ready == null ? ownerBytes : Math.addExact(ownerBytes, InventoryConstruction.workBytes(ready.content));
    }

    public ConstructionData.Prepared prepare(ContentReader reader, ContentRecord inventory,
        long x, long y, long z, long available, ConstructionData.Interpreter interpreter,
        SpatialTransform transform, long deadline) throws IOException {
        if (!InventoryConstruction.CONTRACT.equals(inventory.contract)) {
            throw new IllegalArgumentException("库存准备需要正式库存投影");
        }
        if (candidate == null) {
            if (available < ConstructionPreparation.TARGET_BYTES || System.nanoTime() >= deadline) {
                return new ConstructionData.Prepared(Collections.emptyList(), 0, ConstructionPreparation.TARGET_BYTES);
            }
            candidate = new ConstructionData.Target(x, y, z, reader.cellReference(x, y, z));
        } else if (candidate.x != x || candidate.y != y || candidate.z != z) {
            throw new IllegalStateException("库存准备尚未接收就切换所属格位");
        }
        if (owner == null) {
            ConstructionData.Prepared next = preparation.prepare(reader, candidate, available,
                ConstructionPreparation.TARGET_BYTES, interpreter, transform, deadline);
            ownerBytes = next.bytes;
            if (next.targets.isEmpty()) return next;
            // 底层成功时已转交结果并清空续态；所属成员必须由本准备器持有，避免下一片重复解释。
            owner = InventoryConstruction.ownerAt(next.targets.get(0), x, y, z);
        }
        if (ready == null) {
            long required = Math.addExact(ownerBytes, InventoryConstruction.ownedWorkBound(owner, inventory));
            if (required > available || System.nanoTime() >= deadline) {
                return new ConstructionData.Prepared(Collections.emptyList(), ownerBytes, required);
            }
            ready = InventoryConstruction.owned(owner, inventory);
        }
        long bytes = Math.addExact(ownerBytes, InventoryConstruction.workBytes(ready.content));
        if (bytes > available) {
            return new ConstructionData.Prepared(Collections.emptyList(), bytes, bytes);
        }
        return new ConstructionData.Prepared(Collections.singletonList(ready), bytes, bytes);
    }

    public void clear() {
        preparation.clear();
        candidate = null;
        owner = null;
        ready = null;
        ownerBytes = 0;
    }
}
