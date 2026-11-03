package club.heiqi.qz_architect.platform.forge.construction;

import java.io.IOException;

import club.heiqi.qz_architect.core.construction.ConstructionFailure;
import java.lang.reflect.Modifier;
import java.util.Map;
import java.util.UUID;

import net.minecraft.block.Block;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityList;
import net.minecraft.inventory.IInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;

import club.heiqi.qz_architect.core.construction.CreativeRestoreJob;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import cpw.mods.fml.relauncher.ReflectionHelper;

/**
 * 宿主直接写区块存储恢复原始快照；setBlock 的 onBlockAdded/breakBlock 回调归常规放置流程。
 * 初始 TE 与格位一同安装，方块齐备后重装最终 TE，随后发布邻居更新并单列局部异常。
 */
final class ForgeCreativeRestoreWorld implements CreativeRestoreJob.WorldAccess {

    private final Thread host = Thread.currentThread();
    private final WorldServer world;
    private final ForgeConstructionChunks chunks;
    private final ForgeBlockPlacement placement;
    private Chunk chunk;
    private int baseX, baseZ;
    private boolean closed, lightWindow, preparingWindow;
    private java.util.function.Consumer<Throwable> itemProblem;

    void onProblem(java.util.function.Consumer<Throwable> listener) {
        itemProblem = java.util.Objects.requireNonNull(listener);
    }

    ForgeCreativeRestoreWorld(InstanceFacts facts, WorldServer world) {
        if (world == null || world.isRemote || world.provider.dimensionId != facts.dimension)
            throw new IllegalArgumentException("创造恢复世界与实例不符");
        this.world = world;
        chunks = new ForgeConstructionChunks(world);
        placement = new ForgeBlockPlacement(world, chunks, error -> itemProblem.accept(error));
    }

    int height() {
        return world.getHeight();
    }

    private void requireHost() throws IOException {
        if (Thread.currentThread() != host) throw new ConstructionFailure("创造恢复世界操作必须在服务器线程");
        if (closed) throw new ConstructionFailure("创造恢复世界端口已关闭");
        if (world.captureBlockSnapshots) throw new IOException("世界正在捕获其他操作，不能恢复原始数据");
    }

    static Block block(String identity) throws IOException {
        Block block = (Block) Block.blockRegistry.getObject(identity);
        if (block == null || !identity.equals(Block.blockRegistry.getNameForObject(block)))
            throw new IOException("方块注册身份不可用：" + identity);
        return block;
    }

    boolean prepare(int stage, int x, int y, int z, long deadline) throws IOException {
        requireHost();
        if (stage == 6) return true;
        try {
            if (chunk != null && (baseX != (x & ~15) || baseZ != (z & ~15))) {
                if (!placement.pending()) finishFlush();
                else if (!flush(deadline)) return false;
            }
            preparingWindow = true;
            boolean lighting = stage == 0 || stage == 1 || stage == 4;
            int bx = x & ~15, bz = z & ~15;
            if (chunk == null || lighting && !lightWindow) {
                int[] region = lighting
                    ? new int[] { (bx - 18) >> 4, (bz - 18) >> 4, (bx + 33) >> 4, (bz + 33) >> 4 }
                    : new int[] { x >> 4, z >> 4, x >> 4, z >> 4 };
                if (!chunks.retainRegions(java.util.Collections.singletonList(region), deadline)) return false;
                acquireUnit(x, y, z);
                lightWindow = lighting;
            }
            preparingWindow = false;
            return true;
        } catch (ForgeConstructionChunks.CapacityGap gap) {
            // 准备阶段尚未执行新动作，归还已申请的部分窗口，再反馈此项能力缺口。
            finishFlush();
            throw new CreativeRestoreJob.CapabilityGap(gap.getMessage(), gap);
        }
    }

