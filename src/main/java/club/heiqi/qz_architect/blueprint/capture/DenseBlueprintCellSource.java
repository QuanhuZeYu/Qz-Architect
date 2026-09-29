package club.heiqi.qz_architect.blueprint.capture;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.CellSource;
import club.heiqi.qz_architect.blueprint.model.CubicCell;
import club.heiqi.qz_architect.blueprint.model.PaletteIdVolume;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.io.BlueprintDecodePolicy;

/**
 * 从零起点局部来源同步组装完整的规范稠密 cell。
 *
 * <p>每次读取重新观察来源，不缓存快照；活捕获尚未发布，不承诺跨格或跨调用一致性。
 * getCell 只返回完整 cell 或抛出异常，不返回半成品，也不等待未来 tick。</p>
 */
public final class DenseBlueprintCellSource implements CellSource {

    private final BlueprintDecodePolicy policy;
    private final BlueprintHeader header;
    private final LocalContentSource source;

    public DenseBlueprintCellSource(BlueprintHeader header, LocalContentSource source) {
        this(header, source, BlueprintDecodePolicy.defaultPolicy());
    }

    public DenseBlueprintCellSource(BlueprintHeader header, LocalContentSource source, BlueprintDecodePolicy policy) {
        this.header = Objects.requireNonNull(header, "header");
        this.source = Objects.requireNonNull(source, "source");
        this.policy = Objects.requireNonNull(policy, "policy");
    }

    @Override
    public BlueprintHeader getHeader() {
        return header;
    }

    @Override
    public long getCellCount() {
        return header.getCellCount();
    }

    @Override
    public CubicCell getCell(long cellIndex) throws IOException {
        CellCapture capture = beginCell(cellIndex);
        while (!capture.isComplete()) capture.advance();
        return capture.result();
    }

    /** 活捕获持有的单 cell 累积；与同步 getCell 共用同一组装算法，不把半成品当作 CellSource 值。 */
    public CellCapture beginCell(long cellIndex) {
        return beginCell(cellIndex, Long.MAX_VALUE);
    }

    /** 异步流水线必须在调用前取得对应输入及结果预留。 */
    public CellCapture beginCell(long cellIndex, long inputLimit) {
        return new CellCapture(new CaptureWorkPlan(header).slice(cellIndex), inputLimit);
    }

    /**
     * 活观察的异步读取边界（§6.5 观察阶段）：与本来源同一个 {@link LocalContentSource}，
     * 观察回执经 owner 邮箱投递（值为封闭不可变 {@link ObservationResult}）。消费方按
     * {@link CellCapture#nextX()} 的位置发请求、用 {@link CellCapture#accept} 落累积。
     */
    public LocalCaptureReadPort observationPort(
        club.heiqi.qz_architect.blueprint.execution.OwnerMailbox mailbox) {
        return new LocalCaptureReadPort(source, mailbox);
    }

    /** 为同次捕获固定来源代；跨代观察会以失败完成，不会交给执行端。 */
    public LocalCaptureReadPort observationPort(
        club.heiqi.qz_architect.blueprint.execution.OwnerMailbox mailbox,
        club.heiqi.qz_architect.blueprint.model.SourceManifest expectedSource) {
        return new LocalCaptureReadPort(source, mailbox, expectedSource);
    }

    public final class CellCapture {
        private final club.heiqi.qz_architect.blueprint.execution.WorkSlice slice;
        private final List<BlueprintState> palette = new ArrayList<BlueprintState>();
        private final Map<BlueprintState, Integer> paletteIds = new LinkedHashMap<BlueprintState, Integer>();
        private final int[] ids = new int[CubicCell.VOLUME];
        private final List<Integer> componentIndices = new ArrayList<Integer>();
        private final List<ComponentData[]> components = new ArrayList<ComponentData[]>();
        private long componentBytes;
        private final long inputLimit;
        private long retainedBytes = club.heiqi.qz_architect.blueprint.execution.CellCost.BASE;
        private final List<CaptureCell> captures = new ArrayList<CaptureCell>();
        private int index;

        private CellCapture(club.heiqi.qz_architect.blueprint.execution.WorkSlice slice, long inputLimit) {
            if (inputLimit < retainedBytes) throw new IllegalArgumentException("Cell working set cannot fit");
            this.inputLimit = inputLimit;
            this.slice = slice;
            palette.add(BlueprintState.empty());
        }

        public boolean isComplete() { return index == CubicCell.VOLUME; }

        /** 一次最多观察一个位置；只在本格完整校验后前移游标，失败由作业弃置累积。 */
        public void advance() throws IOException {
            BlueprintContent content = null;
            if (nextNeedsObservation()) {
                content = Objects.requireNonNull(
                    source.readContent(nextX(), nextY(), nextZ()), "content source result");
            }
            accept(content);
        }

        /** 下一观察位置的局部 X（与 {@link #accept} 成对）。 */
        public long nextX() {
            return slice.minX() + (index % CubicCell.EDGE);
        }

        /** 下一观察位置的局部 Y。 */
        public long nextY() {
            return slice.minY() + (index / CubicCell.EDGE / CubicCell.EDGE);
        }

