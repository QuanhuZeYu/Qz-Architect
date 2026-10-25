package club.heiqi.qz_architect.client.placement;

import club.heiqi.qz_architect.blueprint.ghost.TargetRenderState;

import java.util.ArrayDeque;
import java.util.BitSet;
import java.util.Arrays;
import java.util.Queue;
import java.util.Objects;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.blueprint.ghost.CellGhostMeshCompiler;
import club.heiqi.qz_architect.blueprint.ghost.CellGhostMeshCompiler.Result;
import club.heiqi.qz_architect.blueprint.ghost.GhostMesh;
import club.heiqi.qz_architect.blueprint.ghost.VoxelSurfaceMesher;
import club.heiqi.qz_architect.blueprint.model.Blueprint;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.CellRange;
import club.heiqi.qz_architect.blueprint.model.CubicCell;
import club.heiqi.qz_architect.blueprint.placement.RegionBounds;
import club.heiqi.qz_architect.blueprint.placement.PlacementScope;
import club.heiqi.qz_architect.blueprint.placement.ScopedCellRanges;
import club.heiqi.qz_architect.client.render.DirectGlGhostBackend;
import club.heiqi.qz_architect.client.render.GhostRenderContext;
import club.heiqi.qz_architect.integration.minecraft.client.ClientGhostModels;
import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;
import net.minecraft.client.multiplayer.ChunkProviderClient;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.world.chunk.Chunk;

/**
 * 持有一份只读预览来源的 cell mesh、冲突扫描和 GPU generation。
 *
 * <p><b>作用域裁剪</b>：会话的层规格（{@link PlacementScope}）是「服务端实际会遍历与写入的范围」，
 * 因此扫描、可表达性判定、冲突读数与渲染都必须落在同一个域内——域外 cell 不扫描、不编译、不渲染，
 * 读数（{@link PlacementGhostStats}）也只统计域内格。否则面板上的「本地预检」会覆盖服务端根本不会
 * 触碰的格，给出与事务边界不一致的数字。</p>
 */
@SideOnly(Side.CLIENT)
public final class PlacementGhostPreview {

    private final GhostPreviewSource source;
    private final Blueprint blueprint;
    private final BlueprintHeader header;
    private final CellGhostMeshCompiler compiler;
    /** 模型解析走扩展点：内置原版形状适配是兜底贡献者，插件按内容 ID 注册即可优先命中。 */
    private final club.heiqi.qz_architect.blueprint.ghost.GhostModelResolver resolver;
    private final DirectGlGhostBackend backend;
    /** 可选的服务端逐格事实；绑定后扫描器不再读取 WorldClient 判定匹配。 */
    private ProjectionTargetView authoritativeView;
    private final BitSet[] occupied;
    private final BitSet[] unknown;
    private final boolean[] conflictDirty;
    private final BitSet[] modeledPositions;
    private final boolean[] conflictQueued;
    private final int[] unsupportedCounts;
    /** 每 cell 的占用/未知计数（与 BitSet 同步维护，避免每帧遍历 4096 位）。 */
    private final int[] occupiedCounts;
    private final int[] unknownCounts;
    private final BitSet reportedScanFailures;
    private final Queue<Integer> conflictQueue = new ArrayDeque<Integer>();
    /** 仅登记已有首次编译结果的 cell；去重位与队列均受 header 的 cell 数量约束。 */
    private final Queue<Integer> modelQueue = new ArrayDeque<Integer>();
    private final BitSet modelQueued = new BitSet();
    private long authoritativeRevision;
    private boolean dirtyModelTurn = true;
    private ScopedCellRanges ranges;
    private long modelGeneration = 1L;
    /** 成功发布的逻辑 cell；仅由绑定目标的 owning marker 消费，容量受 header 约束。 */
    private final BitSet geometryDirty = new BitSet();
    private int geometryDirtyCursor;
    private long conflictGeneration = 1L;
    private int nextModelCell;
    private int nextScanCell;
    private int originX;
    private int originY;
    private int originZ;
    private int totalUnsupported;
    private long totalOccupied;
    private long totalUnknown;
    private boolean conflictTurn = true;

