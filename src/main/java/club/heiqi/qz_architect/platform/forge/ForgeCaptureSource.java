package club.heiqi.qz_architect.platform.forge;

import java.io.IOException;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import net.minecraft.block.Block;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.WorldServer;
import cpw.mods.fml.common.Loader;
import cpw.mods.fml.common.ModContainer;
import club.heiqi.qz_architect.core.capture.CaptureJob;
import club.heiqi.qz_architect.core.capture.CaptureRequest;
import club.heiqi.qz_architect.core.capture.SnapshotBatch;
import club.heiqi.qz_architect.storage.binary.BodyWriter;
import club.heiqi.qz_architect.storage.binary.ValueCodec;

/** 仅服务器线程读取现场；后台拿到身份、数值和已序列化原始资料，不持有平台对象。 */
public final class ForgeCaptureSource implements CaptureJob.Source {
    private final WorldServer world;
    private final CaptureRequest request;
    private long px, py, pz;
    private int cursor;
    private Cell[] cells;
    private long occupied;
    private boolean finished;
    public ForgeCaptureSource(WorldServer world, CaptureRequest request) { this.world=world; this.request=request; }
    @Override public SnapshotBatch collect(long deadline) throws IOException {
        if (finished) return null;
        int nx = (int) Math.min(BodyWriter.PAGE_SIZE, request.sizeX() - px * BodyWriter.PAGE_SIZE);
        int ny = (int) Math.min(BodyWriter.PAGE_SIZE, request.sizeY() - py * BodyWriter.PAGE_SIZE);
        int nz = (int) Math.min(BodyWriter.PAGE_SIZE, request.sizeZ() - pz * BodyWriter.PAGE_SIZE);
        if (cells == null) cells = new Cell[nx * ny * nz];
        while (cursor < cells.length && System.nanoTime() < deadline) {
            int x = Math.toIntExact(request.minX + px * BodyWriter.PAGE_SIZE + cursor / (ny * nz));
            int y = Math.toIntExact(request.minY + py * BodyWriter.PAGE_SIZE + (cursor / nz) % ny);
            int z = Math.toIntExact(request.minZ + pz * BodyWriter.PAGE_SIZE + cursor % nz);
            // 首轮同步按需取得当前区块；不持有后台区块。持有/异步加载由任务2补齐。
            Block block = world.getBlock(x, y, z);
            String identity = (String) Block.blockRegistry.getNameForObject(block);
            if (identity == null) throw new IOException("方块没有注册身份：" + x + "," + y + "," + z);
            int metadata = world.getBlockMetadata(x, y, z); TileEntity tile = world.getTileEntity(x, y, z);
            byte[] nbt = null;
            if (tile != null) {
                NBTTagCompound tag = new NBTTagCompound(); tile.writeToNBT(tag);
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                CompressedStreamTools.write(tag, new DataOutputStream(bytes)); nbt = bytes.toByteArray();
            }
            ModContainer mod = Loader.instance().getIndexedModList().get(identity.substring(0, identity.indexOf(':')));
            String version = mod == null ? "unknown" : mod.getVersion();
            occupied += 64L + identity.length() * 2L + version.length() * 2L + (nbt == null ? 0 : nbt.length);
            if (occupied > ValueCodec.MAX_BYTES / 2) throw new IOException("单批快照资料超过交接限额，位置：" + x + "," + y + "," + z);
            cells[cursor++] = new Cell(identity, metadata, nbt, version);
        }
        if (cursor != cells.length) return null;
        Batch batch = new Batch(px, py, pz, cells, occupied); cells = null; cursor = 0; occupied = 0;
        if (pz < (request.sizeZ() - 1) / BodyWriter.PAGE_SIZE) pz++;
        else { pz = 0; if (py < (request.sizeY() - 1) / BodyWriter.PAGE_SIZE) py++; else { py = 0; if (px < (request.sizeX() - 1) / BodyWriter.PAGE_SIZE) px++; else finished = true; } }
        return batch;
    }
    @Override public boolean finished() { return finished; }
    @Override public void close() { cells = null; occupied = 0; finished = true; }
    public static final class Cell {
        public final String identity, modVersion;
        public final int metadata;
        public final byte[] nbt;
        Cell(String identity, int metadata, byte[] nbt, String modVersion) { this.identity=identity; this.metadata=metadata; this.nbt=nbt; this.modVersion=modVersion; }
    }
    public static final class Batch implements SnapshotBatch {
        public final long pageX, pageY, pageZ;
        public Cell[] cells;
        private final long bytes;
        Batch(long x, long y, long z, Cell[] cells, long bytes) { pageX=x; pageY=y; pageZ=z; this.cells=cells; this.bytes=bytes; }
        @Override public long occupiedBytes() { return bytes; }
        @Override public void release() { cells = null; }
    }
}
