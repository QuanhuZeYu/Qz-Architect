package club.heiqi.qz_architect.storage.construction;

import java.io.IOException;
import java.util.ArrayList;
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

    private final boolean includeNeighborhoods;

    public ConstructionPreparation() {
        this(true);
    }

    /** 总材料逐格计费，只关闭邻域安装配组；正式组成和声明伴随格沿共同解释。 */
    public ConstructionPreparation(boolean includeNeighborhoods) {
        this.includeNeighborhoods = includeNeighborhoods;
    }

    private ConstructionData.Target pending;
    private ContentRecord outer, companion;
    private ConstructionData.Interpretation interpretedRoot;
    private ConstructionTargets.GroupSelection group;
    private ConstructionTargets.LeafSelection companionLeaf;
    private ConstructionNeighborhood neighborhood;
    private ConstructionSource rootSource, companionSource;
    private final List<ConstructionSource> groupSources = new ArrayList<>();
    private boolean groupReady;
    private int groupSourceIndex;
    private long held;

    long retainedBytes() {
        return neighborhood == null ? held : neighborhood.retainedBytes();
    }

    public void clear() {
        if (group != null) group.close();
        if (companionLeaf != null) companionLeaf.close();
        group = null;
        companionLeaf = null;
        neighborhood = null;
        rootSource = null;
        companionSource = null;
        groupSources.clear();
        outer = null;
        companion = null;
        interpretedRoot = null;
        pending = null;
        groupReady = false;
        groupSourceIndex = 0;
        held = 0;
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

    ConstructionData.Prepared prepare(BodyReader reader, ConstructionData.Target candidate, long available,
        long targetBytes, ConstructionData.Interpreter interpreter, SpatialTransform transform, long deadline)
        throws IOException {
        try {
            if (pending != null && (pending.x != candidate.x || pending.y != candidate.y
                || pending.z != candidate.z
                || !pending.ref.equals(candidate.ref))) throw new IllegalStateException("组成准备前沿尚未消费就切换格位");
            if (pending == null) {
                admit(Math.addExact(reader.recordMemoryBytes(candidate.ref), targetBytes), available);
                pending = candidate;
                outer = reader.record(candidate.ref);
                if (ContentRecord.COMPOSITE.equals(outer.ref.partition)) {
                    group = ConstructionTargets.selectGroup(reader, outer, candidate.x, candidate.y, candidate.z);
                    outer = null;
                }
            }
            if (neighborhood != null) return advanceNeighborhood(deadline, available);
            return group == null
                ? prepareSingle(reader, candidate, available, targetBytes, interpreter, transform, deadline)
                : prepareGroup(reader, candidate, available, targetBytes, interpreter, transform, deadline);
        } catch (NeedsBytes needed) {
            clear();
            return new ConstructionData.Prepared(Collections.emptyList(), 0, needed.minimum);
        } catch (IOException | RuntimeException | Error error) {
            clear();
            throw error;
        }
    }

    private ConstructionData.Prepared prepareGroup(BodyReader reader, ConstructionData.Target candidate, long available,
        long targetBytes, ConstructionData.Interpreter interpreter, SpatialTransform transform, long deadline)
        throws IOException {
        if (!groupReady) {
            groupReady = group.advance(deadline, 512, Math.max(1, available - targetBytes));
            long minimum = Math.addExact(targetBytes, Math.max(group.minimumBytes(), group.retainedBytes()));
            admit(minimum, available);
            if (!groupReady) return holding(Math.addExact(targetBytes, group.retainedBytes()), minimum);
        }
        List<ConstructionData.Target> members = group.members();
        if (members.isEmpty()) throw new IllegalStateException("组成组没有可预算的当前叶节点");
        long structures = Math.multiplyExact(1L + members.size(), targetBytes);
        long base = Math.addExact(group.retainedBytes(), structures);
        admit(Math.addExact(base, groupSourceBytes()), available);
        while (groupSourceIndex < members.size()) {
            if (System.nanoTime() >= deadline) return holding(Math.addExact(base, groupSourceBytes()));
            ConstructionData.Target member = members.get(groupSourceIndex);
            if (groupSourceIndex == groupSources.size())
                groupSources.add(new ConstructionSource(reader, member, member.content, interpreter));
            ConstructionSource source = groupSources.get(groupSourceIndex);
            long other = Math.subtractExact(groupSourceBytes(), source.retainedBytes());
            if (!source.advance(deadline, Math.addExact(base, other), available))
                return holding(Math.addExact(base, groupSourceBytes()));
            groupSourceIndex++;
        }
        List<ContentRecord> contexts = new ArrayList<>(members.size());
        long interpretations = 0;
        for (ConstructionSource source : groupSources) {
            contexts.add(source.content());
            interpretations = Math.addExact(interpretations, source.interpretationBytes());
        }
        long minimum = Math.addExact(base, groupSourceBytes());
        return finish(group.result(candidate, interpreter, transform, contexts), structures, interpretations,
            minimum, available);
    }

    private long groupSourceBytes() {
        long bytes = 0;
        for (ConstructionSource source : groupSources) bytes = Math.addExact(bytes, source.retainedBytes());
        return bytes;
    }

    private ConstructionData.Prepared prepareSingle(BodyReader reader, ConstructionData.Target candidate,
        long available, long targetBytes, ConstructionData.Interpreter interpreter, SpatialTransform transform,
        long deadline) throws IOException {
        long semantic = reader.recordMemoryBytes(candidate.ref), structures = targetBytes;
        long base = Math.addExact(semantic, structures);
        if (rootSource == null) rootSource = new ConstructionSource(reader, candidate, outer, interpreter);
        if (!rootSource.advance(deadline, base, available))
            return holding(Math.addExact(base, rootSource.retainedBytes()));
        if (interpreter != null && interpretedRoot == null) {
            if (System.nanoTime() >= deadline) return holding(Math.addExact(base, rootSource.retainedBytes()));
            interpretedRoot = ConstructionTargets.interpret(outer, rootSource.content(), interpreter, transform);
            if (interpretedRoot.memoryBytes() > rootSource.interpretationBytes())
                throw new IllegalStateException("内容解释超过逐条声明的内存上界");
            ConstructionData.Neighborhood rule = includeNeighborhoods ? interpreter.neighborhood(interpretedRoot) : null;
            if (rule != null) {
                ConstructionData.Target origin = new ConstructionData.Target(candidate.x, candidate.y,
                    candidate.z, candidate.ref, outer, Collections.emptyList(), 0, interpretedRoot);
                neighborhood = new ConstructionNeighborhood(reader, origin, rule, interpreter, transform,
                    Math.addExact(base, rootSource.retainedBytes()), targetBytes);
                return advanceNeighborhood(deadline, available);
            }
        }
        long extras = rootSource.retainedBytes(), interpretations = rootSource.interpretationBytes();
        ConstructionData.Target adjacent = null;
        if (interpretedRoot != null && interpretedRoot.hasCompanion) {
            if (companion == null && companionLeaf == null && System.nanoTime() >= deadline)
                return holding(Math.addExact(base, extras));
            long x = Math.addExact(candidate.x, interpretedRoot.companionX),
                y = Math.addExact(candidate.y, interpretedRoot.companionY),
                z = Math.addExact(candidate.z, interpretedRoot.companionZ);
            if (x >= 0 && y >= 0 && z >= 0 && x < reader.sizeX() && y < reader.sizeY() && z < reader.sizeZ()) {
                RecordRef ref = companion == null ? reader.cellReference(x, y, z) : companion.ref;
                if (ContentRecord.COMPOSITE.equals(ref.partition)
                    && ref.equals(reader.cellReference(candidate.x, candidate.y, candidate.z))) {
                    long leafBase = Math.addExact(semantic, Math.addExact(Math.multiplyExact(3, targetBytes), extras));
                    ConstructionData.Prepared waiting = prepareCompanionLeaf(reader, ref, x, y, z, leafBase,
                        available, deadline);
                    if (waiting != null) return waiting;
                    ref = companion.ref;
                }
                if (!ContentRecord.COMPOSITE.equals(ref.partition)) {
                    semantic = Math.addExact(semantic, reader.recordMemoryBytes(ref));
                    structures = Math.multiplyExact(3, targetBytes);
                    base = Math.addExact(Math.addExact(semantic, structures), extras);
                    admit(base, available);
                    if (companion == null) {
                        companion = reader.record(ref);
                    }
                    if (companionSource == null) companionSource = new ConstructionSource(reader,
                        new ConstructionData.Target(x, y, z, ref), companion, interpreter);
                    if (!companionSource.advance(deadline, base, available))
                        return holding(Math.addExact(base, companionSource.retainedBytes()));
                    ConstructionData.Interpretation content = ConstructionTargets.interpret(companion,
                        companionSource.content(), interpreter, transform);
                    if (content.memoryBytes() > companionSource.interpretationBytes())
                        throw new IllegalStateException("伴随内容解释超过逐条声明的内存上界");
                    adjacent = new ConstructionData.Target(x, y, z, ref, companion, Collections.emptyList(), 0, content);
                    extras = Math.addExact(extras, companionSource.retainedBytes());
                    interpretations = Math.addExact(interpretations, companionSource.interpretationBytes());
                }
            }
        }
        long minimum = Math.addExact(Math.addExact(semantic, structures), extras);
        return finish(ConstructionTargets.resolve(candidate, outer, interpretedRoot, adjacent), structures,
            interpretations, minimum, available);
    }

    /** 逐叶材料只借用同一显式组的指定伴随；其他组和组外现场不会补入该叶。 */
    private ConstructionData.Prepared prepareCompanionLeaf(BodyReader reader, RecordRef ref, long x, long y, long z,
        long base, long available, long deadline) throws IOException {
        if (companionLeaf == null) {
            admit(Math.addExact(base, reader.recordMemoryBytes(ref)), available);
            companionLeaf = ConstructionTargets.selectLeaf(reader, reader.record(ref), x, y, z);
        }
        boolean ready = companionLeaf.advance(deadline, 512, Math.max(1, available - base));
        long minimum = Math.addExact(base, Math.max(companionLeaf.minimumBytes(), companionLeaf.retainedBytes()));
        admit(minimum, available);
        if (!ready) return holding(Math.addExact(base, companionLeaf.retainedBytes()), minimum);
        companion = companionLeaf.content();
        companionLeaf.close();
        companionLeaf = null;
        return null;
    }

    private ConstructionData.Prepared holding(long bytes) {
        return holding(bytes, bytes);
    }

    private ConstructionData.Prepared holding(long bytes, long minimum) {
        held = bytes;
        return new ConstructionData.Prepared(Collections.emptyList(), bytes, minimum);
    }

    private ConstructionData.Prepared finish(ConstructionData.Target target, long structures, long interpretations,
        long minimum, long available) {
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
        ConstructionData.Target prepared = new ConstructionData.Target(target.x, target.y, target.z, target.ref,
            target.content, target.members, bytes, target.interpretation);
        clear();
        return new ConstructionData.Prepared(Collections.singletonList(prepared), bytes, minimum);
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
