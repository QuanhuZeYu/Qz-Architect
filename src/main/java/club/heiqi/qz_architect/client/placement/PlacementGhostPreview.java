package club.heiqi.qz_architect.client.placement;

import java.util.ArrayDeque;
import java.util.BitSet;
import java.util.Queue;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.blueprint.ghost.CellGhostMeshCompiler;
import club.heiqi.qz_architect.blueprint.ghost.CellGhostMeshCompiler.Result;
import club.heiqi.qz_architect.blueprint.ghost.GhostMesh;
import club.heiqi.qz_architect.blueprint.ghost.VoxelSurfaceMesher;
import club.heiqi.qz_architect.blueprint.model.Blueprint;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.CubicCell;
import club.heiqi.qz_architect.blueprint.placement.PlacementBounds;
import club.heiqi.qz_architect.client.render.DirectGlGhostBackend;
import club.heiqi.qz_architect.integration.minecraft.client.MinecraftGhostModelResolver;
import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;
import net.minecraft.client.multiplayer.ChunkProviderClient;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.world.chunk.Chunk;

/** 持有一个 placement 会话的 cell mesh、冲突扫描和 GPU generation。 */
@SideOnly(Side.CLIENT)
public final class PlacementGhostPreview {

    private final ClientPlacementSession session;
    private final Blueprint blueprint;
    private final BlueprintHeader header;
    private final CellGhostMeshCompiler compiler;
    private final MinecraftGhostModelResolver resolver = new MinecraftGhostModelResolver();
    private final DirectGlGhostBackend backend;
    private final BitSet[] occupied;
    private final BitSet[] unknown;
    private final boolean[] conflictDirty;
    private final boolean[] conflictQueued;
    private final int[] unsupportedCounts;
    /** 每 cell 的占用/未知计数（与 BitSet 同步维护，避免每帧遍历 4096 位）。 */
    private final int[] occupiedCounts;
    private final int[] unknownCounts;
    private final BitSet reportedScanFailures;
    private final Queue<Integer> conflictQueue = new ArrayDeque<Integer>();
    private long modelGeneration = 1L;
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
        this.session = session;
        blueprint = session.getBlueprint();
        header = blueprint.getHeader();
        compiler = new CellGhostMeshCompiler(blueprint);
        int count = Math.toIntExact(header.getCellCount());
        backend = new DirectGlGhostBackend(count);
        occupied = new BitSet[count];
        unknown = new BitSet[count];
        conflictDirty = new boolean[count];
        conflictQueued = new boolean[count];
        unsupportedCounts = new int[count];
        occupiedCounts = new int[count];
        unknownCounts = new int[count];
        reportedScanFailures = new BitSet(count);
        PlacementBounds bounds = session.getBounds();
        originX = bounds.minX();
        originY = bounds.minY();
        originZ = bounds.minZ();
        initializeUnknown();
    }

    public boolean belongsTo(ClientPlacementSession candidate) {
        return session == candidate && blueprint == candidate.getBlueprint();
    }

    public void scanNextCell(WorldClient world) {
        syncOrigin();
        int cellIndex = nextScanCell;
        nextScanCell = (nextScanCell + 1) % occupied.length;
        int validX = validSize(header.getSizeX(), header.getCellX(cellIndex));
        int validY = validSize(header.getSizeY(), header.getCellY(cellIndex));
        int validZ = validSize(header.getSizeZ(), header.getCellZ(cellIndex));
        int worldX = originX + (int) header.getCellX(cellIndex) * CubicCell.EDGE;
        int worldY = originY + (int) header.getCellY(cellIndex) * CubicCell.EDGE;
        int worldZ = originZ + (int) header.getCellZ(cellIndex) * CubicCell.EDGE;
        BitSet nextOccupied = new BitSet(CubicCell.VOLUME);
        BitSet nextUnknown = new BitSet(CubicCell.VOLUME);
        try {
            if (!chunksLoaded(world, worldX, worldZ, validX, validZ)) {
                fill(nextUnknown, validX, validY, validZ);
            } else {
                for (int y = 0; y < validY; y++) {
                    for (int z = 0; z < validZ; z++) {
                        for (int x = 0; x < validX; x++) {
                            if (!world.isAirBlock(worldX + x, worldY + y, worldZ + z)) {
                                nextOccupied.set(CubicCell.localIndex(x, y, z));
                            }
                        }
                    }
                }
            }
            reportedScanFailures.clear(cellIndex);
        } catch (RuntimeException | LinkageError failure) {
            fill(nextUnknown, validX, validY, validZ);
            if (!reportedScanFailures.get(cellIndex)) {
                reportedScanFailures.set(cellIndex);
                QzArchitect.LOG.warn("Ghost conflict scan marked cell " + cellIndex + " as unknown", failure);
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

    public void compileNextCell() {
        syncOrigin();
        if (conflictTurn && compileQueuedConflict()) {
            conflictTurn = false;
            return;
        }
        if (nextModelCell < occupied.length) {
            int cell = nextModelCell++;
            Result result = compiler.compile(cell, resolver);
            GhostMesh diagnostic = VoxelSurfaceMesher.mesh(
                result.getUnsupported(), result.getValidX(), result.getValidY(), result.getValidZ(), 0xFF26D9, 1.0F);
            backend.compileModel(cell, result.getMesh(), diagnostic, modelGeneration);
            totalUnsupported -= unsupportedCounts[cell];
            unsupportedCounts[cell] = result.getUnsupportedCount();
            totalUnsupported += unsupportedCounts[cell];
            conflictTurn = true;
            return;
        }
        compileQueuedConflict();
    }

    public void render(double renderX, double renderY, double renderZ, int atlasTexture) {
        syncOrigin();
        backend.render(header, originX, originY, originZ, renderX, renderY, renderZ,
            atlasTexture, session.isForce(), modelGeneration, conflictGeneration);
    }

    public void invalidateModels() {
        modelGeneration++;
        if (modelGeneration == 0L) {
            modelGeneration = 1L;
        }
        nextModelCell = 0;
    }

    public void dispose() {
        backend.dispose();
    }

    public int getUnsupportedCount() {
        return totalUnsupported;
    }

    /**
     * 只读统计快照（本地预检读数）。
     *
     * <p>总数、占用数、未知数都是增量维护的计数，取快照不遍历 BitSet，
     * 可以在每帧调用。</p>
     */
    public PlacementGhostStats stats() {
        return new PlacementGhostStats(
            totalVolume(), totalOccupied, totalUnknown, totalUnsupported);
    }

    private void compileConflict(int cell) {
        int validX = validSize(header.getSizeX(), header.getCellX(cell));
        int validY = validSize(header.getSizeY(), header.getCellY(cell));
        int validZ = validSize(header.getSizeZ(), header.getCellZ(cell));
        BitSet occupiedMask = occupied[cell] == null ? new BitSet(CubicCell.VOLUME) : occupied[cell];
        BitSet unknownMask = unknown[cell] == null ? new BitSet(CubicCell.VOLUME) : unknown[cell];
        backend.compileConflict(
            cell,
            VoxelSurfaceMesher.mesh(occupiedMask, validX, validY, validZ, 0xFFFFFF, 1.0F),
            VoxelSurfaceMesher.mesh(unknownMask, validX, validY, validZ, 0xFFFFFF, 1.0F),
            conflictGeneration);
    }

    private void syncOrigin() {
        PlacementBounds bounds = session.getBounds();
        if (originX == bounds.minX() && originY == bounds.minY() && originZ == bounds.minZ()) {
            return;
        }
        originX = bounds.minX();
        originY = bounds.minY();
        originZ = bounds.minZ();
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

    private boolean compileQueuedConflict() {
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
            int validX = validSize(header.getSizeX(), header.getCellX(cell));
            int validY = validSize(header.getSizeY(), header.getCellY(cell));
            int validZ = validSize(header.getSizeZ(), header.getCellZ(cell));
            fill(unknown[cell], validX, validY, validZ);
            occupiedCounts[cell] = 0;
            unknownCounts[cell] = validX * validY * validZ;
            totalUnknown += unknownCounts[cell];
            markConflictDirty(cell);
        }
    }

    private long totalVolume() {
        return header.getSizeX() * header.getSizeY() * header.getSizeZ();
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

    private static int validSize(long total, long cellCoordinate) {
        return (int) Math.min(CubicCell.EDGE, total - cellCoordinate * CubicCell.EDGE);
    }

    private static void fill(BitSet target, int validX, int validY, int validZ) {
        for (int y = 0; y < validY; y++) {
            for (int z = 0; z < validZ; z++) {
                for (int x = 0; x < validX; x++) {
                    target.set(CubicCell.localIndex(x, y, z));
                }
            }
        }
    }
}
