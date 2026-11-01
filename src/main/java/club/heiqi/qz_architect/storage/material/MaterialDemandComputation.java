package club.heiqi.qz_architect.storage.material;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

import club.heiqi.qz_architect.core.construction.ConstructionData;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.RecordRef;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.qz_architect.core.material.MaterialDemandResolver;
import club.heiqi.qz_architect.core.material.MaterialDemandResolver.Resolution;
import club.heiqi.qz_architect.core.material.MaterialDemandResolver.Unit;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.storage.binary.BodyReader;
import club.heiqi.qz_architect.storage.binary.BodyWriter;
import club.heiqi.qz_architect.storage.construction.ConstructionPreparation;
import club.heiqi.qz_architect.storage.png.PngCardReader;

/** 实际格位、核心组成叶、附加项和外部归并各保留续进位置；每个实际格位只承担一次材料需求。 */
final class MaterialDemandComputation implements AutoCloseable {

    private static final long MAX_GROUP_BYTES = 64L * 1024 * 1024;
    private static final SpatialTransform SOURCE = SpatialTransform.identity(1, 1, 1);
    private final BodyReader body;
    private final Path directory;
    private MaterialDemandMarks marks;
    private MaterialDemandResolver.Leaves leaves;
    private RecordRef groupRef;
    private long groupFirstCell, groupX, groupY, groupZ;
    private final MaterialDemandResolver.Snapshot resolver;
    private final MaterialDemandResolver.Selection selection;
    private MaterialDemandResolver.Unit selecting;
    private final ConstructionPreparation preparation = new ConstructionPreparation(false);
    private ConstructionData.Target preparing;
    private ConstructionData.Interpreter preparingInterpreter;
    private Resolution selectingFull;
    private long selectingX, selectingY, selectingZ;
    private final MaterialDemandRows rows;
    private final BooleanSupplier active;
    private final Map<RecordRef, Resolution> entries = new LinkedHashMap<>();
    final long totalCells, totalExtras;
    long processedCells, processedExtras, unresolved, generation;
    private long cacheBytes, pageX, pageY, pageZ, baseX, baseY, baseZ;
    private RecordRef[] cellRefs;
    private int cellIndex, pageSizeY, pageSizeZ, pendingIndex;
    private List<MaterialDemand.Row> pendingRows;
    private boolean bodyClosed, complete;

    private MaterialDemandComputation(BodyReader body, MaterialDemandResolver.Snapshot resolver,
        MaterialDemandRows rows, BooleanSupplier active, Path directory, MaterialDemandResolver.Selection selection) {
        this.selection = selection;
        this.directory = directory;
        this.body = body;
        this.resolver = resolver;
        this.rows = rows;
        this.active = active;
        totalCells = Math.multiplyExact(Math.multiplyExact(body.sizeX(), body.sizeY()), body.sizeZ());
        totalExtras = Math.addExact(body.attachmentCount(), body.entityCount());
    }

