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
    private final MaterialDemandAttachments attachmentPreparation;
    private ConstructionData.Target preparing;
    private ConstructionData.Interpreter preparingInterpreter;
    private Resolution selectingFull;
    private ContentRecord selectingExtra;
    private Resolution selectingExtraFull;
    private Unit selectingExtraUnit;
    private long selectingExtraBytes;
    private final club.heiqi.qz_architect.storage.construction.EntityTargetPreparation entityPreparation =
        new club.heiqi.qz_architect.storage.construction.EntityTargetPreparation(false);
    private long selectingX, selectingY, selectingZ;
    private final MaterialDemandRows rows;
    private final MaterialUseScan.Match use;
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
        MaterialDemandRows rows, BooleanSupplier active, Path directory, MaterialDemandResolver.Selection selection,
        MaterialUseScan.Match use) {
        this.use = use;
        this.selection = selection;
        this.directory = directory;
        this.body = body;
        this.resolver = resolver;
        this.attachmentPreparation = new MaterialDemandAttachments(resolver, selection);
        this.rows = rows;
        this.active = active;
        totalCells = Math.multiplyExact(Math.multiplyExact(body.sizeX(), body.sizeY()), body.sizeZ());
        totalExtras = Math.addExact(body.attachmentCount(), body.entityCount());
    }

    static MaterialDemandComputation open(Path card, BlueprintIdentity identity, Path directory,
        MaterialDemandResolver.Snapshot resolver, BooleanSupplier active, MaterialDemandResolver.Selection selection) throws IOException {
        return open(card, identity, directory, resolver, active, selection, null);
    }

    static MaterialDemandComputation open(Path card, BlueprintIdentity identity, Path directory,
        MaterialDemandResolver.Snapshot resolver, BooleanSupplier active, MaterialDemandResolver.Selection selection,
        MaterialUseScan.Match use) throws IOException {
        BodyReader body = PngCardReader.openBody(card, identity, active, 0);
        MaterialDemandRows rows = use == null ? new MaterialDemandRows(directory, active) : null;
        try {
            return new MaterialDemandComputation(body, resolver, rows, active, directory, selection, use);
        } catch (RuntimeException | Error failure) {
            try {
                body.close();
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            try {
                if (rows != null) rows.close();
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
                if (rows != null && rows.hasWork()) {
                    rows.advance(work);
                    complete = rows.finished();
                    if (rows.hasWork()) break;
                    continue;
                }
                if (pendingRows != null) {
                    if (!emitRow(work)) break;
                    continue;
                }
                // 归并和本单元的输出优先。轮询不占解码名额，也不能覆盖尚未消费的行。
                Resolution observed = selection == null ? null : selection.poll();
                if (observed != null) {
                    accept(observed);
                    continue;
                }
                if (!advanceSource(work)) break;
            }
        } finally {
            generation = Math.addExact(generation, work.used() - started);
        }
    }

    private boolean emitRow(MaterialDemandWork work) throws IOException {
        if (pendingIndex == pendingRows.size()) {
            if (use != null) use.endUnit();
            pendingRows = null;
            pendingIndex = 0;
            return true;
        }
        if (!work.take()) return false;
        if (use != null) {
            complete = use.accept(pendingRows.get(pendingIndex++));
            return true;
        }
        // 缓冲已满时 add 仅申请归并；当前行仍由本单元持有。
        if (rows.add(pendingRows.get(pendingIndex))) pendingIndex++;
        return true;
    }

    /** 在途选择或解释先于下一片叶和下一格；只有输入耗尽并收齐现场回执才能封口。 */
    private boolean advanceSource(MaterialDemandWork work) throws IOException {
        if (selecting != null) return work.take() && advanceSelection();
        if (preparing != null) return work.take() && advancePreparation(work.deadline());
        if (leaves != null) return work.take() && advanceLeaves(work.deadline());
        if (processedCells < totalCells) {
            if (!work.take()) return false;
            advanceCell();
            return true;
        }
        if (processedExtras < totalExtras) return work.take() && advanceExtra(work.deadline());
        if (selection != null && selection.pending()) return false;
        closeBody();
        entries.clear();
        cacheBytes = 0;
        if (use != null) complete = true;
        else rows.finish();
        return true;
    }

    private boolean advanceSelection() throws IOException {
        Resolution selected = selection.select(body, selectingX, selectingY, selectingZ, selecting, selectingFull);
        if (selected == null) return false;
        selecting = null;
        selectingFull = null;
        accept(selected);
        return true;
    }

    private boolean advanceLeaves(long deadline) throws IOException {
        boolean done = leaves.advance(deadline, 1, MAX_GROUP_BYTES, member -> {
            check();
            long position = position(member.x, member.y, member.z);
            // 叶归属由核心游标统一核对；跨组合别名只认领同一实际格位一次。
            if (!marks.firstCell(position, member.content.ref.id) || beforeGroupScan(member.x, member.y, member.z))
                return;
            String partition = member.content.ref.partition;
            if (ContentRecord.ENTRY.equals(partition) || ContentRecord.SOURCE.equals(partition))
                entry(member.x, member.y, member.z, member.content.ref, member.content);
            else accept(Resolution.unresolved());
        });
        if (leaves.minimumBytes() > MAX_GROUP_BYTES) throw new IOException("材料组成递归工作集超出额度：" + groupRef);
        if (!done) return true;
        leaves.close();
        leaves = null;
        groupRef = null;
        if (!marks.hasCell(groupFirstCell)) throw new IOException("材料组合未声明当前实际格位");
        return true;
    }

    private void advanceCell() throws IOException {
        if (cellRefs == null) loadPage();
        int index = cellIndex++;
        cell(baseX + index / pageSizeZ / pageSizeY, baseY + index / pageSizeZ % pageSizeY,
            baseZ + index % pageSizeZ, cellRefs[index]);
        processedCells++;
        if (cellIndex < cellRefs.length) return;
        cellRefs = null;
        cellIndex = 0;
        if (++pageZ <= (body.sizeZ() - 1) / BodyWriter.PAGE_SIZE) return;
        pageZ = 0;
        if (++pageY <= (body.sizeY() - 1) / BodyWriter.PAGE_SIZE) return;
        pageY = 0;
        pageX++;
    }

    private boolean advanceExtra(long deadline) throws IOException {
        if (processedExtras >= body.attachmentCount()) return advanceEntity(deadline);
        Resolution selected = attachmentPreparation.advance(body, MAX_GROUP_BYTES, deadline);
        if (selected == null) return false;
        if (use != null) attachmentPreparation.locate(use);
        accept(selected);
        processedExtras++;
        return true;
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

    /** 总需在SOURCE坐标解释；实例现场目标由选择器按facts.transform另行有界准备，共享同一正文。 */
    private boolean advanceEntity(long deadline) throws IOException {
        long ordinal = processedExtras - body.attachmentCount();
        if (selectingExtra == null) {
            if (System.nanoTime() >= deadline) return false;
            RecordRef ref = body.entityReference(ordinal);
            if (body.recordMemoryBytes(ref) > MAX_GROUP_BYTES) return rejectEntity();
            if (System.nanoTime() >= deadline) return false;
            selectingExtra = body.entity(ordinal);
        }
        if (selectingExtraUnit == null) {
            ConstructionData.Interpreter interpreter = resolver.interpreter(selectingExtra);
            if (interpreter == null) interpreter = resolver.defaultInterpreter();
            ConstructionData.Prepared prepared = entityPreparation.prepare(body, selectingExtra, MAX_GROUP_BYTES,
                ConstructionPreparation.TARGET_BYTES, interpreter, SOURCE, deadline);
            if (prepared.minimum > MAX_GROUP_BYTES) return rejectEntity();
            if (prepared.targets.isEmpty()) return false;
            ConstructionData.Target target = prepared.targets.get(0);
            if (use != null) use.at(target.x, target.y, target.z);
            selectingExtraUnit = new Unit(selectingExtra, Collections.emptyList(), target);
            selectingExtraBytes = prepared.bytes;
        }
        if (selectingExtraFull == null) {
            long declared = resolver.resolutionBytes(selectingExtraUnit);
            // 旧能力未细化声明时只租用本单元已实际取得的剩余额度，保持原resolve入口可用。
            long workspace = declared < 0 ? MAX_GROUP_BYTES - selectingExtraBytes : declared;
            if (workspace > MAX_GROUP_BYTES - selectingExtraBytes) return rejectEntity();
            if (System.nanoTime() >= deadline) return false;
            selectingExtraFull = resolver.resolve(selectingExtraUnit);
            long bytes = selectingExtraFull.memoryBytes();
            if (bytes > workspace) {
                if (declared < 0) return rejectEntity();
                throw new IllegalStateException("实体材料解算结果超过能力声明");
            }
            selectingExtraBytes = Math.addExact(selectingExtraBytes, bytes);
        }
        Resolution selected = selection == null ? selectingExtraFull
            : selection.extra(body, selectingExtraUnit, selectingExtraFull, selectingExtraBytes);
        if (selected == null) return false;
        clearExtra();
        accept(selected);
        processedExtras++;
        return true;
    }

    private boolean rejectEntity() {
        clearExtra();
        accept(Resolution.unresolved());
        processedExtras++;
        return true;
    }

    private void clearExtra() {
        entityPreparation.clear();
        selectingExtra = null;
        selectingExtraFull = null;
        selectingExtraUnit = null;
        selectingExtraBytes = 0;
    }

    private void closeBody() throws IOException {
        clearPreparation();
        attachmentPreparation.clear();
        clearExtra();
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
            if (rows != null) rows.close();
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

    private void entry(long x, long y, long z, RecordRef ref, ContentRecord decoded) throws IOException {
        // 总需单元的全部行消费完才读取下一格；命中缓存、跨片准备和组合叶均保留实际格位。
        if (use != null) use.at(x, y, z);
        Resolution cached = selection == null ? entries.get(ref) : null;
        if (cached != null) {
            accept(cached);
            return;
        }
        ContentRecord record = decoded == null ? body.record(ref) : decoded;
        if (selection != null) {
            selectAt(x, y, z, record);
            return;
        }
        if (resolver.positionDependent(record)) {
            ConstructionData.Interpreter interpreter = resolver.interpreter(record);
            if (interpreter == null)
                accept(resolver.resolveAt(body, x, y, z, new Unit(record, Collections.emptyList())));
            else {
                preparing = new ConstructionData.Target(x, y, z, record.ref);
                preparingInterpreter = interpreter;
            }
            return;
        }
        Resolution resolution = resolver.resolve(new Unit(record, Collections.emptyList()));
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
        accept(resolution);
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

    private void selectAt(long x, long y, long z, ContentRecord record) {
        selectingX = x;
        selectingY = y;
        selectingZ = z;
        selecting = new Unit(record, Collections.emptyList());
        selectingFull = Resolution.empty();
    }

    private void cell(long x, long y, long z, RecordRef ref) throws IOException {
        check();
        if (ContentRecord.ENTRY.equals(ref.partition) || ContentRecord.SOURCE.equals(ref.partition)) {
            if (marks != null && marks.hasCell(position(x, y, z))) return;
            entry(x, y, z, ref, null);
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
