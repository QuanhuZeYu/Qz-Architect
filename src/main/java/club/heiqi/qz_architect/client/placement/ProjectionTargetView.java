package club.heiqi.qz_architect.client.placement;

import club.heiqi.qz_architect.blueprint.ghost.TargetRenderState;
import club.heiqi.qz_architect.network.ObservationDelta;

import java.util.Arrays;
import java.util.BitSet;
import java.util.Objects;

import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProjectionBox;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProjectionReadout;
import club.heiqi.qz_architect.server.ObservationInvalidation;

/**
 * 一份已授权投影的逐格状态视图。
 *
 * <p>此类只保存服务端观察事实和有限 dirty 位。它不读取客户端世界、不参与执行权限、计价或结算。
 * 目标/规则/连接代变化时旧状态被清空；区块失效后旧 SATISFIED 立即回到 UNOBSERVED。</p>
 */
public final class ProjectionTargetView {

    public static final int MAX_CELLS = 1_048_576;
    public static final int MAX_RESYNC_CELLS_PER_MAINTENANCE = ObservationDelta.MAX_STATES;

    public enum RenderMode { NONE, MODEL, LIGHTWEIGHT_MARKER, PENDING_MARKER, POSITION_MARKER }

    private final long projectionId;
    private final int minX;
    private final int minY;
    private final int minZ;
    private final int sizeX;
    private final int sizeY;
    private final int sizeZ;
    private final TargetRenderState[] states;
    private final boolean coarseFallback;
    private final long[] factSequences;
    private final long[] invalidatedThrough;
    private final BitSet dirty = new BitSet();
    private final BitSet renderable = new BitSet();
    private final long[] counts = new long[TargetRenderState.values().length];
    private ProjectionReadout readout;
    private long targetGeneration;
    private long ruleGeneration;
    private long observationGeneration;
    private long connectionEpoch;
    private long chunkEpoch;
    private long batch;
    private boolean hasGeneration;
    private boolean released;
    private boolean accepted;
    private boolean lastApplyAccepted;
    private int renderCursor;
    private int lastMarkerProbes;
    private long revision = 1L;
    private long summaryInvalidatedThrough = -1L;
    private long summaryFactSequence = -1L;
    private long lastResyncThrough = -1L;
    private int pendingResyncCursor = -1;
    private long pendingResyncSequence = -1L;
    private boolean pendingResyncIncludeIgnored;
    private boolean pendingResyncForce;

    public ProjectionTargetView(ProjectionReadout readout) {
        this.readout = Objects.requireNonNull(readout, "readout");
        projectionId = readout.getId();
        ProjectionBox box = readout.getBox();
        if (box == null) {
            minX = minY = minZ = 0;
            sizeX = sizeY = sizeZ = 0;
            states = new TargetRenderState[0];
            coarseFallback = false;
        } else {
            minX = box.getMinX();
            minY = box.getMinY();
            minZ = box.getMinZ();
            long width = (long) box.getMaxX() - box.getMinX() + 1L;
            long height = (long) box.getMaxY() - box.getMinY() + 1L;
            long depth = (long) box.getMaxZ() - box.getMinZ() + 1L;
            long volume = boundedVolume(width, height, depth);
            if (width > Integer.MAX_VALUE || height > Integer.MAX_VALUE || depth > Integer.MAX_VALUE
                || volume < 0L) {
                sizeX = sizeY = sizeZ = 0;
                states = new TargetRenderState[0];
                coarseFallback = true;
            } else {
                sizeX = (int) width;
                sizeY = (int) height;
                sizeZ = (int) depth;
                states = new TargetRenderState[(int) volume];
                coarseFallback = false;
            }
        }
        factSequences = new long[states.length];
        Arrays.fill(factSequences, -1L);
        invalidatedThrough = new long[states.length];
        Arrays.fill(invalidatedThrough, -1L);
        Arrays.fill(states, TargetRenderState.UNOBSERVED);
        counts[TargetRenderState.UNOBSERVED.ordinal()] = states.length;
        dirty.set(0, states.length);
        renderable.set(0, states.length);
    }