        /** 下一观察位置的局部 Z。 */
        public long nextZ() {
            return slice.minZ() + (index / CubicCell.EDGE % CubicCell.EDGE);
        }

        /** 下一位置是否值得观察（域外位置不读世界、按空气推进）。 */
        public boolean nextNeedsObservation() {
            return !isComplete()
                && nextX() <= slice.maxX() && nextY() <= slice.maxY() && nextZ() <= slice.maxZ();
        }

        /**
         * 消费一个观察结果并前移游标（恰一位置）：{@code content} 为 null 表示域外位置。
         * 经 {@link CaptureReadPort} 取得的结果必须对应 {@code nextX/nextY/nextZ} 的位置——
         * 观察与累积同在 owner 域，封闭不可变内容不外泄活对象（§6.5 观察阶段）。
         */
        public void accept(BlueprintContent content) throws IOException {
            if (isComplete()) throw new IllegalStateException("Cell capture is complete");
            // 明确忽略不是空气、也不是可执行内容（§5.1/§5.2）：走独立分支，绝不取 state()（UNKNOWN 无 state）。
            if (content != null && content.isUnknown()) {
                acceptIgnored(content);
                index++;
                return;
            }
            if (content != null) {
                BlueprintState state = content.getState();
                if (!state.isEmpty()) {
                    policy.requireComponentCount(content.getComponentCount());
                    long nextCost = retainedBytes;
                    if (!paletteIds.containsKey(state)) nextCost = Math.addExact(nextCost,
                        club.heiqi.qz_architect.blueprint.execution.CellCost.state(state));
                    for (int i = 0; i < content.getComponentCount(); i++) {
                        nextCost = Math.addExact(nextCost, Math.addExact(128L,
                            club.heiqi.qz_architect.blueprint.execution.CellCost.component(content.getComponentAt(i))));
                    }
                    if (nextCost > inputLimit) throw new club.heiqi.qz_architect.blueprint.io.BlueprintTooLargeException(
                        "Captured cell exceeds stage input working set");
                    // 先验证逻辑成本，再复制组件数组或扩张累积；宿主贡献者自己的分配不归本对象控制。
                    ComponentData[] entryComponents = content.getComponents();
                    for (ComponentData component : entryComponents) {
                        int size = component.size();
                        if (size > policy.getMaxTileEntityPayloadBytes()) {
                            throw new club.heiqi.qz_architect.blueprint.io.BlueprintTooLargeException("Component payload exceeds capture policy");
                        }
                        componentBytes = policy.consumeCellComponentPayloadBytes(componentBytes, size);
                    }
                    retainedBytes = nextCost;
                    Integer paletteId = paletteIds.get(state);
                    if (paletteId == null) {
                        paletteId = palette.size();
                        paletteIds.put(state, paletteId);
                        palette.add(state);
                    }
                    ids[index] = paletteId;
                    if (entryComponents.length != 0) {
                        componentIndices.add(Integer.valueOf(index));
                        components.add(BlueprintContent.canonicalComponents(entryComponents));
                    }
                }
            }
            index++;
        }

        /**
         * 明确忽略：位置仍以原始状态占据调色板（设计 §5.1 禁止用空气 palette 代替），
         * 只保留身份、不保存可恢复的流动块载荷；忽略原因随捕获记录进入 cell，
         * 由匹配、需求、全息、冲突与清理的消费侧排除（§5.2）。
         */
        private void acceptIgnored(BlueprintContent content) throws IOException {
            BlueprintContent original = content.getReason().originalContent();
            BlueprintState state = original != null && original.getKind() == BlueprintContent.Kind.CONTENT
                ? original.getState() : BlueprintState.empty();
            if (!state.isEmpty()) {
                long nextCost = Math.addExact(retainedBytes,
                    club.heiqi.qz_architect.blueprint.execution.CellCost.state(state));
                if (nextCost > inputLimit) {
                    throw new club.heiqi.qz_architect.blueprint.io.BlueprintTooLargeException(
                        "Captured cell exceeds stage input working set");
                }
                retainedBytes = nextCost;
                Integer paletteId = paletteIds.get(state);
                if (paletteId == null) {
                    paletteId = Integer.valueOf(palette.size());
                    paletteIds.put(state, paletteId);
                    palette.add(state);
                }
                ids[index] = paletteId.intValue();
            }
            captures.add(CaptureCell.ignored(index, content.getReason()));
        }

        public CubicCell result() {
            if (!isComplete()) throw new IllegalStateException("Cell capture is incomplete");
            PaletteIdVolume.Builder volume = new PaletteIdVolume.Builder(CubicCell.VOLUME, palette.size());
            for (int id : ids) volume.append(id);
            int[] componentIndexArray = new int[componentIndices.size()];
            for (int entry = 0; entry < componentIndexArray.length; entry++) {
                componentIndexArray[entry] = componentIndices.get(entry).intValue();
            }
            return new CubicCell(palette.toArray(new BlueprintState[palette.size()]), volume.freeze(),
                componentIndexArray, components.toArray(new ComponentData[components.size()][]),
                captures.toArray(new CaptureCell[captures.size()]));
        }
    }
}