    public PlacementGhostPreview(ClientPlacementSession session) {
        this((GhostPreviewSource) session);
    }

    public PlacementGhostPreview(GhostPreviewSource source) {
        this.source = Objects.requireNonNull(source, "source");
        resolver = ClientGhostModels.resolvers(source.getRules());
        blueprint = source.getBlueprint();
        header = blueprint.getHeader();
        compiler = new CellGhostMeshCompiler(blueprint);
        ranges = ScopedCellRanges.of(source.scope(), header);
        int count = Math.toIntExact(header.getCellCount());
        modeledPositions = new BitSet[count];
        backend = new DirectGlGhostBackend(count);
        occupied = new BitSet[count];
        unknown = new BitSet[count];
        conflictDirty = new boolean[count];
        conflictQueued = new boolean[count];
        unsupportedCounts = new int[count];
        occupiedCounts = new int[count];
        unknownCounts = new int[count];
        reportedScanFailures = new BitSet(count);
        RegionBounds bounds = source.getBounds();
        originX = bounds.minX();
        originY = bounds.minY();
        originZ = bounds.minZ();
        initializeUnknown();
    }

    public boolean belongsTo(ClientPlacementSession candidate) {
        return candidate != null && source == candidate && blueprint == candidate.getBlueprint();
    }

    public void setAuthoritativeTargetView(ProjectionTargetView view) {
        if (view != null && !source.acceptsProjectionTarget(view)) {
            throw new IllegalArgumentException("Target view does not belong to the ghost preview source");
        }
        if (authoritativeView == view) { return; }
        authoritativeView = view;
        invalidateModels();
        nextScanCell = 0;
        conflictGeneration++;
        if (conflictGeneration == 0L) { conflictGeneration = 1L; }
        conflictQueue.clear();
        reportedScanFailures.clear();
        totalUnsupported = 0;
        Arrays.fill(unsupportedCounts, 0);
        for (int cell = 0; cell < conflictQueued.length; cell++) {
            conflictDirty[cell] = false;
            conflictQueued[cell] = false;
        }
        initializeUnknown();
    }

    /**
     * 普通观察 delta 只重编受影响 cell，保留首次顺序进度和当前 GPU generation。
     * dirtyCells 只读克隆；marker 继续独占 pollDirtyCell，不在这里消费它的工作。
     */
    public void syncAuthoritativeChanges() {
        syncOrigin();
        syncScope();
        if (authoritativeView == null || authoritativeView.isReleased()) return;
        long revision = authoritativeView.getRevision();
        if (revision == authoritativeRevision) return;
        if (nextModelCell > 0) {
            BitSet dirty = authoritativeView.dirtyCells();
            if (dirty.isEmpty()) {
                // marker 已消费过 dirty 时仍有修复通道，只重编已初编 cell，不重启全域。
                for (int cell = 0; cell < nextModelCell; cell++) markModelDirty(cell);
            } else {
                for (int index = dirty.nextSetBit(0); index >= 0; index = dirty.nextSetBit(index + 1)) {
                    long x = (long) authoritativeView.worldX(index) - originX;
                    long y = (long) authoritativeView.worldY(index) - originY;
                    long z = (long) authoritativeView.worldZ(index) - originZ;
                    markModelNeighborhood(x, y, z);
                }
            }
        }
        // 未初编 cell 会在自己的顺序位置直接读取最新 mask，无需重复排队。
        authoritativeRevision = revision;
    }