    void apply(int stage, int x, int y, int z, String identity, int metadata, NBTTagCompound tag) throws IOException {
        requireHost();
        if (stage == 6) {
            if (tag == null) {
                // MalisisDoors 等提供者的上半部工厂可返回 null，TE 需求由具体 metadata 的工厂结果确定。
                // 工厂在预检阶段确认来源需求；所需资料缺失时在写入前失败，初始 TE 采用完整来源构造。
                if (block(identity).createTileEntity(world, metadata) != null) throw new IOException(
                    "原始TE资料缺失：" + identity + " metadata=" + metadata + " @ " + x + "," + y + "," + z);
            } else preflight(identity, metadata, tag, x, y, z);
            return;
        }
        acquireUnit(x, y, z);
        if (stage == 0 || stage == 1 || stage == 4) ensureLightWindow();
        if (stage == 2) {
            chunk.setChunkModified();
            spawn(tag);
            return;
        }
        Block block = block(identity);
        if (stage == 0) {
            TileEntity initial = restoredTile(tag, x, y, z);
            placement.place(x, y, z, block, metadata, ForgeBlockPlacement.Policy.RESTORE, initial);
        } else if (stage == 1) {
            placement.tile(x, y, z, restoredTile(tag, x, y, z));
        } else if (stage == 4) {
            placement.notifyNeighbors(x, y, z, block, true);
        } else throw new IOException("未知创造恢复阶段");
    }

    /** 两次 TE 安装共用缺省规则；显式空库存也是蓝图事实，现场仅补未声明的库存。 */
    private TileEntity restoredTile(NBTTagCompound tag, int x, int y, int z) throws IOException {
        if (tag == null) return null;
        TileEntity tile = TileEntity.createAndLoadEntity(tag);
        if (tile == null) throw new CreativeRestoreJob.CapabilityGap("TE类型无法构造：" + tag.getString("id"));
        if (!(tile instanceof IInventory) || tag.hasKey("Items") || tag.hasKey("Inventory")) return tile;
        // 类型预检不加载现场；正式应用已持有目标区块，写入前按最新现场重新校验。
        if (!world.getChunkProvider().chunkExists(x >> 4, z >> 4)) return tile;
        TileEntity previous = world.getTileEntity(x, y, z);
        if (!(previous instanceof IInventory)) return tile;
        IInventory source = (IInventory) previous, target = (IInventory) tile;
        String context = " blockEntity=" + tag.getString("id") + " @ " + x + "," + y + "," + z;
        try {
            int slots = source.getSizeInventory();
            if (previous.getClass() != tile.getClass() || slots != target.getSizeInventory())
                throw new CreativeRestoreJob.CapabilityGap("缺省库存与目标TE类别或槽数不兼容" + context);
            for (int slot = 0; slot < slots; slot++) {
                ItemStack stack = source.getStackInSlot(slot);
                target.setInventorySlotContents(slot, stack == null ? null : stack.copy());
            }
            // 宿主 setter 可能截断堆叠；只修改未安装的新 TE，完整回读通过后才允许移除现场。
            for (int slot = 0; slot < slots; slot++)
                if (!ItemStack.areItemStacksEqual(source.getStackInSlot(slot), target.getStackInSlot(slot)))
                    throw new CreativeRestoreJob.CapabilityGap("目标TE无法精确保留缺省库存 slot=" + slot + context);
        } catch (RuntimeException failure) {
            throw new CreativeRestoreJob.CapabilityGap("缺省库存无法安全保留" + context, failure);
        }
        return tile;
    }

    private void spawn(NBTTagCompound tag) throws IOException {
        // Riding/Leash 关系需要完整恢复能力；此入口遇到关系来源时报告失败。
        if (tag.hasKey("Riding") || tag.hasKey("Leash")) throw new IOException("实体关系来源尚无完整恢复能力");
        UUID id = UUID.randomUUID();
        tag.setLong("UUIDMost", id.getMostSignificantBits());
        tag.setLong("UUIDLeast", id.getLeastSignificantBits());
        tag.removeTag("PersistentIDMSB");
        tag.removeTag("PersistentIDLSB");
        Entity entity = EntityList.createEntityFromNBT(tag, world);
        if (entity == null) throw new IOException("实体类型不可用：" + tag.getString("id"));
        // readFromNBT 按 Pos 重建位置，悬挂实体按 Tile 锚点重建包围盒；生成时沿用该结果。
        if (!world.spawnEntityInWorld(entity))
            throw new IOException("平台未接受恢复实体：" + tag.getString("id"));
    }

