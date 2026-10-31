package club.heiqi.qz_architect.client;

import java.io.IOException;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

import club.heiqi.qz_architect.client.appearance.AppearanceSnapshots;
import club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation;
import club.heiqi.qz_architect.core.construction.ConstructionTargets;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.ContentRegistry;
import club.heiqi.qz_architect.core.content.SemanticFields;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.library.SharedContentAccess;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.core.storage.ContentReader;

/** 结构外观沿核心已声明的完整关系续进读取，仅缓存端点和主格资料，不将长结构装入 halo。 */
final class PreviewStructures {

    private static final int MAX_CHAINS = 256, READS_PER_STEP = 256;
    private static final long MAX_CACHE_BYTES = 8L * 1024 * 1024;
    private final LinkedHashMap<Cached, Long> cache = new LinkedHashMap<>(32, .75f, true);
    private long cacheBytes;

    Read begin(SharedContentAccess.Lease lease, PreviewPart source, BooleanSupplier active) {
        return new Read(lease, source, active);
    }

    void clear() {
        cache.clear();
        cacheBytes = 0;
    }

    final class Read {

        private final SharedContentAccess.Lease lease;
        private final PreviewPart source;
        private final BooleanSupplier active;
        private final Iterator<Map.Entry<PreviewPart.Key, Interpretation>> cells;
        private final Map<PreviewPart.Key, PreviewPart.Garage> garages = new LinkedHashMap<>();
        private final ContentRegistry<AppearanceSnapshots.Capability> snapshots = AppearanceSnapshots.snapshot();
        private final long revision;
        private Chain chain;

        Read(SharedContentAccess.Lease lease, PreviewPart source, BooleanSupplier active) {
            this.lease = lease;
            this.source = source;
            this.active = active;
            cells = source.contentStates.entrySet()
                .iterator();
            revision = Math.addExact(source.semantics.revision(), AppearanceSnapshots.revision());
        }

        boolean advance(long deadline) throws IOException {
            return lease.read(reader -> {
                int reads = 0;
                while (System.nanoTime() < deadline && reads < READS_PER_STEP) {
                    if (!active.getAsBoolean() || !lease.valid()) throw new CancellationException();
                    if (chain == null) {
                        if (!cells.hasNext()) return true;
                        Map.Entry<PreviewPart.Key, Interpretation> cell = cells.next();
                        if (!"malisisdoors:garage_door".equals(cell.getValue().identity)) continue;
                        PreviewPart.Garage found = find(cell.getKey());
                        if (found != null) {
                            garages.put(cell.getKey(), found);
                            continue;
                        }
                        chain = new Chain(cell.getKey());
                    }
                    PreviewPart.Key key = chain.next;
                    Member member = read(reader, key);
                    reads++;
                    SemanticValue relation = SemanticFields.get(member.content.sourceRelations(), "garage");
                    if (!"malisisdoors:garage_door".equals(member.content.identity)
                        || !SemanticFields.flag(relation, "complete")) {
                        finish(unknown(chain.start, "车库门完整结构关系未知，保留蓝图内容并显示占位"));
                        continue;
                    }
                    PreviewPart.Key declared = point(relation);
                    if (!key.equals(declared)) {
                        finish(unknown(chain.start, "车库门结构关系位置不一致"));
                        continue;
                    }
                    String direction = chain.below ? "below" : "above";
                    SemanticValue link = SemanticFields.get(relation, direction);
                    if (link != null) {
                        PreviewPart.Key next = point(link);
                        long delta = chain.below ? -1 : 1;
                        // 游标自身只消费此关系声明的连续竖链，严格前进使内存与环检测无关。
                        if (next.x != key.x || next.z != key.z
                            || next.y != Math.addExact(key.y, delta)
                            || next.x < 0
                            || next.y < 0
                            || next.z < 0
                            || next.x >= reader.sizeX()
                            || next.y >= reader.sizeY()
                            || next.z >= reader.sizeZ()) {
                            finish(unknown(chain.start, "车库门结构关系不能形成选区内的连续竖链"));
                            continue;
                        }
                        chain.next = next;
                        continue;
                    }
                    if (!chain.below) {
                        chain.top = key;
                        chain.topState = member.content;
                        try {
                            chain.topData = AppearanceSnapshots.snapshot(
                                snapshots,
                                reader,
                                key.x,
                                key.y,
                                key.z,
                                member.record,
                                source.blockContent,
                                member.content);
                        } catch (club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent.HostEncodingGap unavailable) {
                            chain.topData = null;
                        } // 目标姿态阶段重新编码并反馈宿主缺口。
                        chain.below = true;
                        chain.next = chain.start;
                    } else finish(new PreviewPart.Garage(key, chain.top, chain.topData, chain.topState, null));
                }
                return chain == null && !cells.hasNext();
            });
        }