    private void markModelNeighborhood(long x, long y, long z) {
        if (x < 0L || y < 0L || z < 0L
            || x >= header.getSizeX() || y >= header.getSizeY() || z >= header.getSizeZ()) return;
        long minX = Math.max(0L, x - 1L) / CubicCell.EDGE;
        long minY = Math.max(0L, y - 1L) / CubicCell.EDGE;
        long minZ = Math.max(0L, z - 1L) / CubicCell.EDGE;
        long maxX = Math.min(header.getSizeX() - 1L, x + 1L) / CubicCell.EDGE;
        long maxY = Math.min(header.getSizeY() - 1L, y + 1L) / CubicCell.EDGE;
        long maxZ = Math.min(header.getSizeZ() - 1L, z + 1L) / CubicCell.EDGE;
        for (long cy = minY; cy <= maxY; cy++) {
            for (long cz = minZ; cz <= maxZ; cz++) {
                for (long cx = minX; cx <= maxX; cx++) {
                    markModelDirty((int) ((cy * header.getCellCountZ() + cz) * header.getCellCountX() + cx));
                }
            }
        }
    }

    private void markModelDirty(int cell) {
        if (cell >= nextModelCell || modeledPositions[cell] == null || ranges.range(cell) == null
            || modelQueued.get(cell)) return;
        modelQueued.set(cell);
        modelQueue.add(Integer.valueOf(cell));
    }

    public ProjectionTargetView getAuthoritativeTargetView() {
        return authoritativeView;
    }

    /** 与授权目标共享 AABB 最小点、尺寸和 X/Z/Y 的 cell 索引；切换消费者须先全失效。 */
    public int pollGeometryDirtyCell() {
        int cell = geometryDirty.nextSetBit(geometryDirtyCursor);
        if (cell < 0) cell = geometryDirty.nextSetBit(0);
        if (cell >= 0) {
            geometryDirty.clear(cell);
            geometryDirtyCursor = cell + 1;
        }
        return cell;
    }

    /** 模型尚未编译到的 MISSING 格仍由 renderer 以 marker 保持可见。 */
    public boolean hasCompiledModelAt(int worldX, int worldY, int worldZ) {
        return compiledModelPresenceAt(worldX, worldY, worldZ) > 0;
    }

    /** -1 表示尚无可用编译结果，0 表示无模型，1 表示已有模型。 */
    private int compiledModelPresenceAt(int worldX, int worldY, int worldZ) {
        long localX = (long) worldX - originX;
        long localY = (long) worldY - originY;
        long localZ = (long) worldZ - originZ;
        if (localX < 0L || localY < 0L || localZ < 0L
            || localX >= header.getSizeX() || localY >= header.getSizeY() || localZ >= header.getSizeZ()) {
            return -1;
        }
        int cellX = (int) (localX / CubicCell.EDGE);
        int cellY = (int) (localY / CubicCell.EDGE);
        int cellZ = (int) (localZ / CubicCell.EDGE);
        int cell = (int) ((cellY * header.getCellCountZ() + cellZ) * header.getCellCountX() + cellX);
        if (cell >= nextModelCell || ranges.range(cell) == null || modeledPositions[cell] == null) {
            return -1;
        }
        int localIndex = CubicCell.localIndex((int) (localX % CubicCell.EDGE),
            (int) (localY % CubicCell.EDGE), (int) (localZ % CubicCell.EDGE));
        return modeledPositions[cell].get(localIndex) ? 1 : 0;
    }

