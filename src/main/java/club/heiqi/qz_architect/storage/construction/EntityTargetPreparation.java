package club.heiqi.qz_architect.storage.construction;

import java.io.IOException;
import java.util.Collections;
import java.util.Objects;

import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.RecordRef;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.construction.ConstructionData;
import club.heiqi.qz_architect.core.space.EntityPose;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.core.storage.ContentReader;

/** 实体准备沿当前记录、解释及近邻引用续行；同一用途固定解释器与变换。 */
public final class EntityTargetPreparation {

    // 包括准备状态、位置/姿态小型临时值和引用包装；正文、解释和比较值另行计量。
    private static final long STATE_BYTES = 4096;
    private final boolean uniqueTarget;

    public EntityTargetPreparation() { this(true); }

    /** 总需只解释每条实体的材料；实例安装和剩余材料才裁定目标唯一匹配。 */
    public EntityTargetPreparation(boolean uniqueTarget) { this.uniqueTarget = uniqueTarget; }
    private RecordRef ref, neighborRef;
    private ContentRecord record, neighbor;
    private ConstructionData.Interpretation value, neighborValue;
    private SemanticValue comparison;
    private boolean comparisonReady, scanned, duplicate;
    private double[] local;
    private long recordBound, neighborBound, interpretationBound = -1, neighborInterpretationBound = -1;
    private long structures;
    private ContentReader.EntityCursor cursor;
    private ConstructionData.Target ready;

    public long retainedBytes() {
        if (ref == null) return 0;
        if (ready != null) return Math.addExact(STATE_BYTES, ready.semanticBytes);
        long bytes = Math.addExact(STATE_BYTES, structures);
        if (record != null) bytes = Math.addExact(bytes, ConstructionPreparation.recordBytes(record));
        if (neighbor != null) bytes = Math.addExact(bytes, ConstructionPreparation.recordBytes(neighbor));
        if (value != null) bytes = Math.addExact(bytes, value.memoryBytes());
        if (neighborValue != null) bytes = Math.addExact(bytes, neighborValue.memoryBytes());
        if (comparison != null) bytes = Math.addExact(bytes, comparison.memoryBytes());
        if (cursor != null) bytes = Math.addExact(bytes, cursor.retainedBytes());
        return bytes;
    }

    /** 完成目标仍由准备器持有；消费者接收后调用 clear 转移所有权，取消和失败同样释放。 */
    public void clear() {
        if (cursor != null) cursor.close();
        cursor = null;
        ref = null;
        record = null;
        value = null;
        comparison = null;
        local = null;
        ready = null;
        clearNeighbor();
        comparisonReady = false;
        scanned = false;
        duplicate = false;
        recordBound = 0;
        interpretationBound = -1;
        structures = 0;
    }

    private void clearNeighbor() {
        neighborRef = null;
        neighbor = null;
        neighborValue = null;
        neighborBound = 0;
        neighborInterpretationBound = -1;
    }

    public ConstructionData.Prepared prepare(ContentReader reader, RecordRef candidate, long available,
        long targetBytes, ConstructionData.Interpreter interpreter, SpatialTransform transform, long deadline)
        throws IOException {
        return prepare(reader, candidate, null, available, targetBytes, interpreter, transform, deadline);
    }

    /**
     * 借用外层已准入的当前记录，首次也不重读正文。Prepared.bytes包含该共享树一次；
     * 外层与本准备器共同归同一用途拥有，合计持有量时按同一值身份计费，clear只放弃本方引用。
     */
    public ConstructionData.Prepared prepare(ContentReader reader, ContentRecord seed, long available,
        long targetBytes, ConstructionData.Interpreter interpreter, SpatialTransform transform, long deadline)
        throws IOException {
        return prepare(reader, seed.ref, seed, available, targetBytes, interpreter, transform, deadline);
    }

