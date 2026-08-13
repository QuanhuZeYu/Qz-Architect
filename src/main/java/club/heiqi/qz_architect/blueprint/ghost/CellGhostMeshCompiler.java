package club.heiqi.qz_architect.blueprint.ghost;

import java.util.BitSet;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.model.Blueprint;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.CubicCell;

/** 编译一个逻辑 CubicCell，并保留未支持状态的位置。 */
public final class CellGhostMeshCompiler {

    private final Blueprint blueprint;
    private final BlueprintHeader header;
    private final GhostStateView states = new BlueprintView();

    public CellGhostMeshCompiler(Blueprint blueprint) {
        this.blueprint = Objects.requireNonNull(blueprint, "blueprint");
        header = blueprint.getHeader();
    }

    public Result compile(long cellIndex, GhostModelResolver resolver) {
        Objects.requireNonNull(resolver, "resolver");
        long cellX = header.getCellX(cellIndex);
        long cellY = header.getCellY(cellIndex);
        long cellZ = header.getCellZ(cellIndex);
        long startX = cellX * CubicCell.EDGE;
        long startY = cellY * CubicCell.EDGE;
        long startZ = cellZ * CubicCell.EDGE;
        int validX = validSize(header.getSizeX(), startX);
        int validY = validSize(header.getSizeY(), startY);
        int validZ = validSize(header.getSizeZ(), startZ);
        CubicCell cell = blueprint.getCell(cellIndex);
        GhostMesh.Builder mesh = GhostMesh.builder();
        BitSet unsupported = new BitSet(CubicCell.VOLUME);

        for (int y = 0; y < validY; y++) {
            for (int z = 0; z < validZ; z++) {
                for (int x = 0; x < validX; x++) {
                    BlueprintState state = cell.getState(x, y, z);
                    if (state.isEmpty()) {
                        continue;
                    }
                    GhostModelContext context = new GhostModelContext(states, state, startX + x, startY + y, startZ + z);
                    if (!resolver.append(context, mesh)) {
                        unsupported.set(CubicCell.localIndex(x, y, z));
                    }
                }
            }
        }
        return new Result(mesh.build(), unsupported, validX, validY, validZ);
    }

    private static int validSize(long total, long start) {
        return (int) Math.min(CubicCell.EDGE, total - start);
    }

    public static final class Result {

        private final GhostMesh mesh;
        private final BitSet unsupported;
        private final int validX;
        private final int validY;
        private final int validZ;

        private Result(GhostMesh mesh, BitSet unsupported, int validX, int validY, int validZ) {
            this.mesh = mesh;
            this.unsupported = (BitSet) unsupported.clone();
            this.validX = validX;
            this.validY = validY;
            this.validZ = validZ;
        }

        public GhostMesh getMesh() {
            return mesh;
        }

        public BitSet getUnsupported() {
            return (BitSet) unsupported.clone();
        }

        public int getUnsupportedCount() {
            return unsupported.cardinality();
        }

        public int getValidX() {
            return validX;
        }

        public int getValidY() {
            return validY;
        }

        public int getValidZ() {
            return validZ;
        }
    }

    private final class BlueprintView implements GhostStateView {

        @Override
        public BlueprintState get(long localX, long localY, long localZ) {
            if (localX < 0 || localX >= header.getSizeX()
                || localY < 0 || localY >= header.getSizeY()
                || localZ < 0 || localZ >= header.getSizeZ()) {
                return BlueprintState.empty();
            }
            long cellX = localX / CubicCell.EDGE;
            long cellY = localY / CubicCell.EDGE;
            long cellZ = localZ / CubicCell.EDGE;
            long index = (cellY * header.getCellCountZ() + cellZ) * header.getCellCountX() + cellX;
            return blueprint.getCell(index).getState(
                (int) (localX % CubicCell.EDGE),
                (int) (localY % CubicCell.EDGE),
                (int) (localZ % CubicCell.EDGE));
        }
    }
}
