package club.heiqi.qz_architect.storage.construction;

import java.io.IOException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

import club.heiqi.qz_architect.core.construction.ConstructionData;
import club.heiqi.qz_architect.core.construction.ConstructionTargets;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.RecordRef;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.storage.binary.BodyReader;

/** 记录帧先准入解码，再逐条按解释器声明准入投影；现场工作集由施工后台独立预留。 */
public final class ConstructionPreparation {

    // 每个组成格包括Target、成员包装、Work和批列表引用；正文与解释结果另按实际保留值计费。
    public static final long TARGET_BYTES = 320;

    public ConstructionPreparation() {}

    private ConstructionData.Target pending;
    private ContentRecord outer;
    private ConstructionTargets.GroupSelection group;
    private ConstructionNeighborhood neighborhood;
    private boolean groupReady;

    long retainedBytes() {
        return neighborhood != null ? neighborhood.retainedBytes()
            : group == null ? outer == null ? 0 : recordBytes(outer) : group.retainedBytes();
    }

    public void clear() {
        if (group != null) group.close();
        group = null;
        neighborhood = null;
        outer = null;
        pending = null;
        groupReady = false;
    }

    /** 材料与施工共用帧元信息准入，适配层不绕过后台本体读取器。 */
    public ConstructionData.Prepared prepare(club.heiqi.qz_architect.core.storage.ContentReader reader,
        ConstructionData.Target candidate, long available, long structures, ConstructionData.Interpreter interpreter,
        SpatialTransform transform, long deadline) throws IOException {
        if (!(reader instanceof BodyReader)) throw new IOException("目标准备需要可声明帧上界的本体读取器");
        return prepare((BodyReader) reader, candidate, available, structures, interpreter, transform, deadline);
    }

    static final class NeedsBytes extends IOException {

        private static final long serialVersionUID = 1L;
        final long minimum;

        NeedsBytes(long minimum) {
            this.minimum = minimum;
        }
    }

    static void admit(long bytes, long available) throws NeedsBytes {
        if (bytes > available) throw new NeedsBytes(bytes);
    }

    static final class Allowance {

        static final Allowance EMPTY = new Allowance(0, 0);
        final long sources, interpretation;

        Allowance(long sources, long interpretation) {
            this.sources = sources;
            this.interpretation = interpretation;
        }

        long bytes() {
            return Math.addExact(sources, interpretation);
        }
    }

    /** 来源附件也先按正式帧预留；其真实投影规模由解释器扫描来源记录计算，不使用固定倍数。 */
    static Allowance allowance(BodyReader reader, ConstructionData.Target position, ContentRecord record,
        ConstructionData.Interpreter interpreter, long base, long available) throws IOException {
        if (interpreter == null) return Allowance.EMPTY;
        long interpretation = interpreter.interpretationBytes(record);
        if (interpretation < 0) throw new IllegalStateException("内容解释预算不能为负");
        String contract = interpreter.sourceContract(record);
        if (contract == null) {
            admit(Math.addExact(base, interpretation), available);
            return new Allowance(0, interpretation);
        }
        final long[] sourceBytes = { 0 };
        reader.attachments(position.x, position.y, position.z)
            .advanceReferences(
                Long.MAX_VALUE,
                (x, y, z, id) -> sourceBytes[0] = Math
                    .addExact(sourceBytes[0], reader.recordMemoryBytes(new RecordRef(ContentRecord.ANNEX, id))));
        admit(Math.addExact(base, Math.addExact(interpretation, sourceBytes[0])), available);
        final long[] projected = { 0 };
        reader.readAttachments(position.x, position.y, position.z, source -> {
            if (contract.equals(source.contract)) {
                long bytes = interpreter.interpretationBytes(source);
                if (bytes < 0) throw new IllegalStateException("来源解释预算不能为负");
                projected[0] = Math.addExact(projected[0], bytes);
            }
        });
        interpretation = Math.addExact(interpretation, projected[0]);
        admit(Math.addExact(base, Math.addExact(interpretation, sourceBytes[0])), available);
        return new Allowance(sourceBytes[0], interpretation);
    }

