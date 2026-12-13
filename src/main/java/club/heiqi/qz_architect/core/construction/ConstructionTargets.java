package club.heiqi.qz_architect.core.construction;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.core.storage.ContentReader;

/** 正式组合与来源邻格共享内容的组成声明；只关联实际捕获格位，不补造选区外成员。 */
public final class ConstructionTargets {

    public static final int MAX_MEMBERS = 64;

    private ConstructionTargets() {}

    public static LeafSelection selectLeaf(ContentReader reader, ContentRecord root, long x, long y, long z) {
        return new LeafSelection(reader, root, x, y, z);
    }

    /** 与共同组成游标共用递归、预算与环检测；完整遍历后才确认单个正式叶节点。 */
    public static final class LeafSelection implements AutoCloseable {

        private final club.heiqi.qz_architect.core.content.ContentSemantics.Cursor cursor;
        private final long x, y, z;
        private ContentRecord selected;
        private boolean complete;
        private long selectedBytes;

        LeafSelection(ContentReader reader, ContentRecord root, long x, long y, long z) {
            cursor = club.heiqi.qz_architect.core.content.ContentSemantics.snapshot()
                .components(reader, root, component -> component.x == x && component.y == y && component.z == z);
            this.x = x;
            this.y = y;
            this.z = z;
            if (!ContentRecord.COMPOSITE.equals(root.ref.partition)) {
                selected = root;
                selectedBytes = recordBytes(root);
            }
        }

        public boolean advance(long deadline, int maximum, long availableBytes) throws IOException {
            if (complete) return true;
            complete = cursor.advance(deadline, maximum, availableBytes, (component, record) -> {
                if (!ContentRecord.COMPOSITE.equals(record.ref.partition) && component.x == x
                    && component.y == y
                    && component.z == z) {
                    if (selected != null && selected != record) throw new IOException("组合重复格位");
                    selected = record;
                    selectedBytes = recordBytes(record);
                }
            });
            if (complete && selected == null) throw new IOException("组合未声明当前格位");
            return complete;
        }

        public long minimumBytes() {
            return Math.addExact(selectedBytes, cursor.minimumBytes());
        }

        public long retainedBytes() {
            return Math.addExact(selectedBytes, cursor.retainedBytes());
        }

        private static long recordBytes(ContentRecord record) {
            return Math.addExact(
                128L + record.contract.length() * 2L + record.ref.partition.length() * 2L,
                record.value.memoryBytes());
        }

        public ContentRecord content() {
            if (!complete) throw new IllegalStateException("组成叶节点选择尚未完成");
            return selected;
        }

        @Override
        public void close() {
            cursor.close();
            selected = null;
            selectedBytes = 0;
        }
    }

    public static GroupSelection selectGroup(ContentReader reader, ContentRecord root, long x, long y, long z) {
        return new GroupSelection(reader, root, x, y, z);
    }

    /** 只保留当前动作容量内的正式叶；超过动作容量仍完整保留当前格语义。 */
    public static final class GroupSelection implements AutoCloseable {

        private final ContentReader reader;
        private final club.heiqi.qz_architect.core.content.ContentSemantics.Cursor cursor;
        private final long x, y, z;
        private final List<ConstructionData.Target> members = new ArrayList<>();
        private ConstructionData.Target current;
        private boolean complete, limited;
        private long held;
        private int leaves;

        GroupSelection(ContentReader reader, ContentRecord root, long x, long y, long z) {
            this.reader = reader;
            this.x = x;
            this.y = y;
            this.z = z;
            cursor = club.heiqi.qz_architect.core.content.ContentSemantics.snapshot()
                .components(
                    reader,
                    root,
                    component -> !limited || component.x == x && component.y == y && component.z == z);
        }

        public boolean advance(long deadline, int maximum, long availableBytes) throws IOException {
            for (int step = 0; !complete && step < maximum && System.nanoTime() < deadline; step++) {
                if (held > availableBytes) return false;
                complete = cursor.advance(deadline, 1, availableBytes - held, (component, record) -> {
                    if (ContentRecord.COMPOSITE.equals(record.ref.partition)) return;
                    ConstructionData.Target target = new ConstructionData.Target(
                        component.x,
                        component.y,
                        component.z,
                        record.ref,
                        record,
                        Collections.emptyList());
                    if (component.x == x && component.y == y && component.z == z) {
                        if (current != null) throw new IOException("组合重复格位");
                        current = target;
                        if (limited) held = retained(record);
                    }
                    leaves++;
                    if (!limited && leaves <= MAX_MEMBERS) {
                        members.add(target);
                        held = Math.addExact(held, retained(record));
                    } else if (!limited) {
                        limited = true;
                        members.clear();
                        held = current == null ? 0 : retained(current.content);
                    }
                });
                if (!complete && cursor.minimumBytes() > availableBytes - held) return false;
            }
            if (complete && current == null) throw new IOException("组合未声明当前格位");
            return complete;
        }