    public void scanNextCell(WorldClient world) {
        syncOrigin();
        syncScope();
        int cellIndex = nextScanCell;
        nextScanCell = (nextScanCell + 1) % occupied.length;
        CellRange range = ranges.range(cellIndex);
        BitSet nextOccupied = new BitSet(CubicCell.VOLUME);
        BitSet nextUnknown = new BitSet(CubicCell.VOLUME);
        if (range != null) {
            int cellX = originX + (int) header.getCellX(cellIndex) * CubicCell.EDGE;
            int cellY = originY + (int) header.getCellY(cellIndex) * CubicCell.EDGE;
            int cellZ = originZ + (int) header.getCellZ(cellIndex) * CubicCell.EDGE;
            try {
                if (authoritativeView != null) {
                    scanAuthoritative(nextUnknown, cellX, cellY, cellZ, range);
                } else if (!chunksLoaded(
                    world, cellX + range.minX(), cellZ + range.minZ(), range.widthX(), range.widthZ())) {
                    fill(nextUnknown, range);
                } else {
                    for (int y = range.minY(); y < range.maxY(); y++) {
                        for (int z = range.minZ(); z < range.maxZ(); z++) {
                            for (int x = range.minX(); x < range.maxX(); x++) {
                                if (!world.isAirBlock(cellX + x, cellY + y, cellZ + z)) {
                                    nextOccupied.set(CubicCell.localIndex(x, y, z));
                                }
                            }
                        }
                    }
                }
                reportedScanFailures.clear(cellIndex);
            } catch (RuntimeException | LinkageError failure) {
                fill(nextUnknown, range);
                if (!reportedScanFailures.get(cellIndex)) {
                    reportedScanFailures.set(cellIndex);
                    QzArchitect.LOG.warn("Ghost conflict scan marked cell " + cellIndex + " as unknown", failure);
                }
            }
        }
        if (!nextOccupied.equals(occupied[cellIndex]) || !nextUnknown.equals(unknown[cellIndex])) {
            totalOccupied -= occupiedCounts[cellIndex];
            totalUnknown -= unknownCounts[cellIndex];
            occupiedCounts[cellIndex] = nextOccupied.cardinality();
            unknownCounts[cellIndex] = nextUnknown.cardinality();
            totalOccupied += occupiedCounts[cellIndex];
            totalUnknown += unknownCounts[cellIndex];
            occupied[cellIndex] = nextOccupied;
            unknown[cellIndex] = nextUnknown;
            markConflictDirty(cellIndex);
        }
    }

    /**
     * 在时间预算内尽量推进冲突扫描（至少推进一个 cell）。
     *
     * <p>扫描单个 cell 是 O(16³) 的工作量，固定「每 tick 一个 cell」会让大蓝图的预检读数按
     * 20 cell/s 爬行（4096 cell ≈ 205 s），而机器快慢并不写死在代码里。预算把速率交给实际耗时，
     * 同时用调用方给的截止时刻兜住主线程开销。</p>
     *
     * <p>单 cell 是最小推进单位（cell 内部不可中断）；轮转式重扫是既有语义——世界会变，
     * 因此扫描永远在域内轮转，预算只决定这一 tick 推进到哪。</p>
     *
     * @param world         客户端世界
     * @param deadlineNanos {@link System#nanoTime()} 语义的截止时刻
     */
    public void scanUntil(WorldClient world, long deadlineNanos) {
        // 同一 tick 的世界读数不会因重复绕圈更准确；小蓝图扫完一轮立即让出预算。
        int remaining = occupied.length;
        do {
            scanNextCell(world);
        } while (--remaining > 0 && System.nanoTime() - deadlineNanos < 0L);
    }

    /**
     * 在时间预算内尽量推进网格编译（至少推进一个 cell）。
     *
     * <p>与 {@link #scanUntil(WorldClient, long)} 同为时间预算，但编译（网格化 + GL 显示列表）单次更贵、
     * 且跑在渲染阶段——超支直接表现为掉帧，因此每次推进的数量天然更少。稳态（模型编完、冲突队列空）下
     * 立即返回，不白烧预算。</p>
     *
     * @param deadlineNanos {@link System#nanoTime()} 语义的截止时刻
     */
    public void compileUntil(long deadlineNanos) {
        boolean advanced = compileNextCell();
        // 截止判定一律用「差值 < 0」，不用「当前 < 截止」：System.nanoTime() 可以回绕（其 javadoc
        // 明确要求用差值比较），差值形式在有符号回绕下仍然正确。
        while (advanced && System.nanoTime() - deadlineNanos < 0L) {
            advanced = compileNextCell();
        }
    }