    private ConstructionData.Prepared prepare(ContentReader reader, RecordRef candidate, ContentRecord seed,
        long available, long targetBytes, ConstructionData.Interpreter interpreter, SpatialTransform transform,
        long deadline) throws IOException {
        Objects.requireNonNull(interpreter, "实体准备需要固定内容解释器");
        if (!ContentRecord.ENTITY.equals(candidate.partition)) throw new IllegalArgumentException("实体准备引用分区错误");
        if (available < 0 || targetBytes < 0) throw new IllegalArgumentException("实体准备额度不能为负");
        if (ref != null && (!ref.equals(candidate) || structures != targetBytes))
            throw new IllegalStateException("实体准备前沿尚未接收就切换记录或结构报价");
        if (ref == null) {
            long initial = Math.addExact(STATE_BYTES, targetBytes);
            if (seed != null) initial = Math.addExact(initial, ConstructionPreparation.recordBytes(seed));
            if (initial > available || System.nanoTime() >= deadline)
                return new ConstructionData.Prepared(Collections.emptyList(), 0,
                    Math.addExact(initial, seed == null ? ContentReader.ENTITY_METADATA_BYTES : 0));
            ref = candidate;
            structures = targetBytes;
            record = seed;
        }
        try {
            if (ready != null) return result();
            ConstructionData.Prepared waiting = prepareCurrent(reader, available, interpreter, transform, deadline);
            if (waiting != null) return waiting;
            if (!uniqueTarget) return finish(available, deadline);
            if (cursor == null && !scanned) {
                long required = Math.addExact(retainedBytes(), ContentReader.ENTITY_METADATA_BYTES);
                if (required > available || System.nanoTime() >= deadline) return holding(required);
                // 合法极值由准备器统一裁盒；浮点加法无进展时至少覆盖本坐标的下一可表示值。
                cursor = reader.entityReferences(lower(local[0]), lower(local[1]), lower(local[2]),
                    upper(local[0], reader.sizeX()), upper(local[1], reader.sizeY()), upper(local[2], reader.sizeZ()));
            }
            while ((!scanned || neighborRef != null) && !duplicate) {
                if (neighborRef != null) {
                    waiting = prepareNeighbor(reader, available, interpreter, transform, deadline);
                    if (waiting != null) return waiting;
                    if (duplicate) break;
                } else {
                    long required = Math.addExact(retainedBytes(), cursor.workspaceBytes());
                    if (required > available || System.nanoTime() >= deadline) return holding(required);
                    scanned = cursor.advance(1, deadline, other -> {
                        if (other.ref.id < ref.id && samePosition(other.x, other.y, other.z)) neighborRef = other.ref;
                    });
                }
            }
            return finish(available, deadline);
        } catch (IOException | RuntimeException | Error error) {
            clear();
            throw error;
        }
    }

    private ConstructionData.Prepared prepareCurrent(ContentReader reader, long available,
        ConstructionData.Interpreter interpreter, SpatialTransform transform, long deadline) throws IOException {
        if (record == null) {
            if (recordBound == 0) {
                long required = Math.addExact(retainedBytes(), ContentReader.ENTITY_METADATA_BYTES);
                if (required > available || System.nanoTime() >= deadline) return holding(required);
                recordBound = reader.recordMemoryBytes(ref);
            }
            long required = Math.addExact(retainedBytes(), recordBound);
            if (required > available || System.nanoTime() >= deadline) return holding(required);
            record = reader.record(ref);
            if (ConstructionPreparation.recordBytes(record) > recordBound)
                throw new IllegalStateException("实体正文超过声明上界");
        }
        if (local == null) {
            local = EntityPose.position(EntityPose.fromRecord(record.value));
            if (local[0] < 0 || local[1] < 0 || local[2] < 0
                || local[0] >= reader.sizeX() || local[1] >= reader.sizeY() || local[2] >= reader.sizeZ())
                throw new IOException("实体准备位置越界");
        }
        if (value == null) {
            if (interpretationBound < 0) interpretationBound = quote(interpreter, record);
            long required = Math.addExact(retainedBytes(), interpretationBound);
            if (required > available || System.nanoTime() >= deadline) return holding(required);
            value = interpreter.interpret(record, transform);
            if (value.memoryBytes() > interpretationBound) throw new IllegalStateException("实体解释超过声明上界");
        }
        if (uniqueTarget && !comparisonReady) {
            long required = Math.addExact(retainedBytes(), comparisonBytes(value));
            if (required > available || System.nanoTime() >= deadline) return holding(required);
            comparison = value.comparisonState();
            comparisonReady = true;
        }
        return null;
    }

