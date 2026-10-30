package club.heiqi.qz_architect.storage.material;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.RecordRef;
import club.heiqi.qz_architect.core.content.RecordRefs;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.qz_architect.core.material.MaterialDemandResolver;
import club.heiqi.qz_architect.core.material.MaterialDemandResolver.Member;
import club.heiqi.qz_architect.core.material.MaterialDemandResolver.Resolution;
import club.heiqi.qz_architect.core.material.MaterialDemandResolver.Unit;
import club.heiqi.qz_architect.storage.binary.BodyReader;
import club.heiqi.qz_architect.storage.png.PngCardReader;

/** 按蓝图实际占位和所属分区计算；组合的规范首成员承担一次完整组需求。 */
final class MaterialDemandComputation {
    static final class Result {
        final Path rows;
        final long unresolved;
        Result(Path rows, long unresolved) { this.rows = rows; this.unresolved = unresolved; }
    }
    private final BodyReader body;
    private final MaterialDemandResolver.Snapshot resolver;
    private final MaterialDemandRows rows;
    private final BooleanSupplier active;
    private final Map<RecordRef, Resolution> entries = new LinkedHashMap<>();
    private long unresolved, cacheBytes;
    private MaterialDemandComputation(BodyReader body, MaterialDemandResolver.Snapshot resolver,
        MaterialDemandRows rows, BooleanSupplier active) {
        this.body = body; this.resolver = resolver; this.rows = rows; this.active = active;
    }
    static Result compute(Path card, BlueprintIdentity identity, Path directory,
        MaterialDemandResolver.Snapshot resolver, BooleanSupplier active) throws IOException {
        try (BodyReader body = PngCardReader.openBody(card, identity, active, 0);
             MaterialDemandRows rows = new MaterialDemandRows(directory, active)) {
            MaterialDemandComputation computation = new MaterialDemandComputation(body, resolver, rows, active);
            body.readCellRefs(0, 0, 0, body.sizeX() - 1, body.sizeY() - 1, body.sizeZ() - 1, computation::cell);
            body.readExtras(record -> computation.accept(resolver.resolve(new Unit(record, Collections.emptyList()))));
            return new Result(rows.finish(), computation.unresolved);
        }
    }
    private void check() throws IOException {
        if (!active.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new IOException("材料解算用途已结束");
    }
    private void accept(Resolution resolution) throws IOException {
        if (!resolution.resolved) unresolved = Math.incrementExact(unresolved);
        for (MaterialDemand.Row row : resolution.rows) rows.add(row);
    }
    private void cell(long x, long y, long z, RecordRef ref) throws IOException {
        check();
        // 完整来源与正式主体由同一内容能力解算；分区只决定资料组织，不决定可安装性。
        if (ContentRecord.ENTRY.equals(ref.partition) || ContentRecord.SOURCE.equals(ref.partition)) {
            Resolution resolution = entries.get(ref);
            if (resolution == null) {
                ContentRecord record=body.record(ref);
                if(resolver.positionDependent(record)){accept(resolver.resolveAt(body,x,y,z,new Unit(record,Collections.emptyList())));return;}
                resolution = resolver.resolve(new Unit(record, Collections.emptyList()));
                long bytes = 64;
                for (MaterialDemand.Row row : resolution.rows) bytes = Math.addExact(bytes, row.memoryBytes());
                if (entries.size() >= 256 || cacheBytes + bytes > 1024 * 1024) { entries.clear(); cacheBytes = 0; }
                if (bytes <= 1024 * 1024) { entries.put(ref, resolution); cacheBytes += bytes; }
            }
            accept(resolution); return;
        }
        if (!ContentRecord.COMPOSITE.equals(ref.partition)) throw new IOException("主体格位引用了非法分区");
        ContentRecord group = body.record(ref);
        List<SemanticValue> parts = field(group.value, "parts", SemanticValue.Type.LIST).list();
        SemanticValue first = null; boolean actual = false;
        for (SemanticValue part : parts) {
            long px = coordinate(part, "x"), py = coordinate(part, "y"), pz = coordinate(part, "z");
            if (px == x && py == y && pz == z) actual = true;
            if (first == null || before(part, first)) first = part;
        }
        if (!actual || first == null) throw new IOException("组合格位不属于实际语义组");
        if (coordinate(first, "x") != x || coordinate(first, "y") != y || coordinate(first, "z") != z) return;
        // 单个组的解码工作集受额度约束；超额时查询失败，材料能力缺口另行表达。
        long bytes = body.recordMemoryBytes(ref);
        for (SemanticValue part : parts) bytes = Math.addExact(bytes, body.recordMemoryBytes(RecordRefs.read(field(part, "content", SemanticValue.Type.PROPERTIES))));
        if (bytes > 64L * 1024 * 1024) throw new IOException("材料组合解码超出工作集额度：" + group.contract + "，记录 " + ref.id);
        List<Member> members = new ArrayList<>(parts.size());
        for (SemanticValue part : parts) members.add(new Member(coordinate(part, "x"), coordinate(part, "y"), coordinate(part, "z"),
            field(part, "role", SemanticValue.Type.TEXT).text(), body.record(RecordRefs.read(field(part, "content", SemanticValue.Type.PROPERTIES)))));
        accept(resolver.resolveAt(body,x,y,z,new Unit(group, members)));
    }
    private static boolean before(SemanticValue a, SemanticValue b) throws IOException {
        for (String axis : new String[] { "x", "y", "z" }) {
            int order = Long.compare(coordinate(a, axis), coordinate(b, axis));
            if (order != 0) return order < 0;
        }
        return false;
    }
    private static long coordinate(SemanticValue part, String name) throws IOException { return field(part, name, SemanticValue.Type.LONG).bits(); }
    private static SemanticValue field(SemanticValue value, String name, SemanticValue.Type type) throws IOException {
        SemanticValue found = value.type == SemanticValue.Type.PROPERTIES ? value.propertyValues().get(name) : null;
        if (found == null || found.type != type) throw new IOException("材料语义组结构无效：" + name);
        return found;
    }
}
