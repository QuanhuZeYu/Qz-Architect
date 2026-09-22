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
import club.heiqi.qz_architect.blueprint.model.TileEntityData;

/**
 * 从零起点局部来源同步组装完整的规范稠密 cell。
 *
 * <p>每次读取重新观察来源，不缓存快照；活捕获尚未发布，不承诺跨格或跨调用一致性。
 * getCell 只返回完整 cell 或抛出异常，不返回半成品，也不等待未来 tick。</p>
 */
public final class DenseBlueprintCellSource implements CellSource {

    private final BlueprintHeader header;
    private final LocalStateSource stateSource;
    private final LocalTileEntitySource tileEntitySource;

    public DenseBlueprintCellSource(BlueprintHeader header, LocalStateSource stateSource) {
        this(header, stateSource, null);
    }

    public DenseBlueprintCellSource(
        BlueprintHeader header,
        LocalStateSource stateSource,
        LocalTileEntitySource tileEntitySource) {
        this.header = Objects.requireNonNull(header, "header");
        this.stateSource = Objects.requireNonNull(stateSource, "stateSource");
        this.tileEntitySource = tileEntitySource;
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
        List<Integer> tileEntityIndices = new ArrayList<Integer>();
        List<TileEntityData> tileEntities = new ArrayList<TileEntityData>();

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
                    if (tileEntitySource != null) {
                        TileEntityData tileEntity = tileEntitySource.readTileEntity(
                            baseX + localX,
                            baseY + localY,
                            baseZ + localZ);
                        if (tileEntity != null) {
                            tileEntityIndices.add(Integer.valueOf(localIndex));
                            tileEntities.add(tileEntity);
                        }
                    }
                }
            }
        }

        PaletteIdVolume.Builder volume = new PaletteIdVolume.Builder(CubicCell.VOLUME, palette.size());
        for (int id : ids) {
            volume.append(id);
        }
        int[] tileEntityIndexArray = new int[tileEntityIndices.size()];
        for (int entry = 0; entry < tileEntityIndexArray.length; entry++) {
            tileEntityIndexArray[entry] = tileEntityIndices.get(entry).intValue();
        }
        return new CubicCell(
            palette.toArray(new BlueprintState[palette.size()]),
            volume.freeze(),
            tileEntityIndexArray,
            tileEntities.toArray(new TileEntityData[tileEntities.size()]));
    }
}
