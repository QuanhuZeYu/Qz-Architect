package club.heiqi.qz_architect.client;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import club.heiqi.qz_architect.client.appearance.AppearanceSnapshots;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.ContentRegistry;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.library.SharedContentAccess;

/** 单后台线程管理有界本体缓存；实例变换与绘制条件由预览会话持有。 */
public final class PreviewPlanner {

    private final PreviewStructures structures = new PreviewStructures();

    Read begin(SharedContentAccess.Lease lease, PreviewPart.Key key, java.util.function.BooleanSupplier active) {
        return begin(lease, key, PreviewPart.EDGE, active);
    }

    Read begin(SharedContentAccess.Lease lease, PreviewPart.Key key, int edge, java.util.function.BooleanSupplier active) {
        return new Read(lease, key, edge, active);
    }

    final class Read implements AutoCloseable {

        private final SharedContentAccess.Lease lease;
        private final PreviewPart.Key key;
        private final int edge;
        private final java.util.function.BooleanSupplier active;
        private final club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent host = club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent
            .snapshot();
        private PreviewComposites composites;
        private PreviewStructures.Read relations;

        Read(SharedContentAccess.Lease lease, PreviewPart.Key key, int edge, java.util.function.BooleanSupplier active) {
            this.lease = lease;
            this.key = key;
            this.edge = edge;
            this.active = active;
        }

        boolean advance(long deadline) throws IOException {
            if (!active.getAsBoolean() || !lease.valid()) throw new java.util.concurrent.CancellationException();
            if (relations == null) {
                CacheKey ck = new CacheKey(
                    lease.cacheVersion(),
                    key,
                    edge,
                    Math.addExact(
                        AppearanceSnapshots.revision(),
                        host.semantics()
                            .revision()));
                PreviewPart source = cache.get(ck);
                if (source == null) {
                    if (composites == null) composites = new PreviewComposites(lease, key, edge, host.semantics(), active);
                    if (!composites.advance(deadline) || System.nanoTime() >= deadline) return false;
                    source = prepare(lease, key, edge, active, host, composites);
                    composites.close();
                    composites = null;
                }
                relations = structures.begin(lease, source, active);
            }
            return relations.advance(deadline);
        }

        PreviewPart result() {
            return relations.result();
        }

        @Override
        public void close() {
            if (composites != null) {
                composites.close();
                composites = null;
            }
        }
    }

    // 主体缓存以租约版本、分区键和外观注册版本为键，最多保留两个分区。
    private final Map<CacheKey, PreviewPart> cache = new LinkedHashMap<CacheKey, PreviewPart>(128, .75f, true) {

        @Override
        protected boolean removeEldestEntry(Map.Entry<CacheKey, PreviewPart> e) {
            return size() > 2;
        }
    };

    public PreviewPart prepare(SharedContentAccess.Lease lease, PreviewPart.Key key) throws IOException {
        try (Read read = begin(lease, key, () -> true)) {
            while (!read.advance(Long.MAX_VALUE)) {}
            return read.result();
        }
    }