    private void acquireUnit(int x, int y, int z) throws IOException {
        int nextX = x & ~15, nextZ = z & ~15;
        if (chunk != null && baseX == nextX && baseZ == nextZ) return;
        if (chunk != null) throw new IOException("创造恢复跨区块前尚有待提交更新");
        if (!chunks.holds(x, z)) throw new IOException("恢复动作区块尚未准备完成");
        baseX = nextX;
        baseZ = nextZ;
        chunk = world.getChunkFromChunkCoords(x >> 4, z >> 4);
    }

    private void ensureLightWindow() throws IOException {
        if (!lightWindow) throw new IOException("恢复动作光照窗口尚未准备完成");
    }

    @Override
    public boolean flush(long deadline) throws IOException {
        requireHost();
        if (preparingWindow && !placement.pending()) return true;
        if (!placement.flush(deadline)) return false;
        finishFlush();
        return true;
    }

    private static IOException collect(IOException previous, Exception error) {
        IOException failure = error instanceof IOException ? (IOException) error : new IOException("创造复原收尾失败", error);
        if (previous == null) return failure;
        previous.addSuppressed(failure);
        return previous;
    }

    private void finishFlush() throws IOException {
        chunk = null;
        lightWindow = false;
        preparingWindow = false;
        IOException failure = null;
        try { chunks.close(); }
        catch (RuntimeException error) { failure = collect(failure, error); }
        if (failure != null) throw new ConstructionFailure("创造复原区块资源释放失败", failure);
    }

    String diagnostics() { return placement.diagnostics(); }

    private void preflight(String identity, int metadata, NBTTagCompound tag, int x, int y, int z) throws IOException {
        String id = tag.getString("id");
        boolean entity = identity.equals("entity");
        Class<?> type;
        if (entity) type = EntityList.stringToClassMapping.get(id);
        else {
            Map<?, ?> mappings = ReflectionHelper
                .getPrivateValue(TileEntity.class, null, "nameToClassMap", "field_145855_i");
            type = (Class<?>) mappings.get(id);
        }
        if (type == null || Modifier.isAbstract(type.getModifiers())) throw new IOException("来源类型未注册或不可实例化：" + id);
        try {
            if (entity) type.getConstructor(net.minecraft.world.World.class);
            else type.getConstructor();
        } catch (NoSuchMethodException error) {
            throw new IOException("来源类型缺少平台构造入口：" + id, error);
        }
        if (!entity && !identity.equals("tile")) {
            // 注册ID只证明可构造；目标方块工厂才裁决该metadata能绑定的实际TE类型。
            Block target = block(identity);
            if (!target.hasTileEntity(metadata))
                throw new CreativeRestoreJob.CapabilityGap("目标方块没有TE能力：" + identity + " metadata=" + metadata);
            TileEntity expected = target.createTileEntity(world, metadata);
            if (expected == null || expected.getClass() != type) throw new CreativeRestoreJob.CapabilityGap(
                "来源TE与目标方块类型不符：" + id
                    + " -> "
                    + identity
                    + " metadata="
                    + metadata
                    + " expected="
                    + (expected == null ? "none"
                        : expected.getClass()
                            .getName())
                    + " actual="
                    + type.getName());
            restoredTile(tag, x, y, z);
        }
    }

    @Override
    public void close() throws IOException {
        if (Thread.currentThread() != host) throw new IllegalStateException("创造恢复关闭必须在服务器线程");
        if (closed) return;
        IOException failure = null;
        try { placement.close(); }
        catch (IOException | RuntimeException error) { failure = collect(failure, error); }
        finally {
            try { finishFlush(); }
            catch (IOException | RuntimeException error) { failure = collect(failure, error); }
        }
        closed = true;
        if (failure != null) throw failure;
    }

    /** 停机时只提交已产生的世界副作用，省去网络更新；全部区块用途在保存前归还。 */
    @Override
    public void shutdown() throws IOException {
        if (Thread.currentThread() != host) throw new IllegalStateException("创造恢复停机必须在服务器线程");
        if (closed) return;
        try { placement.shutdown(); }
        finally { close(); }
    }
}