    static MaterialDemandComputation open(Path card, BlueprintIdentity identity, Path directory,
        MaterialDemandResolver.Snapshot resolver, BooleanSupplier active, MaterialDemandResolver.Selection selection) throws IOException {
        BodyReader body = PngCardReader.openBody(card, identity, active, 0);
        MaterialDemandRows rows = new MaterialDemandRows(directory, active);
        try {
            return new MaterialDemandComputation(body, resolver, rows, active, directory, selection);
        } catch (RuntimeException | Error failure) {
            try {
                body.close();
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            try {
                rows.close();
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    MaterialDemandRows.Preview observe(String query) {
        return rows.observe(query);
    }

    void release(MaterialDemandRows.Preview preview) {
        rows.release(preview);
    }

    boolean complete() {
        return complete;
    }

    long processedMergeRows() {
        return rows.processedMergeRows();
    }

    MaterialDemandRows.Run takeResult() {
        return rows.takeResult();
    }

    void advance(MaterialDemandWork work) throws IOException {
        long started = work.used();
        try {
            while (!complete && work.available()) {
                check();
                if (rows.hasWork()) {
                    rows.advance(work);
                    if (rows.finished()) {
                        complete = true;
                        break;
                    }
                    if (rows.hasWork()) break;
                }
                if (pendingRows != null) {
                    if (pendingIndex == pendingRows.size()) {
                        pendingRows = null;
                        pendingIndex = 0;
                        continue;
                    }
                    if (!work.take()) break;
                    if (rows.add(pendingRows.get(pendingIndex))) pendingIndex++;
                    continue;
                }
                if (selection != null) {
                    Resolution observed = selection.poll();
                    if (observed != null) { accept(observed); continue; }
                }
                if (selecting != null) {
                    if (!work.take()) break;
                    Resolution selected = selection.select(body, selectingX, selectingY, selectingZ, selecting, selectingFull);
                    if (selected == null) break;
                    selecting = null;
                    selectingFull = null;
                    accept(selected);
                    continue;
                }
                if (preparing != null) {
                    if (!work.take() || !advancePreparation(work.deadline())) break;
                    continue;
                }
                if (leaves != null) {
                    if (!work.take()) break;
                    boolean done = leaves.advance(work.deadline(), 1, MAX_GROUP_BYTES, member -> {
                        check();
                        long position = position(member.x, member.y, member.z);
                        // 叶归属由核心游标统一核对；跨组合别名只认领同一实际格位一次。
                        if (!marks.firstCell(position, member.content.ref.id)
                            || beforeGroupScan(member.x, member.y, member.z)) return;
                        if (ContentRecord.ENTRY.equals(member.content.ref.partition)
                            || ContentRecord.SOURCE.equals(member.content.ref.partition))
                            entry(member.x, member.y, member.z, member.content);
                        else accept(Resolution.unresolved());
                    });
                    if (leaves.minimumBytes() > MAX_GROUP_BYTES) throw new IOException("材料组成递归工作集超出额度：" + groupRef);
                    if (done) {
                        leaves.close();
                        leaves = null;
                        groupRef = null;
                        if (!marks.hasCell(groupFirstCell)) throw new IOException("材料组合未声明当前实际格位");
                    }
                    continue;
                }
                if (processedCells < totalCells) {
                    if (!work.take()) break;
                    if (cellRefs == null) loadPage();
                    int index = cellIndex++;
                    cell(
                        baseX + index / pageSizeZ / pageSizeY,
                        baseY + index / pageSizeZ % pageSizeY,
                        baseZ + index % pageSizeZ,
                        cellRefs[index]);
                    processedCells++;
                    if (cellIndex == cellRefs.length) {
                        cellRefs = null;
                        cellIndex = 0;
                        if (++pageZ > (body.sizeZ() - 1) / BodyWriter.PAGE_SIZE) {
                            pageZ = 0;
                            if (++pageY > (body.sizeY() - 1) / BodyWriter.PAGE_SIZE) {
                                pageY = 0;
                                pageX++;
                            }
                        }
                    }
                    continue;
                }
                if (processedExtras < totalExtras) {
                    if (!work.take()) break;
                    ContentRecord record = processedExtras < body.attachmentCount() ? body.attachment(processedExtras)
                        : body.entity(processedExtras - body.attachmentCount());
                    Resolution full = resolver.resolve(new Unit(record, Collections.emptyList()));
                    Resolution selected = selection == null ? full : selection.extra(body, record, full);
                    if (selected == null) break;
                    accept(selected);
                    processedExtras++;
                    continue;
                }
                if (selection != null && selection.pending()) break;
                // 扫描结束即释放卡片 reader；最终归并继续独立流式推进。
                closeBody();
                entries.clear();
                cacheBytes = 0;
                rows.finish();
            }
        } finally {
            generation = Math.addExact(generation, work.used() - started);
        }
    }

    private void loadPage() throws IOException {
        baseX = pageX * BodyWriter.PAGE_SIZE;
        baseY = pageY * BodyWriter.PAGE_SIZE;
        baseZ = pageZ * BodyWriter.PAGE_SIZE;
        int nx = (int) Math.min(BodyWriter.PAGE_SIZE, body.sizeX() - baseX);
        pageSizeY = (int) Math.min(BodyWriter.PAGE_SIZE, body.sizeY() - baseY);
        pageSizeZ = (int) Math.min(BodyWriter.PAGE_SIZE, body.sizeZ() - baseZ);
        cellRefs = new RecordRef[nx * pageSizeY * pageSizeZ];
        int[] index = { 0 };
        body.readCellRefs(
            baseX,
            baseY,
            baseZ,
            baseX + nx - 1,
            baseY + pageSizeY - 1,
            baseZ + pageSizeZ - 1,
            (x, y, z, ref) -> cellRefs[index[0]++] = ref);
    }

    private void check() throws IOException {
        if (!active.getAsBoolean() || Thread.currentThread()
            .isInterrupted()) throw new IOException("材料解算用途已结束");
    }

    private void accept(Resolution resolution) {
        if (pendingRows != null) throw new IllegalStateException("材料单元尚未消费完成");
        if (!resolution.resolved) unresolved = Math.incrementExact(unresolved);
        pendingRows = resolution.rows;
        pendingIndex = 0;
    }

    private void closeBody() throws IOException {
        clearPreparation();
        IOException failure = null;
        if (leaves != null) {
            leaves.close();
            leaves = null;
        }
        if (marks != null) {
            MaterialDemandMarks closing = marks;
            marks = null;
            try {
                closing.close();
            } catch (IOException error) {
                failure = error;
            }
        }
        if (!bodyClosed) {
            bodyClosed = true;
            try {
                body.close();
            } catch (IOException error) {
                if (failure == null) failure = error;
                else failure.addSuppressed(error);
            }
        }
        if (failure != null) throw failure;
    }

    @Override
    public void close() throws IOException {
        IOException failure = null;
        try {
            closeBody();
        } catch (IOException error) {
            failure = error;
        }
        try {
            rows.close();
        } catch (IOException error) {
            if (failure == null) failure = error;
            else failure.addSuppressed(error);
        }
        entries.clear();
        cellRefs = null;
        pendingRows = null;
        selecting = null;
        selectingFull = null;
        if (failure != null) throw failure;
    }

    /** 位图在首次遇到组合时才创建；此前已按存储页顺序消费的直接格位沿用扫描位置去重。 */
    private boolean beforeGroupScan(long x, long y, long z) {
        for (int stage = 0; stage < 2; stage++) for (int axis = 0; axis < 3; axis++) {
            long point = axis == 0 ? x : axis == 1 ? y : z;
            long first = axis == 0 ? groupX : axis == 1 ? groupY : groupZ;
            int order = Long.compare(
                stage == 0 ? point / BodyWriter.PAGE_SIZE : point,
                stage == 0 ? first / BodyWriter.PAGE_SIZE : first);
            if (order != 0) return order < 0;
        }
        return false;
    }

    private long position(long x, long y, long z) throws IOException {
        if (x < 0 || y < 0 || z < 0 || x >= body.sizeX() || y >= body.sizeY() || z >= body.sizeZ())
            throw new IOException("材料组成叶坐标越界");
        return Math
            .addExact(Math.multiplyExact(Math.addExact(Math.multiplyExact(x, body.sizeY()), y), body.sizeZ()), z);
    }

    private void entry(long x, long y, long z, ContentRecord record) throws IOException {
        if (selection != null) {
            acceptAt(x, y, z, record, Resolution.empty());
            return;
        }
        Resolution resolution = entries.get(record.ref);
        if (resolution == null) {
            if (resolver.positionDependent(record)) {
                ConstructionData.Interpreter interpreter = resolver.interpreter(record);
                if (interpreter == null)
                    acceptAt(x, y, z, record, resolver.resolveAt(body, x, y, z, new Unit(record, Collections.emptyList())));
                else {
                    preparing = new ConstructionData.Target(x, y, z, record.ref);
                    preparingInterpreter = interpreter;
                }
                return;
            }
            resolution = resolver.resolve(new Unit(record, Collections.emptyList()));
            long bytes = 64;
            for (MaterialDemand.Row row : resolution.rows) bytes = Math.addExact(bytes, row.memoryBytes());
            if (entries.size() >= 256 || cacheBytes + bytes > 1024 * 1024) {
                entries.clear();
                cacheBytes = 0;
            }
            if (bytes <= 1024 * 1024) {
                entries.put(record.ref, resolution);
                cacheBytes += bytes;
            }
        }
        acceptAt(x, y, z, record, resolution);
    }

    /** 与施工复用来源准入和软期限；总需不形成邻域安装组，超出既有工作集的单元保留未解算。 */
    private boolean advancePreparation(long deadline) throws IOException {
        ConstructionData.Prepared next = preparation.prepare(body, preparing, MAX_GROUP_BYTES,
            ConstructionPreparation.TARGET_BYTES, preparingInterpreter, SOURCE, deadline);
        if (next.minimum > MAX_GROUP_BYTES) {
            clearPreparation();
            accept(Resolution.unresolved());
            return true;
        }
        if (next.targets.isEmpty()) return false;
        ConstructionData.Target target = next.targets.get(0);
        clearPreparation();
        accept(resolver.resolveAt(body, target.x, target.y, target.z,
            new Unit(target.content, Collections.emptyList(), target)));
        return true;
    }

    private void clearPreparation() {
        preparation.clear();
        preparing = null;
        preparingInterpreter = null;
    }

    private void acceptAt(long x, long y, long z, ContentRecord record, Resolution full) {
        if (selection == null) {
            accept(full);
            return;
        }
        selectingX = x;
        selectingY = y;
        selectingZ = z;
        selecting = new Unit(record, Collections.emptyList());
        selectingFull = full;
    }

    private void cell(long x, long y, long z, RecordRef ref) throws IOException {
        check();
        if (ContentRecord.ENTRY.equals(ref.partition) || ContentRecord.SOURCE.equals(ref.partition)) {
            if (marks != null && marks.hasCell(position(x, y, z))) return;
            if (selection != null) { entry(x, y, z, body.record(ref)); return; }
            Resolution cached = entries.get(ref);
            if (cached == null) entry(x, y, z, body.record(ref));
            else if (selection == null) accept(cached);
            else acceptAt(x, y, z, body.record(ref), cached);
            return;
        }
        if (!ContentRecord.COMPOSITE.equals(ref.partition)) throw new IOException("主体格位引用了非法分区");
        if (marks == null) marks = new MaterialDemandMarks(directory, body.recordCount(), totalCells);
        long current = position(x, y, z);
        if (!marks.firstGroup(ref.id)) {
            if (!marks.hasCell(current)) throw new IOException("材料组合未声明当前实际格位");
            return;
        }
        if (marks.hasCell(current)) return;
        if (body.recordMemoryBytes(ref) > MAX_GROUP_BYTES) throw new IOException("材料组合根记录超出工作集额度：" + ref);
        ContentRecord group = body.recordForBudget(ref);
        groupRef = ref;
        groupFirstCell = current;
        groupX = x;
        groupY = y;
        groupZ = z;
        leaves = resolver.leaves(body, group);
    }
}