    private PreviewPart prepare(SharedContentAccess.Lease lease, PreviewPart.Key key, int edge,
        java.util.function.BooleanSupplier active,
        club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent host, PreviewComposites composites)
        throws IOException {
        club.heiqi.qz_architect.core.content.ContentSemantics content = host.semantics();
        CacheKey ck = new CacheKey(
            lease.cacheVersion(),
            key,
            edge,
            Math.addExact(AppearanceSnapshots.revision(), content.revision()));
        PreviewPart found = cache.get(ck);
        if (found != null && lease.valid()) return found;
        ContentRegistry<AppearanceSnapshots.Capability> snapshots = AppearanceSnapshots.snapshot();
        PreviewPart result = lease.read(reader -> {
            long x = key.x * edge, y = key.y * edge, z = key.z * edge;
            long ex = x + Math.min(edge, reader.sizeX() - x) - 1;
            long ey = y + Math.min(edge, reader.sizeY() - y) - 1;
            long ez = z + Math.min(edge, reader.sizeZ() - z) - 1;
            List<PreviewPart.Cell> cells = new ArrayList<>();
            Map<PreviewPart.Key, ContentRecord> halo = new HashMap<>();
            Map<PreviewPart.Key, SemanticValue> appearanceData = new HashMap<>();
            Map<PreviewPart.Key, String> appearanceProblems = new HashMap<>();
            Map<PreviewPart.Key, club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation> contentStates = new HashMap<>();
            // 第一层供跨分区面遮挡判断，第二层供这些邻格自身的模型解释读取邻居。
            composites.readCells((cx, cy, cz, record) -> {
                if (!active.getAsBoolean()) throw new java.util.concurrent.CancellationException();
                ContentRecord local = record;
                PreviewPart.Key position = new PreviewPart.Key(cx, cy, cz);
                String capacity = composites.problem(position);
                if (capacity != null) appearanceProblems.put(position, capacity);
                else {
                    // 主体和 halo 共用已投影 leaf；不会为各格再次读取完整组合。
                    contentStates.put(
                        position,
                        club.heiqi.qz_architect.core.construction.ConstructionTargets.interpret(
                            reader,
                            cx,
                            cy,
                            cz,
                            local,
                            content,
                            club.heiqi.qz_architect.core.space.SpatialTransform.identity(1, 1, 1)));
                    try {
                        SemanticValue visual = AppearanceSnapshots
                            .snapshot(snapshots, reader, cx, cy, cz, local, host, contentStates.get(position));
                        if (visual != null) appearanceData.put(position, visual);
                    } catch (club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent.HostEncodingGap error) {
                        // 正式内容的最终外观由目标输出裁决；来源姿态不可编码不阻止目标修正后呈现。
                        if (!ContentRecord.ENTRY.equals(local.ref.partition)) {
                            appearanceProblems.put(position, "来源外观数据无法解码：" + error.getMessage());
                            org.apache.logging.log4j.LogManager.getLogger("Qz-Architect")
                                .warn(
                                    "预览来源外观解码失败 blueprint=" + lease
                                        .identity() + " cell=" + position + " contract=" + local.contract,
                                    error);
                        }
                    }
                }
                local = appearanceRecord(local);
                halo.put(position, local);
                if (cx >= x && cx <= ex && cy >= y && cy <= ey && cz >= z && cz <= ez) {
                    cells.add(new PreviewPart.Cell(cx, cy, cz, local));
                }
            });
            AppearanceNeighborhood
                .extend(snapshots, reader, halo, appearanceData, appearanceProblems, host, content, contentStates);
            List<PreviewPart.EntityMark> entities = new ArrayList<>();
            // 实体按小区域查询，每次查询使用独立数量和索引访问预算。
            boolean complete = true;
            for (long ix = x; ix <= ex; ix += PreviewPart.ENTITY_EDGE)
                for (long iy = y; iy <= ey; iy += PreviewPart.ENTITY_EDGE)
                    for (long iz = z; iz <= ez; iz += PreviewPart.ENTITY_EDGE) complete &= reader.readEntitiesUntil(
                        ix,
                        iy,
                        iz,
                        Math.min(ex + 1, ix + PreviewPart.ENTITY_EDGE),
                        Math.min(ey + 1, iy + PreviewPart.ENTITY_EDGE),
                        Math.min(ez + 1, iz + PreviewPart.ENTITY_EDGE),
                        PreviewPart.MAX_ENTITIES,
                        4096,
                        record -> {
                            entities.add(entity(record, content));
                            return true;
                        });
            return new PreviewPart(
                key,
                edge,
                cells,
                halo,
                entities,
                complete ? null : "该局部实体外观达到数量或索引访问预算，部分实体尚未显示",
                appearanceData,
                appearanceProblems,
                host,
                content,
                contentStates,
                java.util.Collections.emptyMap());
        });
        cache.put(ck, result);
        return result;
    }

