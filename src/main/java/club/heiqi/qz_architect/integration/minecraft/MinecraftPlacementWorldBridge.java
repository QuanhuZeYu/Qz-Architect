package club.heiqi.qz_architect.integration.minecraft;

import java.io.IOException;
import java.util.Objects;

import net.minecraft.block.Block;
import net.minecraft.world.World;

import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.model.ComponentChange;
import club.heiqi.qz_architect.integration.minecraft.LegacyBlockStateAdapter.ResolvedState;

/**
 * 放置作业的 Minecraft 宿主动作桥；复用状态与 NBT 适配器，集中观察、效果提交及诊断。
 *
 * <p>仅供所属世界的逻辑主线程调用，一个作业持有一个实例。调用者先保证区块可用，
 * 再完成权限、容器门控与首写前收费；本桥不加载区块、不持有账本、不决定业务终态。
 * 写调用的布尔回执原样返回，异常原样交给作业收敛，不回读世界将已接受的写调用改判为失败。</p>
 *
 * <p>这是宿主内部装配面，带平台类型的签名不作为无平台公共 API。
 * observation 只记录当前判断本来就读到的事实，供退款诊断使用；不是跨 tick 的世界缓存，
 * 更不是提交凭据。调用者在新判断、进入写调用和异常收敛时清空它。</p>
 */
public final class MinecraftPlacementWorldBridge {

    private final World world;
    private final PlacementStateResolver states;
    private final MinecraftTileEntityDataAdapter tileEntities;
    private final BlockIdentityResolver identities;
    private Block observedBlock;
    private int observedMetadata;
    private boolean observedMetadataKnown;

    public MinecraftPlacementWorldBridge(World world, PlacementStateResolver states,
        MinecraftTileEntityDataAdapter tileEntities, BlockIdentityResolver identities) {
        this.world = Objects.requireNonNull(world, "world");
        this.states = Objects.requireNonNull(states, "states");
        this.tileEntities = Objects.requireNonNull(tileEntities, "tileEntities");
        this.identities = Objects.requireNonNull(identities, "identities");
    }

    public void clearObservation() {
        observedBlock = null;
        observedMetadataKnown = false;
    }

    public Block observedBlock() {
        return observedBlock;
    }

    public int observedMetadata() {
        return observedMetadata;
    }

    public boolean observedMetadataKnown() {
        return observedMetadataKnown;
    }

    public boolean isAir(int x, int y, int z) {
        return world.isAirBlock(x, y, z);
    }

    public boolean isEmpty(int x, int y, int z) {
        return world.isAirBlock(x, y, z) && world.getTileEntity(x, y, z) == null;
    }

    /** APPLY 的事前比较保留两次读取；不与有效目标比较的短路规则混用。 */
    public boolean matchesStateBeforeWrite(int x, int y, int z, ResolvedState target) {
        Block block = world.getBlock(x, y, z);
        int metadata = world.getBlockMetadata(x, y, z);
        observedBlock = block;
        observedMetadata = metadata;
        observedMetadataKnown = true;
        return block == target.getBlock() && metadata == target.getMetadata();
    }

    /** 门控后的比较方式由作业传入；方块不同时不补读 metadata，metadata 不同时不读 TE。 */
    public boolean matches(int x, int y, int z, ResolvedState target, ComponentData data, boolean exactTileEntity) {
        Block block = world.getBlock(x, y, z);
        observedBlock = block;
        if (block != target.getBlock()) return false;
        int metadata = world.getBlockMetadata(x, y, z);
        observedMetadata = metadata;
        observedMetadataKnown = true;
        return metadata == target.getMetadata()
            && (exactTileEntity ? matchesTileEntity(x, y, z, data)
                : (world.getTileEntity(x, y, z) != null) == (data != null));
    }

    public boolean place(int x, int y, int z, ResolvedState target) {
        return states.place(world, x, y, z, target);
    }

    public boolean restoreMetadata(int x, int y, int z, ResolvedState target) {
        return states.restoreMetadata(world, x, y, z, target);
    }

    /** 仅执行核心明确允许的效果；旧适配器的 null 移除仅在桥内部生成。 */
    public boolean applyComponent(int x, int y, int z, ComponentChange change) {
        Objects.requireNonNull(change, "change");
        if (!ComponentData.BLOCK_ENTITY.equals(change.getId())) {
            throw new IllegalArgumentException("Unsupported component: " + change.getId());
        }
        ComponentData data = change.getKind() == ComponentChange.Kind.REMOVE ? null : change.getReplacement();
        try {
            return tileEntities.apply(world, x, y, z, data);
        } catch (IOException failure) {
            throw new IllegalStateException("Could not apply blueprint TileEntity NBT", failure);
        }
    }

    private boolean matchesTileEntity(int x, int y, int z, ComponentData data) {
        try {
            return tileEntities.matches(world, x, y, z, data);
        } catch (IOException failure) {
            throw new IllegalStateException("Could not verify blueprint TileEntity NBT", failure);
        }
    }

    public void notifyClient(int x, int y, int z) {
        world.markBlockForUpdate(x, y, z);
    }

    public String describeExpected(ResolvedState target, ComponentData data, boolean restoreTileEntity)
        throws IOException {
        String te = data == null ? "none" : !restoreTileEntity ? "ignored" : tileEntities.describe(data);
        return blockName(target.getBlock()) + "/" + target.getMetadata() + " te=" + te;
    }

    public String describeActual(int x, int y, int z) {
        Block block = world.getBlock(x, y, z);
        if (block == null) {
            return world.isAirBlock(x, y, z) ? "minecraft:air/0 te=none" : "unknown";
        }
        String te = tileEntities.describe(world, x, y, z);
        return blockName(block) + "/" + world.getBlockMetadata(x, y, z)
            + " te=" + (te == null ? "none" : te);
    }

    private String blockName(Block block) {
        if (block == null) return "minecraft:air";
        String name = identities.nameOf(block);
        return name == null ? "unknown" : name;
    }
}
