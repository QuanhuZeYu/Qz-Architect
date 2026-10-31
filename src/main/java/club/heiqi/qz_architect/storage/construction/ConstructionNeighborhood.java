package club.heiqi.qz_architect.storage.construction;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import club.heiqi.qz_architect.core.construction.ConstructionData;
import club.heiqi.qz_architect.core.construction.ConstructionTargets;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.RecordRef;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.storage.binary.BodyReader;

/** 邻域记录逐项先准入后解码；软期限保留当前位置，结果仅保留动作实际成员。 */
final class ConstructionNeighborhood {

    private final BodyReader reader;
    private final ConstructionData.Target origin;
    private final ConstructionData.Neighborhood rule;
    private final ConstructionData.Interpreter interpreter;
    private final SpatialTransform transform;
    private final long targetBytes;
    private final List<ConstructionData.Target> neighbors = new ArrayList<>();
    private long held, minimum, pendingBase;
    private ContentRecord pendingRecord;
    private ConstructionData.Target pendingPosition;
    private ConstructionSource source;
    private int index;

    ConstructionNeighborhood(BodyReader reader, ConstructionData.Target origin, ConstructionData.Neighborhood rule,
        ConstructionData.Interpreter interpreter, SpatialTransform transform, long held, long targetBytes) {
        this.reader = reader;
        this.origin = origin;
        this.rule = rule;
        this.interpreter = interpreter;
        this.transform = transform;
        this.held = held;
        this.targetBytes = targetBytes;
        minimum = held;
    }

    boolean advance(long deadline, long available) throws IOException {
        ConstructionPreparation.admit(retainedBytes(), available);
        while (index < rule.size() && System.nanoTime() < deadline) {
            long x = Math.addExact(origin.x, rule.offset(index, 0)),
                y = Math.addExact(origin.y, rule.offset(index, 1)),
                z = Math.addExact(origin.z, rule.offset(index, 2));
            if (x < 0 || y < 0 || z < 0 || x >= reader.sizeX() || y >= reader.sizeY() || z >= reader.sizeZ()) {
                index++;
                continue;
            }
            if (source == null) {
                RecordRef ref = reader.cellReference(x, y, z);
                if (ContentRecord.COMPOSITE.equals(ref.partition)) {
                    index++;
                    continue;
                }
                pendingBase = Math.addExact(held, Math.addExact(reader.recordMemoryBytes(ref), targetBytes));
                ConstructionPreparation.admit(pendingBase, available);
                pendingRecord = reader.record(ref);
                pendingPosition = new ConstructionData.Target(x, y, z, ref);
                source = new ConstructionSource(reader, pendingPosition, pendingRecord, interpreter);
            }
            if (!source.advance(deadline, pendingBase, available)) {
                minimum = retainedBytes();
                return false;
            }
            ConstructionData.Interpretation interpretation = ConstructionTargets.interpret(pendingRecord,
                source.content(), interpreter, transform);
            if (interpretation.memoryBytes() > source.interpretationBytes())
                throw new IllegalStateException("邻域内容解释超过声明的内存上界");
            neighbors.add(new ConstructionData.Target(x, y, z, pendingPosition.ref, pendingRecord,
                Collections.emptyList(), 0, interpretation));
            held = Math.addExact(pendingBase, source.retainedBytes());
            minimum = held;
            source = null;
            pendingRecord = null;
            pendingPosition = null;
            index++;
        }
        return index == rule.size();
    }

    long retainedBytes() {
        return source == null ? held : Math.addExact(pendingBase, source.retainedBytes());
    }

    long minimumBytes() {
        return minimum;
    }

    ConstructionData.Prepared result() {
        ConstructionData.Target selected = rule.select(origin, neighbors, transform);
        List<ConstructionData.Target> members = selected.members.isEmpty()
            ? Collections.singletonList(selected) : selected.members;
        long bytes = targetBytes;
        for (ConstructionData.Target member : members) {
            if (member != selected) bytes = Math.addExact(bytes, targetBytes);
            bytes = Math.addExact(bytes, ConstructionPreparation.recordBytes(member.content));
            bytes = Math.addExact(bytes, member.interpretation.memoryBytes());
        }
        ConstructionData.Target prepared = new ConstructionData.Target(selected.x, selected.y, selected.z,
            selected.ref, selected.content, selected.members, bytes, selected.interpretation);
        return new ConstructionData.Prepared(Collections.singletonList(prepared), bytes, Math.max(held, bytes));
    }
}