    /** 注册服务端授权摘要；没有逐格 delta 时只保持 UNOBSERVED。 */
    public ProjectionTargetView observeReadout(ProjectionReadout nextReadout) {
        if (released || nextReadout == null || nextReadout.getId() != projectionId
            || !nextReadout.getObservation().isPresent()) {
            return this;
        }
        ProjectionReadout.ObservationSummary observation = nextReadout.getObservation();
        ProjectionReadout.ObservationSummary current = readout.getObservation();
        if (current.isPresent() && observation.getConnectionEpoch() == current.getConnectionEpoch()
            && (observation.getTargetGeneration() < current.getTargetGeneration()
                || observation.getRuleGeneration() < current.getRuleGeneration()
                || observation.getObservationGeneration() < current.getObservationGeneration()
                || observation.getChunkEpoch() < current.getChunkEpoch() || observation.getBatch() < current.getBatch())) {
            return this;
        }
        if (current.isPresent() && (observation.getTargetGeneration() != current.getTargetGeneration()
            || observation.getRuleGeneration() != current.getRuleGeneration()
            || observation.getConnectionEpoch() != current.getConnectionEpoch()
            || observation.getObservationGeneration() != current.getObservationGeneration()
            || observation.getChunkEpoch() != current.getChunkEpoch())) {
            clearStates();
            hasGeneration = false;
        }
        if (current.isPresent() && observation.getConnectionEpoch() != current.getConnectionEpoch()) {
            summaryInvalidatedThrough = -1L;
            summaryFactSequence = -1L;
        }
        readout = nextReadout;
        accepted = true;
        return this;
    }

    public ProjectionTargetView apply(ProjectionReadout nextReadout, ObservationDelta delta) {
        lastApplyAccepted = false;
        if (released || nextReadout == null || nextReadout.getId() != projectionId) { return this; }
        ProjectionReadout.ObservationSummary observation = nextReadout.getObservation();
        if (!observation.isPresent() || delta == null || delta.getProjectionId() != projectionId
            || !delta.hasGeneration() || delta.getInvalidationSequence() < 0L) { return this; }
        if (!delta.matches(observation)) { return this; }
        ProjectionReadout.ObservationSummary current = readout.getObservation();
        if (current.isPresent() && (delta.getConnectionEpoch() != current.getConnectionEpoch()
            || delta.getTargetGeneration() < current.getTargetGeneration() || delta.getRuleGeneration() < current.getRuleGeneration()
            || delta.getObservationGeneration() < current.getObservationGeneration()
            || delta.getChunkEpoch() < current.getChunkEpoch() || delta.getBatch() < current.getBatch())) { return this; }
        if (hasGeneration && delta.getConnectionEpoch() != connectionEpoch) { return this; }
        if (hasGeneration && delta.getTargetGeneration() < targetGeneration) { return this; }
        if (hasGeneration && delta.getRuleGeneration() < ruleGeneration) { return this; }
        if (hasGeneration && delta.getTargetGeneration() == targetGeneration
            && delta.getRuleGeneration() == ruleGeneration
            && (delta.getObservationGeneration() < observationGeneration
                || delta.getChunkEpoch() < chunkEpoch
                || delta.getBatch() < batch)) {
            return this;
        }
        boolean sameBatch = hasGeneration && delta.getBatch() == batch
            && delta.getTargetGeneration() == targetGeneration && delta.getRuleGeneration() == ruleGeneration
            && delta.getObservationGeneration() == observationGeneration && delta.getChunkEpoch() == chunkEpoch;
        if (sameBatch && delta.getInvalidationSequence() <= lastResyncThrough) {
            boolean freshPosition = false;
            for (ObservationDelta.CellState cell : delta.getStates().values()) {
                int index = cell.getIndex();
                if (index < states.length && delta.getInvalidationSequence() > factSequences[index]
                    && delta.getInvalidationSequence() >= invalidatedThrough[index]) { freshPosition = true; break; }
            }
            if (!freshPosition) { return this; }
        }
        boolean newTarget = hasGeneration && (delta.getTargetGeneration() != targetGeneration
            || delta.getRuleGeneration() != ruleGeneration);
        if (newTarget) {
            clearStates();
        }
        readout = nextReadout;
        targetGeneration = delta.getTargetGeneration();
        ruleGeneration = delta.getRuleGeneration();
        observationGeneration = delta.getObservationGeneration();
        connectionEpoch = delta.getConnectionEpoch();
        chunkEpoch = delta.getChunkEpoch();
        batch = delta.getBatch();
        hasGeneration = true;
        accepted = true;
        lastApplyAccepted = true;
        summaryFactSequence = Math.max(summaryFactSequence, delta.getInvalidationSequence());
        // readout 只携带有界事实页：水位前进但没有局部事件时，先保守失效未覆盖的旧事实。
        if (delta.getInvalidationSequence() > lastResyncThrough) {
            resyncThrough(delta.getInvalidationSequence());
        }
        for (ObservationDelta.CellState cell : delta.getStates().values()) {
            int index = cell.getIndex();
            if (index < 0 || index >= states.length
                || delta.getInvalidationSequence() < invalidatedThrough[index]
                || delta.getInvalidationSequence() < factSequences[index]
                || (sameBatch && delta.getInvalidationSequence() == factSequences[index])) { continue; }
            factSequences[index] = delta.getInvalidationSequence();
            setState(index, cell.getState());
        }
        return this;
    }

