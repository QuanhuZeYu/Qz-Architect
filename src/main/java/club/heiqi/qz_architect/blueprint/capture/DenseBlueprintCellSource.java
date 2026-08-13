package club.heiqi.qz_architect.blueprint.capture;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.io.QzbpBinaryCodec;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.CubicCell;
import club.heiqi.qz_architect.blueprint.model.PaletteIdVolume;
import club.heiqi.qz_architect.blueprint.model.TileEntityData;

/** Builds canonical dense cells from a zero-based local state source. */
public final class DenseBlueprintCellSource implements QzbpBinaryCodec.CubicCellSource {

    public interface LocalStateSource {

        BlueprintState get(long x, long y, long z) throws IOException;
    }

    public interface LocalTileEntitySource {

        TileEntityData get(long x, long y, long z) throws IOException;
    }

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
    public CubicCell get(long cellIndex) throws IOException {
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
                        stateSource.get(baseX + localX, baseY + localY, baseZ + localZ),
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
                        TileEntityData tileEntity = tileEntitySource.get(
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
