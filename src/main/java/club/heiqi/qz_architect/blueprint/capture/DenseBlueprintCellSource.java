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
        return new CellCapture(new CaptureWorkPlan(header).slice(cellIndex));
    }

    public final class CellCapture {
        private final club.heiqi.qz_architect.blueprint.execution.WorkSlice slice;
        private final List<BlueprintState> palette = new ArrayList<BlueprintState>();
        private final Map<BlueprintState, Integer> paletteIds = new LinkedHashMap<BlueprintState, Integer>();
        private final int[] ids = new int[CubicCell.VOLUME];
        private final List<Integer> componentIndices = new ArrayList<Integer>();
        private final List<ComponentData[]> components = new ArrayList<ComponentData[]>();
        private long componentBytes;
        private int index;

        private CellCapture(club.heiqi.qz_architect.blueprint.execution.WorkSlice slice) {
            this.slice = slice;
            palette.add(BlueprintState.empty());
        }

        public boolean isComplete() { return index == CubicCell.VOLUME; }

        /** 一次最多观察一个位置；只在本格完整校验后前移游标，失败由作业弃置累积。 */
        public void advance() throws IOException {
            if (isComplete()) throw new IllegalStateException("Cell capture is complete");
            int localX = index % CubicCell.EDGE;
            int localZ = index / CubicCell.EDGE % CubicCell.EDGE;
            int localY = index / CubicCell.EDGE / CubicCell.EDGE;
            long x = slice.minX() + localX, y = slice.minY() + localY, z = slice.minZ() + localZ;
            if (x <= slice.maxX() && y <= slice.maxY() && z <= slice.maxZ()) {
                BlueprintContent content = Objects.requireNonNull(source.readContent(x, y, z), "content source result");
                BlueprintState state = content.getState();
                if (!state.isEmpty()) {
                    ComponentData[] entryComponents = content.getComponents();
                    policy.requireComponentCount(entryComponents.length);
                    for (ComponentData component : entryComponents) {
                        int size = component.size();
                        if (size > policy.getMaxTileEntityPayloadBytes()) {
                            throw new club.heiqi.qz_architect.blueprint.io.BlueprintTooLargeException("Component payload exceeds capture policy");
                        }
                        componentBytes = policy.consumeCellComponentPayloadBytes(componentBytes, size);
                    }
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

        public CubicCell result() {
            if (!isComplete()) throw new IllegalStateException("Cell capture is incomplete");
            PaletteIdVolume.Builder volume = new PaletteIdVolume.Builder(CubicCell.VOLUME, palette.size());
            for (int id : ids) volume.append(id);
            int[] componentIndexArray = new int[componentIndices.size()];
            for (int entry = 0; entry < componentIndexArray.length; entry++) {
                componentIndexArray[entry] = componentIndices.get(entry).intValue();
            }
            return new CubicCell(palette.toArray(new BlueprintState[palette.size()]), volume.freeze(),
                componentIndexArray, components.toArray(new ComponentData[components.size()][]));
        }
    }
}