    /**
     * 推进一个 cell 的网格编译。
     *
     * @return 是否真的推进了一次（{@code false} = 模型已全部编译且冲突队列为空，本轮无事可做）
     */
    public boolean compileNextCell() {
        syncOrigin();
        syncScope();
        if (conflictTurn && compileQueuedConflict()) {
            conflictTurn = false;
            return true;
        }
        while (nextModelCell < occupied.length && ranges.range(nextModelCell) == null) {
            nextModelCell++;
        }
        if (dirtyModelTurn && compileQueuedModel()) {
            dirtyModelTurn = false;
            conflictTurn = true;
            return true;
        }
        if (nextModelCell < occupied.length) {
            compileModel(nextModelCell);
            nextModelCell++;
            dirtyModelTurn = true;
            conflictTurn = true;
            return true;
        }
        if (compileQueuedModel()) {
            dirtyModelTurn = false;
            conflictTurn = true;
            return true;
        }
        return compileQueuedConflict();
    }

    private void compileModel(int cell) {
        CellRange range = ranges.range(cell);
        BitSet authoritativeModelMask = authoritativeView == null ? null : missingModelMask(cell, range);
        Result result = authoritativeModelMask == null
            ? compiler.compile(cell, resolver, range)
            : compiler.compile(cell, resolver, range, authoritativeModelMask);
        GhostMesh diagnostic = VoxelSurfaceMesher.mesh(result.getUnsupported(), result.getRange(), 0xFF26D9, 1.0F);
        backend.compileModel(cell, result.getMesh(), diagnostic, modelGeneration);
        modeledPositions[cell] = result.getModeledPositions();
        geometryDirty.set(cell);
        totalUnsupported -= unsupportedCounts[cell];
        unsupportedCounts[cell] = result.getUnsupportedCount();
        totalUnsupported += unsupportedCounts[cell];
    }

    private boolean compileQueuedModel() {
        Integer queued = modelQueue.peek();
        if (queued == null) return false;
        // 新列表成功后才解除 dirty，失败保留队首责任与旧可绘模型。
        compileModel(queued.intValue());
        modelQueue.remove();
        modelQueued.clear(queued.intValue());
        return true;
    }

    public void render(double renderX, double renderY, double renderZ, int atlasTexture) {
        render(renderX, renderY, renderZ, atlasTexture, GhostRenderContext.fixedFunction());
    }

    public void render(double renderX, double renderY, double renderZ, int atlasTexture, GhostRenderContext context) {
        syncOrigin();
        syncScope();
        backend.render(header, originX, originY, originZ, renderX, renderY, renderZ,
            atlasTexture, source.isForce(), context, modelGeneration, conflictGeneration);
    }

    public void invalidateModels() {
        geometryDirty.set(0, modeledPositions.length);
        modelGeneration++;
        if (modelGeneration == 0L) {
            modelGeneration = 1L;
        }
        nextModelCell = 0;
        modelQueue.clear();
        modelQueued.clear();
        dirtyModelTurn = true;
        authoritativeRevision = authoritativeView == null ? 0L : authoritativeView.getRevision();
        Arrays.fill(modeledPositions, null);
    }

    public void dispose() {
        nextModelCell = 0;
        modelQueue.clear();
        modelQueued.clear();
        Arrays.fill(modeledPositions, null);
        geometryDirty.clear();
        backend.dispose();
    }

    /**
     * 只读统计快照（本地预检读数）。
     *
     * <p>总数、占用数、未知数都是增量维护的计数，取快照不遍历 BitSet，可以在每帧调用；
     * 口径是<b>当前作用域内</b>的格数（层规格下不等于整份蓝图体积）。</p>
     */
    public PlacementGhostStats stats() {
        return new PlacementGhostStats(ranges.volume(), totalOccupied, totalUnknown, totalUnsupported);
    }

