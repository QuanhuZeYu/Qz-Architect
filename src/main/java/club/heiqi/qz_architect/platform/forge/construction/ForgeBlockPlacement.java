package club.heiqi.qz_architect.platform.forge.construction;

import java.io.IOException;
import java.util.function.Consumer;

import net.minecraft.block.Block;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.EnumSkyBlock;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

/**
 * 宿主放置的唯一方块写入与更新归属。上层决定准入、材料及目标；策略只决定安装回调或快照覆盖。
 * INSTALL 保留模组回调，RESTORE 保留原始 TE；两者共享实际变更登记与可续进提交。
 */
final class ForgeBlockPlacement {

    enum Policy { INSTALL, RESTORE }

    private final Thread host = Thread.currentThread();
    private final WorldServer world;
    private final ForgeWorldUpdates updates;
    private long pendingChunk;
    private boolean severalChunks;
    private volatile String diagnostic = "";

    ForgeBlockPlacement(WorldServer world, ForgeConstructionChunks chunks, Consumer<Throwable> problem) {
        this.world = world;
        updates = new ForgeWorldUpdates(world, chunks, problem);
    }

    private void requireHost() {
        if (Thread.currentThread() != host) throw new IllegalStateException("方块放置必须在服务器宿主线程");
    }

    boolean place(int x, int y, int z, Block block, int metadata, Policy policy, TileEntity snapshot) {
        requireHost();
        if (policy == Policy.INSTALL) {
            // 调用方已持有完整光照邻域；正常 setter 的删光和回填不在公共收尾中重复执行。
            try {
                boolean changed = world.setBlock(x, y, z, block, metadata, 0);
                if (changed) changed(x, y, z, false, false);
                return changed;
            } catch (RuntimeException | Error error) {
                changed(x, y, z, true, true);
                throw error;
            }
        }
        Chunk chunk = world.getChunkFromChunkCoords(x >> 4, z >> 4);
        if (snapshot == null && world.getTileEntity(x, y, z) == null
            && chunk.getBlock(x & 15, y, z & 15) == block
            && chunk.getBlockMetadata(x & 15, y, z & 15) == metadata) return false;
        // 先登记可能发生的副作用；TE 或提供者异常不能使已改现场失去刷新责任。
        changed(x, y, z, true, true);
        chunk.setChunkModified();
        world.removeTileEntity(x, y, z);
        ExtendedBlockStorage section = chunk.getBlockStorageArray()[y >> 4];
        if (section == null) {
            section = new ExtendedBlockStorage((y >> 4) << 4, !world.provider.hasNoSky);
            if (!world.provider.hasNoSky)
                for (int lx = 0; lx < 16; lx++) for (int lz = 0; lz < 16; lz++) for (int ly = 0; ly < 16; ly++)
                    section.setExtSkylightValue(lx, ly, lz,
                        chunk.getSavedLightValue(EnumSkyBlock.Sky, lx, (y & ~15) + ly, lz));
            chunk.getBlockStorageArray()[y >> 4] = section;
        }
        section.func_150818_a(x & 15, y & 15, z & 15, block);
        section.setExtBlockMetadata(x & 15, y & 15, z & 15, metadata);
        if (snapshot != null) tile(x, y, z, snapshot);
        return true;
    }

    boolean metadata(int x, int y, int z, int metadata) {
        requireHost();
        boolean changed = world.setBlockMetadataWithNotify(x, y, z, metadata, 0);
        if (changed) changed(x, y, z, true, true);
        return changed;
    }

    void tile(int x, int y, int z, TileEntity tile) {
        requireHost();
        changed(x, y, z, true, true);
        world.removeTileEntity(x, y, z);
        if (tile != null) {
            world.setTileEntity(x, y, z, tile);
            tile.markDirty();
        }
    }

    void configured(int x, int y, int z) {
        requireHost();
        changed(x, y, z, true, true);
    }

    void notifyNeighbors(int x, int y, int z, Block block, boolean lighting) {
        requireHost();
        changed(x, y, z, false, lighting);
        world.notifyBlocksOfNeighborChange(x, y, z, block);
    }

    private void changed(int x, int y, int z, boolean column, boolean lighting) {
        long key = ((long) (x >> 4) << 32) ^ ((z >> 4) & 0xffffffffL);
        if (!updates.pending()) { pendingChunk = key; severalChunks = false; }
        else if (pendingChunk != key) severalChunks = true;
        updates.changed(x, y, z, column, lighting);
    }

    /** 一次完整安装组可以跨块；下一组只续写同一块，否则先提交，限制驻留更新集合。 */
    boolean accepts(int x, int z) {
        return !updates.pending() || !severalChunks
            && pendingChunk == (((long) (x >> 4) << 32) ^ ((z >> 4) & 0xffffffffL));
    }

    boolean pending() { return updates.pending(); }
    boolean flush(long deadline) throws IOException {
        try { return updates.flush(deadline); }
        finally { diagnostic = updates.diagnostics(); }
    }
    void shutdown() throws IOException {
        try { updates.shutdown(); }
        finally { diagnostic = updates.diagnostics(); }
    }
    void close() throws IOException {
        try { updates.close(); }
        finally { diagnostic = updates.diagnostics(); }
    }
    // 后台排尾只消费宿主发布的读数，不再访问世界端口。
    String diagnostics() { return diagnostic; }
}