    public TargetRenderState stateAt(int index) {
        return index < 0 || index >= states.length ? TargetRenderState.UNOBSERVED : states[index];
    }

    public TargetRenderState stateAtWorld(int x, int y, int z) {
        int index = indexOf(x, y, z);
        return index < 0 ? TargetRenderState.UNOBSERVED : states[index];
    }

    public int cellCount() { return states.length; }
    public static long estimatedCellCount(ProjectionReadout readout) {
        if (readout == null || readout.getBox() == null) return 0L;
        ProjectionBox box = readout.getBox();
        long width = (long) box.getMaxX() - box.getMinX() + 1L;
        long height = (long) box.getMaxY() - box.getMinY() + 1L;
        long depth = (long) box.getMaxZ() - box.getMinZ() + 1L;
        long volume = boundedVolume(width, height, depth);
        return volume < 0L ? 0L : volume;
    }
    /** 超出单视图数组容量时保留 AABB/summary，明确这是范围级而非逐格视图。 */
    public boolean isCoarseFallback() { return coarseFallback; }
    public int getCellCount() { return states.length; }
    public int getMinX() { return minX; }
    public int getMinY() { return minY; }
    public int getMinZ() { return minZ; }
    public int getSizeX() { return sizeX; }
    public int getSizeY() { return sizeY; }
    public int getSizeZ() { return sizeZ; }
    public int worldX(int index) { return worldCoordinate(index, 0); }
    public int worldY(int index) { return worldCoordinate(index, 1); }
    public int worldZ(int index) { return worldCoordinate(index, 2); }
    public long getProjectionId() { return projectionId; }

    /**
     * 拾取用的原始包围盒；没有范围时为 {@code null}。
     *
     * <p>直接读当前 readout，不缓存：view 会在原地更新 readout（移动投影后范围会变），
     * 缓存的盒子会让拾取永远指向旧位置。</p>
     */
    public ProjectionBox getPickBox() { return readout == null ? null : readout.getBox(); }
    public boolean isAuthorized() { return accepted; }
    public boolean wasLastApplyAccepted() { return lastApplyAccepted; }
    public long getRevision() { return revision; }
    public boolean isReleased() { return released; }
    public ProjectionReadout getReadout() { return readout; }

    /** 全域摘要不同于有界逐格事实页；失效后只由覆盖同一失效流水位的事实重新确认。 */
    public ProjectionReadout.ObservationSummary observationSummary() {
        return !released && accepted && summaryInvalidatedThrough <= summaryFactSequence
            ? readout.getObservation() : ProjectionReadout.ObservationSummary.empty();
    }