    private void scanAuthoritative(BitSet unknownMask, int cellX, int cellY, int cellZ, CellRange range) {
        for (int y = range.minY(); y < range.maxY(); y++) {
            for (int z = range.minZ(); z < range.maxZ(); z++) {
                for (int x = range.minX(); x < range.maxX(); x++) {
                    TargetRenderState state = authoritativeView.stateAtWorld(cellX + x, cellY + y, cellZ + z);
                    if (state == TargetRenderState.UNOBSERVED
                        || state == TargetRenderState.CONTENT_PENDING
                        || state == TargetRenderState.UNSUPPORTED) {
                        unknownMask.set(CubicCell.localIndex(x, y, z));
                    }
                }
            }
        }
    }

    private BitSet missingModelMask(int cell, CellRange range) {
        int cellX = originX + (int) header.getCellX(cell) * CubicCell.EDGE;
        int cellY = originY + (int) header.getCellY(cell) * CubicCell.EDGE;
        int cellZ = originZ + (int) header.getCellZ(cell) * CubicCell.EDGE;
        BitSet mask = new BitSet(CubicCell.VOLUME);
        for (int y = range.minY(); y < range.maxY(); y++) {
            for (int z = range.minZ(); z < range.maxZ(); z++) {
                for (int x = range.minX(); x < range.maxX(); x++) {
                    TargetRenderState state = authoritativeView.stateAtWorld(cellX + x, cellY + y, cellZ + z);
                    if (state == TargetRenderState.MISSING) {
                        mask.set(CubicCell.localIndex(x, y, z));
                    }
                }
            }
        }
        return mask;
    }

    private void compileConflict(int cell) {
        CellRange range = ranges.range(cell);
        if (range == null) {
            return;
        }
        BitSet occupiedMask = occupied[cell] == null ? new BitSet(CubicCell.VOLUME) : occupied[cell];
        BitSet unknownMask = unknown[cell] == null ? new BitSet(CubicCell.VOLUME) : unknown[cell];
        backend.compileConflict(
            cell,
            VoxelSurfaceMesher.mesh(occupiedMask, range, 0xFFFFFF, 1.0F),
            // 权威待确认/内容提示统一走 ProjectionMarkerPreview，不能再由旧 UNKNOWN 层画成整格冲突框。
            VoxelSurfaceMesher.mesh(authoritativeView == null ? unknownMask : new BitSet(), range, 0xFFFFFF, 1.0F),
            conflictGeneration);
    }

    private void syncOrigin() {
        RegionBounds bounds = source.getBounds();
        if (originX == bounds.minX() && originY == bounds.minY() && originZ == bounds.minZ()) {
            return;
        }
        originX = bounds.minX();
        originY = bounds.minY();
        originZ = bounds.minZ();
        geometryDirty.set(0, modeledPositions.length);
        conflictGeneration++;
        if (conflictGeneration == 0L) {
            conflictGeneration = 1L;
        }
        nextScanCell = 0;
        conflictQueue.clear();
        reportedScanFailures.clear();
        for (int cell = 0; cell < occupied.length; cell++) {
            occupied[cell] = new BitSet(CubicCell.VOLUME);
            unknown[cell] = new BitSet(CubicCell.VOLUME);
            conflictDirty[cell] = false;
            conflictQueued[cell] = false;
        }
        initializeUnknown();
    }