    ConstructionData.Prepared prepare(BodyReader reader, ConstructionData.Target candidate, long available,
        long targetBytes, ConstructionData.Interpreter interpreter, SpatialTransform transform, long deadline)
        throws IOException {
        long minimum = targetBytes;
        try {
            if (pending != null && (pending.x != candidate.x || pending.y != candidate.y
                || pending.z != candidate.z
                || !pending.ref.equals(candidate.ref))) throw new IllegalStateException("组成准备前沿尚未消费就切换格位");
            if (pending == null) {
                minimum = Math.addExact(reader.recordMemoryBytes(candidate.ref), targetBytes);
                admit(minimum, available);
                pending = candidate;
                outer = reader.record(candidate.ref);
                if (ContentRecord.COMPOSITE.equals(outer.ref.partition)) {
                    group = ConstructionTargets.selectGroup(reader, outer, candidate.x, candidate.y, candidate.z);
                    outer = null;
                }
            }
            if (neighborhood != null) return advanceNeighborhood(deadline, available);
            ConstructionData.Target target;
            long structures, interpretations = 0;
            if (group != null) {
                if (!groupReady) {
                    groupReady = group.advance(deadline, 512, Math.max(1, available - targetBytes));
                    minimum = Math.addExact(targetBytes, Math.max(group.minimumBytes(), group.retainedBytes()));
                    admit(minimum, available);
                    if (!groupReady) return new ConstructionData.Prepared(
                        Collections.emptyList(),
                        Math.addExact(targetBytes, group.retainedBytes()),
                        minimum);
                }
                List<ConstructionData.Target> members = group.members();
                if (members.isEmpty()) throw new IllegalStateException("组成组没有可预算的当前叶节点");
                structures = Math.multiplyExact(1L + members.size(), targetBytes);
                long base = Math.addExact(group.retainedBytes(), structures), extras = 0;
                admit(base, available);
                for (ConstructionData.Target member : members) {
                    Allowance next = allowance(
                        reader,
                        member,
                        member.content,
                        interpreter,
                        Math.addExact(base, extras),
                        available);
                    extras = Math.addExact(extras, next.bytes());
                    interpretations = Math.addExact(interpretations, next.interpretation);
                }
                minimum = Math.addExact(base, extras);
                admit(minimum, available);
                target = group.result(candidate, interpreter, transform);
            } else {
                long semantic = reader.recordMemoryBytes(candidate.ref);
                structures = targetBytes;
                Allowance root = allowance(
                    reader,
                    candidate,
                    outer,
                    interpreter,
                    Math.addExact(semantic, structures),
                    available);
                long extras = root.bytes();
                interpretations = root.interpretation;
                ConstructionData.Interpretation content = null;
                if (interpreter != null) {
                    content = ConstructionTargets
                        .interpret(reader, candidate.x, candidate.y, candidate.z, outer, interpreter, transform);
                    if (content.memoryBytes() > interpretations) throw new IllegalStateException("内容解释超过逐条声明的内存上界");
                    ConstructionData.Neighborhood rule = interpreter.neighborhood(content);
                    if (rule != null) {
                        ConstructionData.Target origin = new ConstructionData.Target(candidate.x, candidate.y,
                            candidate.z, candidate.ref, outer, Collections.emptyList(), 0, content);
                        neighborhood = new ConstructionNeighborhood(reader, origin, rule, interpreter, transform,
                            Math.addExact(Math.addExact(semantic, structures), extras), targetBytes);
                        return advanceNeighborhood(deadline, available);
                    }
                    if (content.hasCompanion) {
                        long x = Math.addExact(candidate.x, content.companionX),
                            y = Math.addExact(candidate.y, content.companionY),
                            z = Math.addExact(candidate.z, content.companionZ);
                        if (x >= 0 && y >= 0
                            && z >= 0
                            && x < reader.sizeX()
                            && y < reader.sizeY()
                            && z < reader.sizeZ()) {
                            RecordRef ref = reader.cellReference(x, y, z);
                            if (!ContentRecord.COMPOSITE.equals(ref.partition)) {
                                semantic = Math.addExact(semantic, reader.recordMemoryBytes(ref));
                                structures = Math.multiplyExact(3, targetBytes);
                                long base = Math.addExact(semantic, structures);
                                admit(Math.addExact(base, extras), available);
                                ContentRecord member = reader.record(ref);
                                ConstructionData.Target position = new ConstructionData.Target(x, y, z, ref);
                                Allowance next = allowance(
                                    reader,
                                    position,
                                    member,
                                    interpreter,
                                    Math.addExact(base, extras),
                                    available);
                                extras = Math.addExact(extras, next.bytes());
                                interpretations = Math.addExact(interpretations, next.interpretation);
                            }
                        }
                    }
                }
                minimum = Math.addExact(Math.addExact(semantic, structures), extras);
                admit(minimum, available);
                // 根解释用于组成准入后直接交给目标组装，邻格仍在全部准入后解释。
                target = ConstructionTargets.resolve(reader, candidate, outer, interpreter, transform, content);
            }
            Set<ContentRecord> records = Collections.newSetFromMap(new IdentityHashMap<ContentRecord, Boolean>());
            Set<ConstructionData.Interpretation> explained = Collections
                .newSetFromMap(new IdentityHashMap<ConstructionData.Interpretation, Boolean>());
            records.add(target.content);
            if (target.interpretation != null) explained.add(target.interpretation);
            for (ConstructionData.Target member : target.members) {
                records.add(member.content);
                if (member.interpretation != null) explained.add(member.interpretation);
            }
            long bytes = structures, explanationBytes = 0;
            for (ContentRecord record : records) bytes = Math.addExact(bytes, recordBytes(record));
            for (ConstructionData.Interpretation content : explained)
                explanationBytes = Math.addExact(explanationBytes, content.memoryBytes());
            if (explanationBytes > interpretations) throw new IllegalStateException("内容解释超过逐条声明的内存上界");
            bytes = Math.addExact(bytes, explanationBytes);
            if (bytes > available) throw new IllegalStateException("解码后目标工作集超过预留上界");
            ConstructionData.Target prepared = new ConstructionData.Target(
                target.x,
                target.y,
                target.z,
                target.ref,
                target.content,
                target.members,
                bytes,
                target.interpretation);
            clear();
            return new ConstructionData.Prepared(Collections.singletonList(prepared), bytes, minimum);
        } catch (NeedsBytes needed) {
            clear();
            return new ConstructionData.Prepared(Collections.emptyList(), 0, needed.minimum);
        } catch (IOException | RuntimeException | Error error) {
            clear();
            throw error;
        }
    }

    private ConstructionData.Prepared advanceNeighborhood(long deadline, long available) throws IOException {
        if (!neighborhood.advance(deadline, available))
            return new ConstructionData.Prepared(Collections.emptyList(), neighborhood.retainedBytes(),
                neighborhood.minimumBytes());
        ConstructionData.Prepared prepared = neighborhood.result();
        clear();
        return prepared;
    }

    static long recordBytes(ContentRecord record) {
        return Math.addExact(
            192L + 2L * (record.contract.length() + record.ref.partition.length()),
            record.value.memoryBytes());
    }
}