        private Member read(ContentReader reader, PreviewPart.Key key) throws IOException {
            ContentRecord[] record = { null };
            reader.readCells(key.x, key.y, key.z, key.x, key.y, key.z, (x, y, z, value) -> record[0] = value);
            if (record[0] == null) throw new IOException("结构关系指向未捕获格位：" + key);
            ContentRecord local = ContentRecord.COMPOSITE.equals(record[0].ref.partition)
                ? PreviewPlanner.resolve(reader, record[0], key.x, key.y, key.z)
                : record[0];
            Interpretation content = ConstructionTargets
                .interpret(reader, key.x, key.y, key.z, local, source.semantics, SpatialTransform.identity(1, 1, 1));
            return new Member(local, content);
        }

        private PreviewPart.Garage find(PreviewPart.Key key) {
            Cached found = null;
            for (Cached value : cache.keySet()) if (value.version == lease.cacheVersion() && value.revision == revision
                && value.value.problem == null
                && key.x == value.value.bottom.x
                && key.z == value.value.bottom.z
                && key.y >= value.value.bottom.y
                && key.y <= value.value.top.y) {
                    found = value;
                    break;
                }
            if (found == null) return null;
            cache.get(found);
            return found.value;
        }

        private void finish(PreviewPart.Garage value) {
            garages.put(chain.start, value);
            if (value.problem == null) {
                long bytes = 192 + (value.data == null ? 0 : value.data.memoryBytes()) + value.topState.memoryBytes();
                if (bytes <= MAX_CACHE_BYTES) {
                    Iterator<Map.Entry<Cached, Long>> oldest = cache.entrySet()
                        .iterator();
                    while ((cache.size() >= MAX_CHAINS || cacheBytes + bytes > MAX_CACHE_BYTES) && oldest.hasNext()) {
                        cacheBytes -= oldest.next()
                            .getValue();
                        oldest.remove();
                    }
                    cache.put(new Cached(lease.cacheVersion(), revision, value), bytes);
                    cacheBytes += bytes;
                }
            }
            chain = null;
        }

        PreviewPart result() {
            return source.withGarages(garages);
        }
    }

    private static PreviewPart.Garage unknown(PreviewPart.Key point, String problem) {
        return new PreviewPart.Garage(point, point, null, null, problem);
    }

    private static PreviewPart.Key point(SemanticValue value) throws IOException {
        return new PreviewPart.Key(coordinate(value, "x"), coordinate(value, "y"), coordinate(value, "z"));
    }

    private static long coordinate(SemanticValue value, String name) throws IOException {
        SemanticValue field = SemanticFields.get(value, name);
        if (field == null || field.type != SemanticValue.Type.LONG) throw new IOException("结构关系缺少LONG坐标：" + name);
        return field.bits();
    }

    private static final class Chain {

        final PreviewPart.Key start;
        PreviewPart.Key next, top;
        boolean below;
        SemanticValue topData;
        Interpretation topState;

        Chain(PreviewPart.Key start) {
            this.start = start;
            next = start;
        }
    }

    private static final class Member {

        final ContentRecord record;
        final Interpretation content;

        Member(ContentRecord record, Interpretation content) {
            this.record = record;
            this.content = content;
        }
    }

    private static final class Cached {

        final Object version;
        final long revision;
        final PreviewPart.Garage value;

        Cached(Object version, long revision, PreviewPart.Garage value) {
            this.version = version;
            this.revision = revision;
            this.value = value;
        }
    }
}