    public void invalidateSummary(ObservationInvalidation invalidation) {
        if (acceptsInvalidation(invalidation)) {
            summaryInvalidatedThrough = Math.max(summaryInvalidatedThrough, invalidation.getSequence());
        }
    }
    public BitSet dirtyCells() { return (BitSet) dirty.clone(); }
    public int pollDirtyCell() {
        int index = dirty.nextSetBit(0);
        if (index >= 0) { dirty.clear(index); }
        return index;
    }
    public void markAllDirty() { dirty.set(0, states.length); }

    /** 以轮转游标提供有界 marker 工作量；隐藏状态不会进入渲染队列。 */
    public int nextRenderableCell() {
        if (renderable.isEmpty()) { return -1; }
        int index = renderable.nextSetBit(renderCursor);
        if (index < 0) { index = renderable.nextSetBit(0); }
        if (index < 0) { return -1; }
        renderCursor = index + 1;
        if (renderCursor >= states.length) { renderCursor = 0; }
        return index;
    }

    /** 只返回当前模型路径之外的 marker，避免模型格占用有限 marker 配额。 */
    public int nextMarkerCell(java.util.function.IntPredicate modelDrawable, int limit) {
        Objects.requireNonNull(modelDrawable, "modelDrawable");
        lastMarkerProbes = 0;
        int candidates = Math.min(states.length, Math.max(0, limit));
        while (candidates-- > 0) {
            int index = nextRenderableCell();
            if (index < 0) { return -1; }
            lastMarkerProbes++;
            RenderMode mode = renderMode(index, stateAt(index) == TargetRenderState.MISSING && modelDrawable.test(index), true);
            if (mode != RenderMode.MODEL && mode != RenderMode.NONE) { return index; }
        }
        return -1;
    }

    public int getLastMarkerProbeCount() { return lastMarkerProbes; }

    public boolean isTargetModelVisible(int index) {
        return stateAt(index) == TargetRenderState.MISSING;
    }

    public RenderMode renderMode(int index, boolean modelAvailable, boolean rendererHealthy) {
        switch (stateAt(index)) {
            case SATISFIED:
            case IGNORED:
                return RenderMode.NONE;
            case MISSING:
                return modelAvailable && rendererHealthy ? RenderMode.MODEL : RenderMode.POSITION_MARKER;
            case CONTENT_PENDING:
                return RenderMode.LIGHTWEIGHT_MARKER;
            case UNOBSERVED:
                return RenderMode.PENDING_MARKER;
            case UNSUPPORTED:
                return RenderMode.POSITION_MARKER;
            default:
                throw new IllegalStateException("Unknown target render state");
        }
    }

    /** 把区块或单格失效转换为待确认，不允许旧满足事实继续隐藏目标。 */
    public int invalidate(ObservationInvalidation invalidation) {
        if (!acceptsInvalidation(invalidation)) { return 0; }
        invalidateSummary(invalidation);
        if (invalidation.isProjectionInvalidation()) { return resyncThrough(invalidation.getSequence(), true); }
        int changed = 0;
        if (invalidation.getCell() != null) {
            int index = indexOf(invalidation.getCell().getX(), invalidation.getCell().getY(), invalidation.getCell().getZ());
            if (invalidateCell(index, invalidation.getSequence())) { changed++; }
            return changed;
        }
        ObservationInvalidation.ChunkPos chunk = invalidation.getChunk();
        long chunkMinX = (long) chunk.getX() * 16L;
        long chunkMaxX = chunkMinX + 15L;
        long chunkMinZ = (long) chunk.getZ() * 16L;
        long chunkMaxZ = chunkMinZ + 15L;
        long fromX = Math.max((long) minX, chunkMinX);
        long toX = Math.min((long) minX + sizeX - 1L, chunkMaxX);
        long fromZ = Math.max((long) minZ, chunkMinZ);
        long toZ = Math.min((long) minZ + sizeZ - 1L, chunkMaxZ);
        if (fromX > toX || fromZ > toZ) return 0;
        for (long y = minY; y <= (long) minY + sizeY - 1L; y++) {
            for (long z = fromZ; z <= toZ; z++) {
                for (long x = fromX; x <= toX; x++) {
                    if (invalidateCell(indexOf((int) x, (int) y, (int) z), invalidation.getSequence())) { changed++; }
                }
            }
        }
        return changed;
    }