    /** 来源记录保留身份与状态；snapshot 提取后移除原始 NBT，缓存使用独立外观字段。 */
    static ContentRecord appearanceRecord(ContentRecord record) {
        if (!"forge:block_source".equals(record.contract) || record.value.type != SemanticValue.Type.PROPERTIES)
            return record;
        List<SemanticValue.Property> properties = new ArrayList<>();
        for (Map.Entry<String, SemanticValue> field : record.value.propertyValues()
            .entrySet())
            if (!"data".equals(field.getKey()))
                properties.add(SemanticValue.property(field.getKey(), field.getValue()));
        return new ContentRecord(
            record.ref,
            record.contract,
            SemanticValue.properties(properties.toArray(new SemanticValue.Property[0])));
    }

    /**
     * 在单次 lease.read 内按精确坐标和类型解析已捕获的实际组成，缓存保存局部主体。
     * 组合引用结构由正式 reader 校验，选区边界以实际组成记录为准。
     */
    static ContentRecord resolve(club.heiqi.qz_architect.core.storage.ContentReader reader, ContentRecord group, long x,
        long y, long z) throws IOException {
        ContentRecord[] found = { null };
        try (
            club.heiqi.qz_architect.core.content.ContentSemantics.Cursor cursor = club.heiqi.qz_architect.core.content.ContentSemantics
                .snapshot()
                .components(reader, group, component -> component.x == x && component.y == y && component.z == z)) {
            boolean complete = false;
            while (found[0] == null && !complete) {
                complete = cursor
                    .advance(System.nanoTime() + 5_000_000L, 256, PreviewComposites.MAX_BYTES, (component, record) -> {
                        if (!ContentRecord.COMPOSITE.equals(record.ref.partition) && component.x == x
                            && component.y == y
                            && component.z == z) {
                            if (found[0] != null) throw new IOException("组合声明重复预览格位");
                            found[0] = record;
                        }
                    });
                if (cursor.minimumBytes() > PreviewComposites.MAX_BYTES) throw new IOException("组合外观超过当前临时工作集容量");
            }
        }
        if (found[0] == null) throw new IOException("组合外观格位没有实际组成");
        return found[0];
    }

    private static PreviewPart.EntityMark entity(ContentRecord record,
        club.heiqi.qz_architect.core.content.ContentSemantics semantics) throws IOException {
        Map<String, SemanticValue> fields = record.value.propertyValues();
        club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation content = semantics
            .interpret(record, club.heiqi.qz_architect.core.space.SpatialTransform.identity(1, 1, 1));
        SemanticValue pose = club.heiqi.qz_architect.core.content.SemanticFields.get(content.state, "pose");
        boolean dropped = "minecraft:item".equals(record.contract);
        String item = null;
        SemanticValue data = fields.get("data");
        if (dropped && data != null && data.type == SemanticValue.Type.PROPERTIES) {
            SemanticValue value = data.propertyValues()
                .get("item");
            if (value != null && value.type == SemanticValue.Type.PROPERTIES) {
                SemanticValue identity = value.propertyValues()
                    .get("identity");
                if (identity != null && identity.type == SemanticValue.Type.TEXT
                    && identity.text()
                        .length() <= 256)
                    item = identity.text();
            }
        }
        return new PreviewPart.EntityMark(record.ref.id, pose, dropped, item, content.problem);
    }

    public void clear() {
        cache.clear();
        structures.clear();
    }

    private static final class CacheKey {

        final Object version;
        final PreviewPart.Key key;
        final int edge;
        final long appearanceRevision;

        CacheKey(Object version, PreviewPart.Key key, int edge, long appearanceRevision) {
            this.version = version;
            this.key = key;
            this.edge = edge;
            this.appearanceRevision = appearanceRevision;
        }

        @Override
        public boolean equals(Object o) {
            if (!(o instanceof CacheKey)) return false;
            CacheKey k = (CacheKey) o;
            return version == k.version && edge == k.edge && appearanceRevision == k.appearanceRevision && key.equals(k.key);
        }

        @Override
        public int hashCode() {
            return Objects.hash(version, key, edge, appearanceRevision);
        }
    }
}
