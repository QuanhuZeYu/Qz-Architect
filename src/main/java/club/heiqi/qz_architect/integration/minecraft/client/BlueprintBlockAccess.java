package club.heiqi.qz_architect.integration.minecraft.client;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.ghost.GhostStateView;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.integration.minecraft.MinecraftContentRules;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.integration.minecraft.ResolvedBlockState;
import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;
import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.IBlockAccess;
import net.minecraft.world.biome.BiomeGenBase;
import net.minecraftforge.common.util.ForgeDirection;

/** 精确模型适配器使用的 Minecraft 侧蓝图状态视图。 */
@SideOnly(Side.CLIENT)
final class BlueprintBlockAccess implements IBlockAccess {

    private static final ContentId TRANSFORM_UNSUPPORTED = ContentId.parse("qz_architect:transform_unsupported");

    private final GhostStateView states;
    private final MinecraftContentRules stateAdapter;
    private final Map<BlueprintContent, ResolvedBlockState> resolved = new HashMap<BlueprintContent, ResolvedBlockState>();

    BlueprintBlockAccess(GhostStateView states, MinecraftContentRules stateAdapter) {
        this.states = Objects.requireNonNull(states, "states");
        this.stateAdapter = Objects.requireNonNull(stateAdapter, "stateAdapter");
    }

    ResolvedBlockState resolve(BlueprintContent state) {
        ResolvedBlockState result = resolved.get(state);
        if (result != null) {
            return result;
        }
        try {
            result = stateAdapter.resolve(state);
            if (result == null) throw new IOException("Unsupported ghost content");
        } catch (IOException failure) {
            throw new IllegalArgumentException("Blueprint state cannot be adapted for ghost rendering", failure);
        }
        resolved.put(state, result);
        return result;
    }

    boolean appendBlockModel(club.heiqi.qz_architect.blueprint.ghost.GhostModelContext context,
        club.heiqi.qz_architect.blueprint.ghost.GhostMesh.Builder output, Block block, int metadata) {
        return CarriedGhostModel.append(stateAdapter, context, output, block, metadata);
    }

    /** 特殊预览只读既有可信组件服务的限额解码结果，不构造世界 TileEntity。 */
    net.minecraft.nbt.NBTTagCompound readComponentFields(
        club.heiqi.qz_architect.blueprint.model.ComponentData data) throws IOException {
        return stateAdapter.components().readFields(data);
    }

    @Override
    public Block getBlock(int x, int y, int z) {
        BlueprintState state = states.get(x, y, z);
        return isTransformDiagnostic(state) ? Blocks.air : resolve(states.content(x, y, z)).getBlock();
    }

    @Override
    public TileEntity getTileEntity(int x, int y, int z) {
        return null;
    }

    @Override
    public int getLightBrightnessForSkyBlocks(int x, int y, int z, int minimumBlockLight) {
        return 0x00F000F0;
    }

    @Override
    public int getBlockMetadata(int x, int y, int z) {
        BlueprintState state = states.get(x, y, z);
        return isTransformDiagnostic(state) ? 0 : resolve(states.content(x, y, z)).getMetadata();
    }

    @Override
    public int isBlockProvidingPowerTo(int x, int y, int z, int direction) {
        return getBlock(x, y, z).isProvidingWeakPower(this, x, y, z, direction);
    }

    @Override
    public boolean isAirBlock(int x, int y, int z) {
        return getBlock(x, y, z) == Blocks.air;
    }

    @Override
    public BiomeGenBase getBiomeGenForCoords(int x, int z) {
        return BiomeGenBase.plains;
    }

    @Override
    public int getHeight() {
        return 256;
    }

    @Override
    public boolean extendedLevelsInChunkCache() {
        return false;
    }

    @Override
    public boolean isSideSolid(int x, int y, int z, ForgeDirection side, boolean defaultValue) {
        Block block = getBlock(x, y, z);
        return block == Blocks.air ? false : block.isSideSolid(this, x, y, z, side);
    }

    private static boolean isTransformDiagnostic(BlueprintState state) {
        return !state.isEmpty() && TRANSFORM_UNSUPPORTED.equals(state.getType());
    }
}