    public boolean acceptsInvalidation(ObservationInvalidation invalidation) {
        return !released && invalidation != null && invalidation.getProjectionId() == projectionId
            && invalidation.getConnectionEpoch() > 0L
            && invalidation.getConnectionEpoch() == readout.getObservation().getConnectionEpoch()
            && invalidation.getDimension() == readout.getDimension();
    }

    // 事实水位与事件序列来自同一服务端失效流；batch 只控制观察包顺序，不能代替此水位。
    private boolean invalidateCell(int index, long sequence) { return invalidateCell(index, sequence, false); }

    private boolean invalidateCell(int index, long sequence, boolean includeIgnored) {
        if (index < 0 || index >= states.length || sequence <= factSequences[index]
            || sequence <= invalidatedThrough[index]) { return false; }
        invalidatedThrough[index] = sequence;
        return (includeIgnored || states[index] != TargetRenderState.IGNORED)
            && setState(index, TargetRenderState.UNOBSERVED);
    }

    /** 溢出时仅清理尚未覆盖该序列的事实，迟到信号不能覆盖较新观察。 */
    public int markUnobservedThrough(ObservationInvalidation invalidation) {
        if (!acceptsInvalidation(invalidation)) { return 0; }
        invalidateSummary(invalidation);
        return resyncThrough(invalidation.getSequence(), invalidation.isProjectionInvalidation());
    }

    private int resyncThrough(long sequence) { return resyncThrough(sequence, false); }

    private int resyncThrough(long sequence, boolean includeIgnored) {
        if (sequence < 0L || states.length == 0) return 0;
        if (states.length <= MAX_RESYNC_CELLS_PER_MAINTENANCE && pendingResyncCursor < 0) {
            int changed = 0;
            for (int index = 0; index < states.length; index++) {
                if (invalidateCell(index, sequence, includeIgnored)) changed++;
            }
            lastResyncThrough = Math.max(lastResyncThrough, sequence);
            return changed;
        }
        scheduleResync(sequence, includeIgnored, false);
        return 0;
    }

    private void scheduleResync(long sequence, boolean includeIgnored, boolean force) {
        if (pendingResyncCursor < 0) {
            pendingResyncCursor = 0;
            pendingResyncSequence = sequence;
            pendingResyncIncludeIgnored = includeIgnored;
            pendingResyncForce = force;
        } else {
            pendingResyncSequence = Math.max(pendingResyncSequence, sequence);
            pendingResyncIncludeIgnored |= includeIgnored;
            pendingResyncForce |= force;
        }
    }

    /** 在客户端现有 drain(64) 的剩余预算中推进挂起的全域失效。 */
    public int maintainInvalidation(int budget) {
        if (released || budget <= 0 || pendingResyncCursor < 0) return 0;
        int processed = 0;
        while (pendingResyncCursor < states.length && processed < budget) {
            int index = pendingResyncCursor++;
            if (pendingResyncForce) {
                if (states[index] != TargetRenderState.IGNORED) setState(index, TargetRenderState.UNOBSERVED);
            } else {
                invalidateCell(index, pendingResyncSequence, pendingResyncIncludeIgnored);
            }
            processed++;
        }
        if (pendingResyncCursor >= states.length) {
            if (!pendingResyncForce) lastResyncThrough = Math.max(lastResyncThrough, pendingResyncSequence);
            pendingResyncCursor = -1;
            pendingResyncSequence = -1L;
            pendingResyncIncludeIgnored = false;
            pendingResyncForce = false;
        }
        return processed;
    }