    private ConstructionData.Prepared prepareNeighbor(ContentReader reader, long available,
        ConstructionData.Interpreter interpreter, SpatialTransform transform, long deadline) throws IOException {
        if (neighbor == null) {
            if (neighborBound == 0) {
                long required = Math.addExact(retainedBytes(), ContentReader.ENTITY_METADATA_BYTES);
                if (required > available || System.nanoTime() >= deadline) return holding(required);
                neighborBound = reader.recordMemoryBytes(neighborRef);
            }
            long required = Math.addExact(retainedBytes(), neighborBound);
            if (required > available || System.nanoTime() >= deadline) return holding(required);
            neighbor = reader.record(neighborRef);
            if (ConstructionPreparation.recordBytes(neighbor) > neighborBound)
                throw new IllegalStateException("实体邻居正文超过声明上界");
            double[] point = EntityPose.position(EntityPose.fromRecord(neighbor.value));
            if (!samePosition(point[0], point[1], point[2])) { clearNeighbor(); return null; }
        }
        if (neighborValue == null) {
            if (neighborInterpretationBound < 0) neighborInterpretationBound = quote(interpreter, neighbor);
            long required = Math.addExact(retainedBytes(), neighborInterpretationBound);
            if (required > available || System.nanoTime() >= deadline) return holding(required);
            neighborValue = interpreter.interpret(neighbor, transform);
            if (neighborValue.memoryBytes() > neighborInterpretationBound)
                throw new IllegalStateException("实体邻居解释超过声明上界");
        }
        if (neighborValue.identity.equals(value.identity)) {
            long required = Math.addExact(retainedBytes(), comparisonBytes(neighborValue));
            if (required > available || System.nanoTime() >= deadline) return holding(required);
            duplicate = Objects.equals(neighborValue.comparisonState(), comparison);
        }
        clearNeighbor();
        return null;
    }

    private ConstructionData.Prepared finish(long available, long deadline) {
        long required = Math.addExact(retainedBytes(), duplicate ? Math.addExact(value.memoryBytes(), 1024) : 0);
        if (required > available || System.nanoTime() >= deadline) return holding(required);
        if (duplicate) value = new ConstructionData.Interpretation(value.identity, value.state, false,
            value.materials, value.returned, value.role, null, false, "同一实体目标重复，保留现场且不共享现场满足",
            value.localState, value.localBasis(), value.components, value.relations, false);
        long bytes = Math.addExact(structures, Math.addExact(ConstructionPreparation.recordBytes(record), value.memoryBytes()));
        ready = new ConstructionData.Target((long) Math.floor(local[0]), (long) Math.floor(local[1]),
            (long) Math.floor(local[2]), ref, record, Collections.emptyList(), bytes, value);
        comparison = null;
        if (cursor != null) cursor.close();
        cursor = null;
        return result();
    }

    private ConstructionData.Prepared result() {
        long bytes = retainedBytes();
        return new ConstructionData.Prepared(Collections.singletonList(ready), bytes, bytes);
    }

    private ConstructionData.Prepared holding(long minimum) {
        long bytes = retainedBytes();
        return new ConstructionData.Prepared(Collections.emptyList(), bytes, Math.max(bytes, minimum));
    }

    private static long quote(ConstructionData.Interpreter interpreter, ContentRecord content) throws IOException {
        long bytes = interpreter.interpretationBytes(content);
        if (bytes < 0) throw new IllegalStateException("实体解释预算不能为负");
        return bytes;
    }

    private static long comparisonBytes(ConstructionData.Interpretation value) {
        return value.state == null ? 0 : Math.addExact(1024, Math.multiplyExact(4, value.state.memoryBytes()));
    }

    private boolean samePosition(double x, double y, double z) {
        return Double.doubleToLongBits(x) == Double.doubleToLongBits(local[0])
            && Double.doubleToLongBits(y) == Double.doubleToLongBits(local[1])
            && Double.doubleToLongBits(z) == Double.doubleToLongBits(local[2]);
    }

    private static double lower(double value) { return Math.max(0, value - .001); }

    private static double upper(double value, long size) {
        return Math.min(size, Math.max(value + .001, Math.nextUp(value)));
    }
}
