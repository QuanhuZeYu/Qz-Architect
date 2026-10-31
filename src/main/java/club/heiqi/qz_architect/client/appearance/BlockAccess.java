package club.heiqi.qz_architect.client.appearance;

import java.util.HashMap;
import java.util.Map;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.IBlockAccess;
import net.minecraft.world.biome.BiomeGenBase;
import net.minecraftforge.common.util.ForgeDirection;

import club.heiqi.qz_architect.client.PreviewPart;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.SemanticValue;

/** 方块与外观字段来自预览局部快照，TileEntity 查询返回空；共享 Block 边界归客户端线程使用。 */
final class BlockAccess implements IBlockAccess {

    final PreviewPart part;
    final boolean terrain;
    private final Map<ContentRecord, State> resolved = new HashMap<>();
    private final PreviewPart.Key overrideKey;
    private final State override;
    private NBTTagCompound overrideFields;

    BlockAccess(PreviewPart part, boolean terrain) {
        this(part, terrain, null, null);
    }

    private BlockAccess(PreviewPart part, boolean terrain, PreviewPart.Key key, State state) {
        this.part = part;
        this.terrain = terrain;
        overrideKey = key;
        override = state;
    }

    BlockAccess carried(ModelContext context, Block block, int metadata) {
        return new BlockAccess(
            part,
            terrain,
            new PreviewPart.Key(context.getLocalX(), context.getLocalY(), context.getLocalZ()),
            new State(block, metadata));
    }

    BlockAccess carried(ModelContext context, Block block, int metadata, NBTTagCompound fields) {
        BlockAccess copy = carried(context, block, metadata);
        copy.overrideFields = fields;
        return copy;
    }

    State resolve(ContentRecord record) {
        if (record == null) return null;
        if (resolved.containsKey(record)) return resolved.get(record);
        State state = AppearanceStates.resolve(part.blockContent, record);
        resolved.put(record, state);
        return state;
    }

    private State at(int x, int y, int z) {
        PreviewPart.Key key = new PreviewPart.Key(x, y, z);
        if (key.equals(overrideKey)) return override;
        return resolve(part.neighbors.get(key));
    }

    NBTTagCompound fields(int x, int y, int z) {
        if (overrideFields != null && new PreviewPart.Key(x, y, z).equals(overrideKey)) return overrideFields;
        SemanticValue value = part.appearanceData.get(new PreviewPart.Key(x, y, z));
        if (value == null) return null;
        if (value.propertyValues()
            .containsKey("raw")) return AppearanceSnapshots.nbt(value);
        NBTTagCompound fields = new NBTTagCompound();
        for (Map.Entry<String, SemanticValue> field : value.propertyValues()
            .entrySet()) {
            SemanticValue v = field.getValue();
            String key = field.getKey();
            switch (v.type) {
                case TEXT:
                    fields.setString(key, v.text());
                    break;
                case BYTE:
                    fields.setByte(key, (byte) v.bits());
                    break;
                case INT:
                    fields.setInteger(key, (int) v.bits());
                    break;
                case FLOAT:
                    fields.setFloat(key, Float.intBitsToFloat((int) v.bits()));
                    break;
                default:
                    throw new IllegalArgumentException("外观快照字段类型不受支持: " + key);
            }
        }
        return fields;
    }

    /** BLOCKS 完整保留每个主体，邻接仍供模型形态推导；TERRAIN 按原版面可见规格裁剪。 */
    boolean visible(Block block, int x, int y, int z, int side) {
        return !terrain || block.shouldSideBeRendered(this, x, y, z, side);
    }

    @Override
    public Block getBlock(int x, int y, int z) {
        State state = at(x, y, z);
        return state == null ? Blocks.air : state.block;
    }

    @Override
    public int getBlockMetadata(int x, int y, int z) {
        State state = at(x, y, z);
        return state == null ? 0 : state.metadata;
    }

    @Override
    public TileEntity getTileEntity(int x, int y, int z) {
        return null;
    }

    @Override
    public int getLightBrightnessForSkyBlocks(int x, int y, int z, int minimum) {
        return 0x00F000F0;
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
        return Integer.MAX_VALUE;
    }

    @Override
    public boolean extendedLevelsInChunkCache() {
        return false;
    }

    @Override
    public boolean isSideSolid(int x, int y, int z, ForgeDirection side, boolean fallback) {
        Block block = getBlock(x, y, z);
        return block != Blocks.air && block.isSideSolid(this, x, y, z, side);
    }

    static final class State {

        final Block block;
        final int metadata;

        State(Block block, int metadata) {
            this.block = block;
            this.metadata = metadata;
        }
    }
}