    /** 授权或目标代整体失效时，宁可全部待确认也不继续隐藏旧满足事实。 */
    public int markAllUnobserved() {
        if (released) { return 0; }
        if (states.length <= MAX_RESYNC_CELLS_PER_MAINTENANCE && pendingResyncCursor < 0) {
            int changed = 0;
            for (int index = 0; index < states.length; index++) {
                if (states[index] != TargetRenderState.IGNORED
                    && setState(index, TargetRenderState.UNOBSERVED)) changed++;
            }
            return changed;
        }
        scheduleResync(lastResyncThrough, false, true);
        return 0;
    }

    public ProjectionGhostStats stats() {
        return new ProjectionGhostStats(states.length,
            counts[TargetRenderState.SATISFIED.ordinal()], counts[TargetRenderState.MISSING.ordinal()],
            counts[TargetRenderState.CONTENT_PENDING.ordinal()], counts[TargetRenderState.UNOBSERVED.ordinal()],
            counts[TargetRenderState.UNSUPPORTED.ordinal()], counts[TargetRenderState.IGNORED.ordinal()]);
    }

    public void release() {
        if (released) { return; }
        released = true;
        dirty.clear();
        renderable.clear();
        readout = null;
        Arrays.fill(states, TargetRenderState.IGNORED);
        Arrays.fill(counts, 0L);
        counts[TargetRenderState.IGNORED.ordinal()] = states.length;
        accepted = false;
    }

    private void clearStates() {
        bumpRevision();
        Arrays.fill(states, TargetRenderState.UNOBSERVED);
        Arrays.fill(factSequences, -1L);
        Arrays.fill(invalidatedThrough, -1L);
        lastResyncThrough = -1L;
        pendingResyncCursor = -1;
        pendingResyncSequence = -1L;
        pendingResyncIncludeIgnored = false;
        pendingResyncForce = false;
        Arrays.fill(counts, 0L);
        counts[TargetRenderState.UNOBSERVED.ordinal()] = states.length;
        renderable.set(0, states.length);
        dirty.set(0, states.length);
    }

    private boolean setState(int index, TargetRenderState state) {
        if (index < 0 || index >= states.length || states[index] == state) { return false; }
        TargetRenderState previous = states[index];
        counts[previous.ordinal()]--;
        states[index] = state;
        if (state.isHidden()) { renderable.clear(index); } else { renderable.set(index); }
        counts[state.ordinal()]++;
        dirty.set(index);
        bumpRevision();
        return true;
    }

    private void bumpRevision() {
        revision++;
        if (revision == 0L) { revision = 1L; }
    }

    private static long boundedVolume(long width, long height, long depth) {
        if (width <= 0L || height <= 0L || depth <= 0L || width > MAX_CELLS
            || height > MAX_CELLS || depth > MAX_CELLS || width > MAX_CELLS / height) {
            return -1L;
        }
        long area = width * height;
        return area > MAX_CELLS / depth ? -1L : area * depth;
    }

    private int indexOf(int x, int y, int z) {
        long dx = (long) x - minX;
        long dy = (long) y - minY;
        long dz = (long) z - minZ;
        if (dx < 0L || dy < 0L || dz < 0L || dx >= sizeX || dy >= sizeY || dz >= sizeZ) { return -1; }
        return (int) ((dy * sizeZ + dz) * sizeX + dx);
    }

    private int worldCoordinate(int index, int axis) {
        if (index < 0 || index >= states.length || sizeX <= 0 || sizeZ <= 0) {
            return axis == 0 ? minX : axis == 1 ? minY : minZ;
        }
        int dx = index % sizeX;
        int layer = index / sizeX;
        int dz = layer % sizeZ;
        int dy = layer / sizeZ;
        return axis == 0 ? minX + dx : axis == 1 ? minY + dy : minZ + dz;
    }

    private int chunkOf(int index, int axis) {
        return worldCoordinate(index, axis) >> 4;
    }
}