        public long minimumBytes() {
            return Math.addExact(held, cursor.minimumBytes());
        }

        public long retainedBytes() {
            return Math.addExact(held, cursor.retainedBytes());
        }

        public List<ConstructionData.Target> members() {
            if (!complete) throw new IllegalStateException("组成组选择尚未完成");
            return limited ? Collections.singletonList(current) : Collections.unmodifiableList(members);
        }

        public boolean limited() {
            return limited;
        }

        public ConstructionData.Target result(ConstructionData.Target position,
            ConstructionData.Interpreter interpreter, SpatialTransform transform) throws IOException {
            return result(position, interpreter, transform, null);
        }

        /** 预算准备方可交付按 members 顺序解析的来源；核心只消费正式内容，不再查询附件。 */
        public ConstructionData.Target result(ConstructionData.Target position,
            ConstructionData.Interpreter interpreter, SpatialTransform transform, List<ContentRecord> sources)
            throws IOException {
            if (!complete) throw new IllegalStateException("组成组选择尚未完成");
            if (sources != null && sources.size() != members().size())
                throw new IllegalArgumentException("组成来源数量与实际成员不符");
            List<ConstructionData.Target> explained = new ArrayList<>();
            ConstructionData.Target selected = null;
            if (!limited) for (int i = 0; i < members.size(); i++) {
                ConstructionData.Target member = members.get(i);
                ConstructionData.Target target = sources == null
                    ? target(reader, member.x, member.y, member.z, member.content, interpreter, transform,
                        Collections.emptyList())
                    : target(member.x, member.y, member.z, member.content, sources.get(i), interpreter, transform);
                explained.add(target);
                if (member == current) selected = target;
            }
            if (selected == null) selected = sources == null
                ? target(reader, x, y, z, current.content, interpreter, transform, Collections.emptyList())
                : target(x, y, z, current.content, sources.get(0), interpreter, transform);
            ConstructionData.Interpretation content = selected.interpretation;
            if (limited && content != null) {
                content = content.withProblem("该组成超过当前宿主单次动作工作集，需分组施工");
            }
            for (ConstructionData.Target member : explained) {
                if (member.interpretation == null || member.interpretation.pairing == null) continue;
                if (explained.size() == 2 && content != null && content.pairing != null) {
                    ConstructionData.Target peer = explained.get(0) == selected ? explained.get(1) : explained.get(0);
                    return resolve(position, selected.content, content, peer);
                }
                if (content != null) content = content.withProblem("独立配对内容不能拆入其他安装组");
                explained = Collections.emptyList();
                break;
            }
            return new ConstructionData.Target(x, y, z, position.ref, current.content, explained, 0, content);
        }

        private static long retained(ContentRecord record) {
            return Math.addExact(
                448L + record.contract.length() * 2L + record.ref.partition.length() * 2L,
                record.value.memoryBytes());
        }

        @Override
        public void close() {
            cursor.close();
            members.clear();
            current = null;
            held = 0;
        }
    }

    public static ConstructionData.Target resolve(ContentReader reader, ConstructionData.Target position)
        throws IOException {
        return resolve(reader, position, reader.record(position.ref));
    }

    public static ConstructionData.Target resolve(ContentReader reader, ConstructionData.Target position,
        ContentRecord record) throws IOException {
        return resolve(reader, position, record, null, SpatialTransform.identity(1, 1, 1));
    }

    public static ConstructionData.Target resolve(ContentReader reader, ConstructionData.Target position,
        ContentRecord record, ConstructionData.Interpreter interpreter, SpatialTransform transform) throws IOException {
        return resolve(reader, position, record, interpreter, transform, null);
    }

