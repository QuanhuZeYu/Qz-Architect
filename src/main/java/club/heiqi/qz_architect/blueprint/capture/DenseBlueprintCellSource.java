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
    private final LocalStateSource stateSource;
    private final LocalComponentSource componentSource;

    public DenseBlueprintCellSource(BlueprintHeader header, LocalStateSource stateSource) {
        this(header, stateSource, null);
    }

    public DenseBlueprintCellSource(
        BlueprintHeader header,
        LocalStateSource stateSource,
        LocalComponentSource componentSource) {
        this(header, stateSource, componentSource, BlueprintDecodePolicy.defaultPolicy());
    }

    public DenseBlueprintCellSource(BlueprintHeader header, LocalStateSource stateSource,
        LocalComponentSource componentSource, BlueprintDecodePolicy policy) {
        this.policy = Objects.requireNonNull(policy, "policy");
        this.header = Objects.requireNonNull(header, "header");
        this.stateSource = Objects.requireNonNull(stateSource, "stateSource");
        this.componentSource = componentSource;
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
        long baseX = Math.multiplyExact(header.getCellX(cellIndex), CubicCell.EDGE);
        long baseY = Math.multiplyExact(header.getCellY(cellIndex), CubicCell.EDGE);
        long baseZ = Math.multiplyExact(header.getCellZ(cellIndex), CubicCell.EDGE);
        long availableX = header.getSizeX() - baseX;
        long availableY = header.getSizeY() - baseY;
        long availableZ = header.getSizeZ() - baseZ;

        List<BlueprintState> palette = new ArrayList<BlueprintState>();
        palette.add(BlueprintState.empty());
        Map<BlueprintState, Integer> paletteIds = new LinkedHashMap<BlueprintState, Integer>();
        int[] ids = new int[CubicCell.VOLUME];
        List<Integer> componentIndices = new ArrayList<Integer>();
        List<ComponentData[]> components = new ArrayList<ComponentData[]>();
        long componentBytes = 0L;

        for (int localY = 0; localY < CubicCell.EDGE; localY++) {
            for (int localZ = 0; localZ < CubicCell.EDGE; localZ++) {
                for (int localX = 0; localX < CubicCell.EDGE; localX++) {
                    int localIndex = CubicCell.localIndex(localX, localY, localZ);
                    if (localX >= availableX || localY >= availableY || localZ >= availableZ) {
                        ids[localIndex] = 0;
                        continue;
                    }

                    BlueprintState state = Objects.requireNonNull(
                        stateSource.readState(baseX + localX, baseY + localY, baseZ + localZ),
                        "state source result");
                    if (state.isEmpty()) {
                        ids[localIndex] = 0;
                        continue;
                    }

                    Integer paletteId = paletteIds.get(state);
                    if (paletteId == null) {
                        paletteId = palette.size();
                        paletteIds.put(state, paletteId);
                        palette.add(state);
                    }
                    ids[localIndex] = paletteId;
                    if (componentSource != null) {
                        ComponentData[] entryComponents = componentSource.readComponents(
                            baseX + localX,
                            baseY + localY,
                            baseZ + localZ);
                        policy.requireComponentCount(Objects.requireNonNull(entryComponents, "component source result").length);
                        for (ComponentData component : entryComponents) {
                            int size = Objects.requireNonNull(component, "component").size();
                            if (size > policy.getMaxTileEntityPayloadBytes()) {
                                throw new club.heiqi.qz_architect.blueprint.io.BlueprintTooLargeException("Component payload exceeds capture policy");
                            }
                            componentBytes = policy.consumeCellComponentPayloadBytes(componentBytes, size);
                        }
                        if (entryComponents.length != 0) {
                            componentIndices.add(Integer.valueOf(localIndex));
                            components.add(BlueprintContent.canonicalComponents(entryComponents));
                        }
                    }
                }
            }
        }

        PaletteIdVolume.Builder volume = new PaletteIdVolume.Builder(CubicCell.VOLUME, palette.size());
        for (int id : ids) {
            volume.append(id);
        }
        int[] componentIndexArray = new int[componentIndices.size()];
        for (int entry = 0; entry < componentIndexArray.length; entry++) {
            componentIndexArray[entry] = componentIndices.get(entry).intValue();
        }
        return new CubicCell(
            palette.toArray(new BlueprintState[palette.size()]),
            volume.freeze(),
            componentIndexArray,
            components.toArray(new ComponentData[components.size()][]));
    }
}