    /**
     * 作用域（层规格）变化时重建。
     *
     * <p>与 {@link #syncOrigin()} 分开：原点变化不改域，作用域变化会改变哪些 cell 有效，且必须释放
     * 域外 cell 已编译的显示列表——否则旧模型会留在 GPU 上继续被渲染（内容是对的，但属于用户已经
     * 排除的层）。</p>
     */
    private void syncScope() {
        PlacementScope next = source.scope();
        if (next.equals(ranges.getScope())) {
            return;
        }
        ranges = ScopedCellRanges.of(next, header);
        invalidateModels();
        conflictGeneration++;
        if (conflictGeneration == 0L) {
            conflictGeneration = 1L;
        }
        nextScanCell = 0;
        conflictQueue.clear();
        reportedScanFailures.clear();
        // 作用域变化让全部模型失效（invalidateModels），域内 cell 会按新范围重编并重新累计「不可表达」，
        // 所以**按 cell 维护的全部状态**都要在这里清零：漏掉任何一项，读数就会把域外 cell 的历史贡献
        // 一直算进去（例如收窄到单层后「无法表达 N 格」仍显示整份蓝图的累计值）。
        // 不能只放进 initializeUnknown()——它也被 syncOrigin() 调用，而原点变化不使模型失效、
        // 内容仍有效，在那里归零会让读数在重扫完成前假性归零。
        totalUnsupported = 0;
        for (int cell = 0; cell < occupied.length; cell++) {
            if (!ranges.isInScope(cell)) {
                backend.clearCell(cell);
            }
            unsupportedCounts[cell] = 0;
            conflictDirty[cell] = false;
            conflictQueued[cell] = false;
        }
        initializeUnknown();
    }

    private boolean compileQueuedConflict() {
        // 权威目标的提示由 marker 独占，空冲突列表无需逐 cell 编译。
        if (authoritativeView != null) return false;
        Integer queued = conflictQueue.poll();
        if (queued == null) {
            return false;
        }
        int cell = queued.intValue();
        conflictQueued[cell] = false;
        if (conflictDirty[cell]) {
            compileConflict(cell);
            conflictDirty[cell] = false;
        }
        return true;
    }

    private void initializeUnknown() {
        totalOccupied = 0L;
        totalUnknown = 0L;
        for (int cell = 0; cell < unknown.length; cell++) {
            occupied[cell] = new BitSet(CubicCell.VOLUME);
            unknown[cell] = new BitSet(CubicCell.VOLUME);
            occupiedCounts[cell] = 0;
            CellRange range = ranges.range(cell);
            if (range == null) {
                unknownCounts[cell] = 0;
                conflictDirty[cell] = false;
                conflictQueued[cell] = false;
                continue;
            }
            fill(unknown[cell], range);
            unknownCounts[cell] = (int) range.volume();
            totalUnknown += unknownCounts[cell];
            markConflictDirty(cell);
        }
    }

    private void markConflictDirty(int cell) {
        conflictDirty[cell] = true;
        if (!conflictQueued[cell]) {
            conflictQueued[cell] = true;
            conflictQueue.add(Integer.valueOf(cell));
        }
    }

    private static boolean chunksLoaded(WorldClient world, int minX, int minZ, int sizeX, int sizeZ) {
        if (world.getChunkProvider() == null || world.getChunkProvider().getClass() != ChunkProviderClient.class) {
            return false;
        }
        ChunkProviderClient provider = (ChunkProviderClient) world.getChunkProvider();
        int minChunkX = minX >> 4;
        int maxChunkX = minX + sizeX - 1 >> 4;
        int minChunkZ = minZ >> 4;
        int maxChunkZ = minZ + sizeZ - 1 >> 4;
        for (int chunkX = minChunkX; chunkX <= maxChunkX; chunkX++) {
            for (int chunkZ = minChunkZ; chunkZ <= maxChunkZ; chunkZ++) {
                Chunk chunk = provider.provideChunk(chunkX, chunkZ);
                if (chunk == null || chunk.isEmpty() || !chunk.isChunkLoaded || !chunk.isAtLocation(chunkX, chunkZ)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static void fill(BitSet target, CellRange range) {
        for (int y = range.minY(); y < range.maxY(); y++) {
            for (int z = range.minZ(); z < range.maxZ(); z++) {
                for (int x = range.minX(); x < range.maxX(); x++) {
                    target.set(CubicCell.localIndex(x, y, z));
                }
            }
        }
    }
}
