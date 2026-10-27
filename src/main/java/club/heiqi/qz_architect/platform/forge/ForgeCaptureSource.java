package club.heiqi.qz_architect.platform.forge;

import java.io.IOException;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.OutputStream;
import java.util.ArrayList;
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

/** 仅服务器线程读取现场；后台拿到身份、数值和原始字节，不持有活跃平台对象。
 * 每轮交出已取得的页内短段，不再跨 tick 保留原始半页，低额度不必容纳整页快照。 */
public final class ForgeCaptureSource implements CaptureJob.Source {
    private final WorldServer world;
    private final CaptureRequest request;
    private long px, py, pz, collected;
    private int cursor;
    private boolean finished, blocksFinished;
    private int entityChunkX, entityChunkZ, entitySection;
    private final EntityIdScan entityIds = new EntityIdScan();
    private long entitySequence;
    public ForgeCaptureSource(WorldServer world, CaptureRequest request) {
        this.world=world; this.request=request;
        entityChunkX=Math.toIntExact(request.minX)>>4; entityChunkZ=Math.toIntExact(request.minZ)>>4;
    }
    @Override public SnapshotBatch collect(long deadline, long availableBytes) throws IOException {
        if (finished) return null;
        if (blocksFinished) return collectEntities(deadline,availableBytes);
        int ny = (int) Math.min(BodyWriter.PAGE_SIZE, request.sizeY() - py * BodyWriter.PAGE_SIZE);
        int nz = (int) Math.min(BodyWriter.PAGE_SIZE, request.sizeZ() - pz * BodyWriter.PAGE_SIZE);
        int total = BodyWriter.cellCount(px, py, pz, request.sizeX(), request.sizeY(), request.sizeZ());
        int start = cursor;
        ArrayList<Cell> cells = new ArrayList<>(); long occupied = 128;
        net.minecraft.world.chunk.Chunk chunk = null;
        java.util.Map<Block, String[]> identities = new java.util.IdentityHashMap<>();
        while (cursor < total && System.nanoTime() < deadline) {
            int x = Math.toIntExact(request.minX + px * BodyWriter.PAGE_SIZE + cursor / (ny * nz));
            int y = Math.toIntExact(request.minY + py * BodyWriter.PAGE_SIZE + (cursor / nz) % ny);
            int z = Math.toIntExact(request.minZ + pz * BodyWriter.PAGE_SIZE + cursor % nz);
            // 按当前区块同步申请，现场引用仅限本次宿主调用；不整区加载、不跨 tick 或后台持有区块。
            if (chunk == null || chunk.xPosition != (x >> 4) || chunk.zPosition != (z >> 4)) chunk=world.getChunkFromChunkCoords(x>>4,z>>4);
            Block block = chunk.getBlock(x & 15, y, z & 15);
            String[] info = identities.get(block);
            if (info == null) {
                String name = (String) Block.blockRegistry.getNameForObject(block);
                if (name == null) throw new IOException("方块没有注册身份：" + x + "," + y + "," + z);
                ModContainer mod = Loader.instance().getIndexedModList().get(name.substring(0, name.indexOf(':')));
                info = new String[] { name, mod == null ? "unknown" : mod.getVersion() }; identities.put(block, info);
            }
            String identity = info[0], version = info[1];
            int metadata = world.getBlockMetadata(x, y, z); TileEntity tile = world.getTileEntity(x, y, z);
            String machine = club.heiqi.qz_architect.platform.forge.content.GregTechCapture.basicMachineName(tile);
            // 包含 Cell、列表/数组引用和字符串的保守计费；NBT 另计复制与序列化缓冲余量。
            long base = 160L + identity.length() * 2L + version.length() * 2L + (machine == null ? 0 : machine.length() * 2L);
            if (base > availableBytes - occupied) {
                if (!cells.isEmpty()) break;
                throw tooLarge(x, y, z, availableBytes);
            }
            byte[] nbt = null;
            if (tile != null) {
                int maximum = (int) Math.min(ValueCodec.MAX_BYTES / 2, (availableBytes - occupied - base) / 4);
                NBTTagCompound tag = new NBTTagCompound(); tile.writeToNBT(tag);
                LimitedBytes bytes = new LimitedBytes(maximum);
                try { CompressedStreamTools.write(tag, new DataOutputStream(bytes)); }
                catch (CaptureJob.SnapshotSpaceException e) {
                    if (!cells.isEmpty()) break;
                    throw tooLarge(x, y, z, availableBytes);
                }
                nbt = bytes.bytes();
            }
            occupied += base + (nbt == null ? 0 : nbt.length * 4L);
            cells.add(new Cell(identity, metadata, nbt, version, x - (long) request.minX, y - (long) request.minY, z - (long) request.minZ, machine)); cursor++; collected = Math.incrementExact(collected);
        }
        if (cells.isEmpty()) return null;
        Batch batch = new Batch(px, py, pz, start, total, cells.toArray(new Cell[0]), occupied);
        if (cursor == total) {
            cursor = 0;
            if (pz < (request.sizeZ() - 1) / BodyWriter.PAGE_SIZE) pz++;
            else { pz = 0; if (py < (request.sizeY() - 1) / BodyWriter.PAGE_SIZE) py++; else { py = 0; if (px < (request.sizeX() - 1) / BodyWriter.PAGE_SIZE) px++; else blocksFinished = true; } }
        }
        return batch;
    }
    private SnapshotBatch collectEntities(long deadline,long availableBytes) throws IOException {
        // 每次只看当前 chunk 的原有分层集合，绝不复制整份活跃 Entity 引用列表。
        net.minecraft.world.chunk.Chunk chunk=world.getChunkFromChunkCoords(entityChunkX,entityChunkZ);
        ArrayList<EntityCell> snapshots=new ArrayList<>(); long occupied=128;
        while (entitySection<chunk.entityLists.length && System.nanoTime()<deadline) {
            java.util.List entities=chunk.entityLists[entitySection];
            if (!entityIds.scan(entities.size(),i -> ((net.minecraft.entity.Entity)entities.get(i)).getEntityId(),deadline)) break;
            if (System.nanoTime()>=deadline) break;
            if (!entityIds.hasCandidate()) { entityIds.sectionDone(); entitySection++; continue; }
            int candidate=entityIds.candidate();
            net.minecraft.entity.Entity entity=world.getEntityByID(candidate);
            // ID 段只提供候选；重查活跃归属。玩家不属于可生成的蓝图实体，明确排除所有玩家子类。
            if (entity==null || entity instanceof net.minecraft.entity.player.EntityPlayer
                || !entity.addedToChunk || entity.chunkCoordX!=entityChunkX
                || entity.chunkCoordY!=entitySection || entity.chunkCoordZ!=entityChunkZ) { entityIds.advance(); continue; }
            double x=entity.posX-request.minX,y=entity.posY-request.minY,z=entity.posZ-request.minZ;
            // 提前排除明确选区外资料；后台仍以独立位置最终筛选，选区外 UUID 不入去重集合。
            if (entity.isDead || !Double.isFinite(x)||!Double.isFinite(y)||!Double.isFinite(z)
                || x<0||y<0||z<0||x>=request.sizeX()||y>=request.sizeY()||z>=request.sizeZ()) { entityIds.advance(); continue; }
            String identity=net.minecraft.entity.EntityList.getEntityString(entity);
            String sourceClass=entity.getClass().getName();
            if (identity==null || identity.isEmpty()
                || net.minecraft.entity.EntityList.stringToClassMapping.get(identity)!=entity.getClass())
                throw new IOException("实体没有可生成的注册身份：class="+sourceClass+"，UUID="+entity.getUniqueID());
            long base=256L+identity.length()*2L+sourceClass.length()*2L;
            if (base>availableBytes-occupied) {
                if (!snapshots.isEmpty()) break;
                throw new CaptureJob.SnapshotSpaceException("单实体快照超过当前bytes="+availableBytes+"，UUID="+entity.getUniqueID());
            }
            int maximum=(int)Math.min(ValueCodec.MAX_BYTES/2,(availableBytes-occupied-base)/4);
            java.util.UUID source=entity.getUniqueID(); float yaw=entity.rotationYaw,pitch=entity.rotationPitch;
            NBTTagCompound tag=new NBTTagCompound(); entity.writeToNBT(tag);
            LimitedBytes bytes=new LimitedBytes(maximum);
            try { CompressedStreamTools.write(tag,new DataOutputStream(bytes)); }
            catch (CaptureJob.SnapshotSpaceException tooLarge) { if (!snapshots.isEmpty()) break; throw tooLarge; }
            byte[] nbt=bytes.bytes(); occupied+=base+nbt.length*4L;
            snapshots.add(new EntityCell(identity,sourceClass,source,entitySequence,x,y,z,yaw,pitch,nbt));
            entitySequence=Math.incrementExact(entitySequence);
            entityIds.advance();
        }
        if (entitySection==chunk.entityLists.length) {
            entitySection=0; entityIds.sectionDone();
            if (entityChunkZ<(Math.toIntExact(request.maxZ)>>4)) entityChunkZ++;
            else { entityChunkZ=Math.toIntExact(request.minZ)>>4;
                if (entityChunkX<(Math.toIntExact(request.maxX)>>4)) entityChunkX++; else finished=true; }
        }
        return snapshots.isEmpty() ? null : new EntityBatch(snapshots.toArray(new EntityCell[0]),occupied,request.sizeX(),request.sizeY(),request.sizeZ());
    }
    private static CaptureJob.SnapshotSpaceException tooLarge(int x, int y, int z, long bytes) {
        return new CaptureJob.SnapshotSpaceException("单格快照超过当前可用bytes=" + bytes + "或来源片段限额，位置：" + x + "," + y + "," + z);
    }
    /** 限制序列化缓冲增长；第三方 writeToNBT 构造 tag 的瞬时内存仍由平台能力负责。 */
    private static final class LimitedBytes extends OutputStream {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream(0);
        private final int maximum;
        LimitedBytes(int maximum) { this.maximum = maximum; }
        private void room(int count) throws IOException {
            if (count > maximum - out.size()) throw new CaptureJob.SnapshotSpaceException("来源NBT超过快照余量或单片段限额");
        }
        @Override public void write(int value) throws IOException { room(1); out.write(value); }
        @Override public void write(byte[] bytes, int offset, int length) throws IOException { room(length); out.write(bytes, offset, length); }
        byte[] bytes() { return out.toByteArray(); }
    }
    @Override public boolean finished() { return finished; }
    @Override public String progress() { return "格位=" + collected + "，页=(" + px + "," + py + "," + pz + ")，页内=" + cursor + "，实体="+entitySequence+"，实体区块=("+entityChunkX+","+entityChunkZ+")，采集结束=" + finished; }
    @Override public void close() { finished = true; entityIds.sectionDone(); }
    public static final class Cell {
        public final String identity, modVersion, machineName;
        public final long x, y, z;
        public final int metadata;
        public final byte[] nbt;
        Cell(String identity, int metadata, byte[] nbt, String modVersion, long x, long y, long z, String machineName) {
            this.identity=identity; this.metadata=metadata; this.nbt=nbt; this.modVersion=modVersion;
            this.x=x; this.y=y; this.z=z; this.machineName=machineName;
        }
    }
    public static final class EntityCell {
        public final String identity, sourceClass;
        public final java.util.UUID source;
        public final long sequence;
        public final double x,y,z;
        public final float yaw,pitch;
        public final byte[] nbt;
        EntityCell(String identity,String sourceClass,java.util.UUID source,long sequence,double x,double y,double z,float yaw,float pitch,byte[] nbt) {
            this.identity=identity;this.sourceClass=sourceClass;this.source=source;this.sequence=sequence;
            this.x=x;this.y=y;this.z=z;this.yaw=yaw;this.pitch=pitch;this.nbt=nbt;
        }
    }
    public static final class EntityBatch implements SnapshotBatch {
        public EntityCell[] entities;
        public final long sizeX,sizeY,sizeZ;
        private final long bytes;
        EntityBatch(EntityCell[] entities,long bytes,long sizeX,long sizeY,long sizeZ) { this.entities=entities;this.bytes=bytes;this.sizeX=sizeX;this.sizeY=sizeY;this.sizeZ=sizeZ; }
        @Override public long occupiedBytes() { return bytes; }
        @Override public void release() { entities=null; }
    }
    public static final class Batch implements SnapshotBatch {
        public final long pageX, pageY, pageZ;
        public final int offset, pageCells;
        public Cell[] cells;
        private final long bytes;
        Batch(long x, long y, long z, int offset, int total, Cell[] cells, long bytes) {
            pageX=x; pageY=y; pageZ=z; this.offset=offset; pageCells=total; this.cells=cells; this.bytes=bytes;
        }
        @Override public long occupiedBytes() { return bytes; }
        @Override public void release() { cells = null; }
    }
}
