package club.heiqi.qz_architect.client;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;

import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.ContentSemantics;
import club.heiqi.qz_architect.core.content.RecordRef;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.library.SharedContentAccess;
import club.heiqi.qz_architect.core.storage.ContentReader;

/** 一个来源分区共享一次组合投影；只读所需 leaf，安装动作的成员上限不参与预览。 */
final class PreviewComposites implements AutoCloseable {

    static final long MAX_BYTES = 64L * 1024 * 1024;
    private final SharedContentAccess.Lease lease;
    private final PreviewPart.Key part;
    private final ContentSemantics semantics;
    private final BooleanSupplier active;
    private final Map<PreviewPart.Key, ContentRecord> cells = new LinkedHashMap<>();
    private final Map<PreviewPart.Key, String> problems = new HashMap<>();
    private final List<Group> groups = new ArrayList<>();
    private final Map<RecordRef, Group> byRef = new HashMap<>();
    private final Map<RecordRef, ContentRecord> records = new HashMap<>();
    private final Map<RecordRef, String> recordProblems = new HashMap<>();
    private boolean initialized, scanned;
    private int index;
    private long selectedBytes, rawBytes, minX, minY, minZ, maxX, maxY, maxZ, nextX, nextY, nextZ;

    PreviewComposites(SharedContentAccess.Lease lease, PreviewPart.Key part, ContentSemantics semantics,
        BooleanSupplier active) {
        this.lease = lease;
        this.part = part;
        this.semantics = semantics;
        this.active = active;
    }

    boolean advance(long deadline) throws IOException {
        check();
        return lease.read(reader -> {
            if (!initialized) {
                long x = part.x * PreviewPart.EDGE, y = part.y * PreviewPart.EDGE, z = part.z * PreviewPart.EDGE;
                long ex = x + Math.min(PreviewPart.EDGE, reader.sizeX() - x) - 1;
                long ey = y + Math.min(PreviewPart.EDGE, reader.sizeY() - y) - 1;
                long ez = z + Math.min(PreviewPart.EDGE, reader.sizeZ() - z) - 1;
                minX = Math.max(0, x - 2);
                minY = Math.max(0, y - 2);
                minZ = Math.max(0, z - 2);
                maxX = Math.min(reader.sizeX() - 1, ex + 2);
                maxY = Math.min(reader.sizeY() - 1, ey + 2);
                maxZ = Math.min(reader.sizeZ() - 1, ez + 2);
                nextX = minX;
                nextY = minY;
                nextZ = minZ;
                initialized = true;
            }
            // 正文缓存不包含 COMPOSITE；先读精确引用并在本局部去重，避免逐格解码大 root。
            while (!scanned && System.nanoTime() < deadline) {
                check();
                PreviewPart.Key key = new PreviewPart.Key(nextX, nextY, nextZ);
                RecordRef ref = reader.cellReference(nextX, nextY, nextZ);
                if (ref == null) throw new IOException("预览实际格位缺少内容引用：" + key);
                ContentRecord record = records.get(ref);
                if (record == null) {
                    long declared = reader.recordMemoryBytes(ref);
                    if (declared > MAX_BYTES - rawBytes) {
                        record = new ContentRecord(ref, "qz:preview-capacity", SemanticValue.properties());
                        recordProblems.put(ref, "来源外观超过当前临时工作集容量；正文及语义仍保留");
                    } else {
                        record = reader.record(ref);
                        rawBytes = Math.addExact(
                            rawBytes,
                            Math.addExact(192L + record.contract.length() * 2L, record.value.memoryBytes()));
                    }
                    records.put(ref, record);
                }
                cells.put(key, record);
                String problem = recordProblems.get(ref);
                if (problem != null) problems.put(key, problem);
                else if (ContentRecord.COMPOSITE.equals(record.ref.partition)) {
                    Group group = byRef.get(ref);
                    if (group == null) {
                        group = new Group(record);
                        byRef.put(ref, group);
                        groups.add(group);
                    }
                    group.wanted.add(key);
                }
                if (nextZ < maxZ) nextZ++;
                else {
                    nextZ = minZ;
                    if (nextY < maxY) nextY++;
                    else {
                        nextY = minY;
                        if (nextX < maxX) nextX++;
                        else scanned = true;
                    }
                }
            }
            if (!scanned) return false;
            while (index < groups.size() && System.nanoTime() < deadline) {
                check();
                Group group = groups.get(index);
                if (group.cursor == null) group.cursor = semantics.components(
                    reader,
                    group.root,
                    component -> group.wanted.contains(new PreviewPart.Key(component.x, component.y, component.z)));
                boolean complete;
                try {
                    complete = group.cursor.advance(deadline, 256, MAX_BYTES, (component, record) -> {
                        check();
                        if (ContentRecord.COMPOSITE.equals(record.ref.partition)) return;
                        PreviewPart.Key key = new PreviewPart.Key(component.x, component.y, component.z);
                        if (!group.wanted.contains(key)) return;
                        if (!group.found.add(key)) throw new IOException("组合声明重复实际格位：" + key);
                        long bytes = Math.addExact(192L, record.value.memoryBytes());
                        if (Math.addExact(selectedBytes, bytes) > MAX_BYTES) throw new Capacity();
                        selectedBytes += bytes;
                        group.bytes += bytes;
                        cells.put(key, record);
                    });
                } catch (Capacity full) {
                    limited(group);
                    continue;
                }
                if (group.cursor.minimumBytes() > MAX_BYTES) {
                    limited(group);
                    continue;
                }
                // 目标坐标已经齐全即可交付，不继续扫描远端组成。
                if (group.found.size() == group.wanted.size()) complete = true;
                if (complete) {
                    if (group.found.size() != group.wanted.size())
                        throw new IOException("组合未声明当前预览格位：" + group.root.ref);
                    group.cursor.close();
                    group.cursor = null;
                    index++;
                }
            }
            return index == groups.size();
        });
    }

    private void limited(Group group) {
        group.cursor.close();
        group.cursor = null;
        selectedBytes -= group.bytes;
        for (PreviewPart.Key key : group.wanted) {
            cells.put(key, group.root);
            problems.put(key, "组合外观超过当前临时工作集容量；正文及语义仍保留");
        }
        group.found.clear();
        group.bytes = 0;
        index++;
    }

    String problem(PreviewPart.Key key) {
        return problems.get(key);
    }

    void readCells(ContentReader.CellConsumer receiver) throws IOException {
        for (Map.Entry<PreviewPart.Key, ContentRecord> cell : cells.entrySet()) {
            check();
            PreviewPart.Key key = cell.getKey();
            receiver.accept(key.x, key.y, key.z, cell.getValue());
        }
    }

    private void check() {
        if (!active.getAsBoolean() || !lease.valid()) throw new java.util.concurrent.CancellationException();
    }

    @Override
    public void close() {
        for (Group group : groups) if (group.cursor != null) group.cursor.close();
        groups.clear();
        cells.clear();
        problems.clear();
        byRef.clear();
        records.clear();
        recordProblems.clear();
    }

    private static final class Group {

        final ContentRecord root;
        final Set<PreviewPart.Key> wanted = new HashSet<>(), found = new HashSet<>();
        ContentSemantics.Cursor cursor;
        long bytes;

        Group(ContentRecord root) {
            this.root = root;
        }
    }

    private static final class Capacity extends RuntimeException {

        Capacity() {
            super(null, null, false, false);
        }
    }
}