    /** 已解释根只在当前准备步骤内复用；调用方保证记录、来源上下文与变换一致，null 时沿原路径解释。 */
    public static ConstructionData.Target resolve(ContentReader reader, ConstructionData.Target position,
        ContentRecord record, ConstructionData.Interpreter interpreter, SpatialTransform transform,
        ConstructionData.Interpretation interpretedRoot) throws IOException {
        if (record.ref.partition.equals(ContentRecord.COMPOSITE)) {
            try (GroupSelection selection = selectGroup(reader, record, position.x, position.y, position.z)) {
                while (!selection.advance(Long.MAX_VALUE, 512, Long.MAX_VALUE)) {}
                return selection.result(position, interpreter, transform);
            }
        }
        ConstructionData.Interpretation content = interpretedRoot;
        if (content == null && interpreter != null)
            content = interpret(reader, position.x, position.y, position.z, record, interpreter, transform);
        if (content == null || !content.hasCompanion) return resolve(position, record, content, null);
        long x = Math.addExact(position.x, content.companionX), y = Math.addExact(position.y, content.companionY),
            z = Math.addExact(position.z, content.companionZ);
        if (x < 0 || y < 0 || z < 0 || x >= reader.sizeX() || y >= reader.sizeY() || z >= reader.sizeZ())
            return resolve(position, record, content, null);
        final ContentRecord[] adjacent = { null };
        reader.readCells(x, y, z, x, y, z, (cx, cy, cz, value) -> adjacent[0] = value);
        if (adjacent[0] == null || ContentRecord.COMPOSITE.equals(adjacent[0].ref.partition))
            return resolve(position, record, content, null);
        return resolve(position, record, content,
            target(reader, x, y, z, adjacent[0], interpreter, transform, Collections.emptyList()));
    }

    /** 记录、来源与解释已由准备方准入；这里只组装实际捕获成员。 */
    public static ConstructionData.Target resolve(ConstructionData.Target position, ContentRecord record,
        ConstructionData.Interpretation content, ConstructionData.Target companion) {
        if (content != null && content.pairing != null) {
            if (companion == null || !content.matchesCompanion(companion.interpretation,
                companion.x - position.x, companion.y - position.y, companion.z - position.z)) {
                content = content.withProblem("配对内容缺少相互指认的实际成员");
                companion = null;
            } else {
                // 两侧同时从未绑定的目标取值，避免先写一侧改变另一侧的查找依据。
                ConstructionData.Interpretation peer = companion.interpretation;
                companion = new ConstructionData.Target(companion.x, companion.y, companion.z, companion.ref,
                    companion.content, Collections.emptyList(), 0, peer.bind(content));
                content = content.bind(peer);
            }
        }
        ConstructionData.Target current = new ConstructionData.Target(position.x, position.y, position.z,
            record.ref, record, Collections.emptyList(), 0, content);
        if (companion == null) return current;
        List<ConstructionData.Target> members = new ArrayList<>();
        members.add(current);
        members.add(companion);
        return new ConstructionData.Target(position.x, position.y, position.z, position.ref, record, members, 0, content);
    }

    private static ConstructionData.Target target(ContentReader reader, long x, long y, long z, ContentRecord record,
        ConstructionData.Interpreter interpreter, SpatialTransform transform, List<ConstructionData.Target> members)
        throws IOException {
        return new ConstructionData.Target(
            x,
            y,
            z,
            record.ref,
            record,
            members,
            0,
            interpreter == null ? null : interpret(reader, x, y, z, record, interpreter, transform));
    }

    private static ConstructionData.Target target(long x, long y, long z, ContentRecord record, ContentRecord source,
        ConstructionData.Interpreter interpreter, SpatialTransform transform) throws IOException {
        return new ConstructionData.Target(x, y, z, record.ref, record, Collections.emptyList(), 0,
            interpreter == null ? null : interpret(record, source, interpreter, transform));
    }

    /** 已解析来源沿原解释器消费；没有来源依赖时保持独立正式语义入口。 */
    public static ConstructionData.Interpretation interpret(ContentRecord record, ContentRecord source,
        ConstructionData.Interpreter interpreter, SpatialTransform transform) throws IOException {
        return interpreter.sourceContract(record) == null ? interpreter.interpret(record, transform)
            : interpreter.interpret(record, source, transform);
    }

    /** 只有内容声明需要来源时才查询附件；平台包装与白名单仍由解释提供者裁决。 */
    public static ConstructionData.Interpretation interpret(ContentReader reader, long x, long y, long z,
        ContentRecord record, ConstructionData.Interpreter interpreter, SpatialTransform transform) throws IOException {
        String contract = interpreter.sourceContract(record);
        if (contract == null) return interpreter.interpret(record, transform);
        final ContentRecord[] source = { null };
        reader.readAttachments(x, y, z, attachment -> {
            if (contract.equals(attachment.contract)) {
                if (source[0] != null) throw new IOException("共同内容存在重复来源附件");
                source[0] = attachment;
            }
        });
        return interpreter.interpret(record, source[0], transform);
    }
}
