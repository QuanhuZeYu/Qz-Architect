package club.heiqi.qz_architect.integration.minecraft;

import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.entity.Entity;
import net.minecraft.item.Item;
import net.minecraft.profiler.Profiler;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;
import net.minecraft.world.WorldProvider;
import net.minecraft.world.WorldSettings;
import net.minecraft.world.WorldType;
import net.minecraft.world.chunk.IChunkProvider;

import club.heiqi.qz_architect.blueprint.fluid.FluidSourceObservation;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.SchemaRef;
import club.heiqi.qz_architect.blueprint.model.StateValue;
import club.heiqi.qz_architect.blueprint.placement.EffectOutcome;
import club.heiqi.qz_architect.blueprint.placement.EffectivePlacementTarget;
import club.heiqi.qz_architect.blueprint.placement.TargetProbePort;
import club.heiqi.qz_architect.integration.minecraft.vanilla.VanillaFluidSourceAdapter;

/**
 * 流体放置用例的共享夹具：临时换入只含原版水、流动水、石头与三种桶/木棍的注册表，
 * 以及一个按坐标记账的内存世界。关闭时恢复原注册表。
 */
public final class FluidPlacementFixture implements AutoCloseable {
    static final SchemaRef SCHEMA = new SchemaRef(ContentId.parse("fluid_test:state"), 0);
    static final ContentId META = ContentId.parse("fluid_test:meta");

    public final Block water = new Block(Material.water) {};
    final Block flowingWater = new Block(Material.water) {};
    final Block stone = new Block(Material.rock) {};
    final Item waterBucket = new Item();
    final Item lavaBucket = new Item();
    final Item bucket = new Item();
    final Item stick = new Item();
    private final Object blocks;
    private final Object items;
    private final Map<String, Block> byName = new LinkedHashMap<String, Block>();
    /** 覆写后可让宿主写调用在进入世界前被拒绝；null 走默认 setBlock。 */
    Supplier<EffectOutcome> placeOutcome;

    public FluidPlacementFixture() throws Exception {
        blocks = MinecraftContentRulesTest.HostRegistry.fresh(Block.class, 4095, 0, (char) 1);
        items = MinecraftContentRulesTest.HostRegistry.fresh(Item.class, 31999, 4096, (char) 2);
        MinecraftContentRulesTest.HostRegistry.copy(blocks, Block.blockRegistry);
        MinecraftContentRulesTest.HostRegistry.copy(items, Item.itemRegistry);
        MinecraftContentRulesTest.HostRegistry.copy(Block.blockRegistry,
            MinecraftContentRulesTest.HostRegistry.fresh(Block.class, 4095, 0, (char) 1));
        MinecraftContentRulesTest.HostRegistry.copy(Item.itemRegistry,
            MinecraftContentRulesTest.HostRegistry.fresh(Item.class, 31999, 4096, (char) 2));
        block(1, "minecraft:stone", stone);
        block(8, "minecraft:flowing_water", flowingWater);
        block(9, "minecraft:water", water);
        MinecraftContentRulesTest.HostRegistry.add(Item.itemRegistry, 4096, "minecraft:water_bucket", waterBucket);
        MinecraftContentRulesTest.HostRegistry.add(Item.itemRegistry, 4097, "minecraft:lava_bucket", lavaBucket);
        MinecraftContentRulesTest.HostRegistry.add(Item.itemRegistry, 4098, "minecraft:bucket", bucket);
        MinecraftContentRulesTest.HostRegistry.add(Item.itemRegistry, 4099, "minecraft:stick", stick);
    }

    private void block(int id, String name, Block block) throws Exception {
        MinecraftContentRulesTest.HostRegistry.add(Block.blockRegistry, id, name, block);
        byName.put(name, block);
    }

    @Override public void close() throws Exception {
        MinecraftContentRulesTest.HostRegistry.copy(Block.blockRegistry, blocks);
        MinecraftContentRulesTest.HostRegistry.copy(Item.itemRegistry, items);
    }

    static BlueprintContent content(String id, int meta) {
        return new BlueprintContent(BlueprintState.content(SCHEMA, ContentId.parse(id), new ContentId[] { META },
            new StateValue[] { StateValue.integer(meta) }), new ComponentData[0]);
    }

    static EffectivePlacementTarget target(String id, int meta) {
        return new EffectivePlacementTarget(content(id, meta), new ContentId[0],
            TargetProbePort.Comparison.HOST_COMPONENT_PRESENCE);
    }

    /** 与原版绑定同一口径：液体只按方块与 metadata 解释源性质，不读坐标。 */
    PlacementStateResolver states() {
        return new PlacementStateResolver() {
            @Override public ResolvedBlockState resolve(BlueprintContent content) {
                if (content.getState().isEmpty()) return null;
                Block block = byName.get(content.getState().getType().toString());
                return block == null ? null
                    : new ResolvedBlockState(block, content.getState().getPropertyValue(0).getInteger());
            }
            @Override public EffectOutcome place(World world, int x, int y, int z, ResolvedBlockState target) {
                return placeOutcome == null ? PlacementStateResolver.super.place(world, x, y, z, target)
                    : placeOutcome.get();
            }
            @Override public boolean isLiquid(ResolvedBlockState state) {
                return state.getBlock().getMaterial().isLiquid();
            }
            @Override public FluidSourceObservation observeFluid(ContentId id, ResolvedBlockState state) {
                return isLiquid(state) ? new VanillaFluidSourceAdapter().observe(state.getBlock(), state.getMetadata())
                    : null;
            }
        };
    }

    MinecraftPlacementWorldBridge bridge(CellWorld world) {
        return new MinecraftPlacementWorldBridge(world, states(), new MinecraftTileEntityDataAdapter(),
            new BlockIdentityResolver() {
                @Override public String nameOf(Block block) {
                    Object name = Block.blockRegistry.getNameForObject(block);
                    return name == null ? null : name.toString();
                }
                @Override public boolean knows(String blockName) { return byName.containsKey(blockName); }
                @Override public Block blockOf(String blockName) { return byName.get(blockName); }
            });
    }

    /** 按坐标记账的内存世界；Unsafe 分配跳过宿主构造器，字段在工厂里显式初始化。 */
    static final class CellWorld extends World {
        Map<String, Block> cells;
        Map<String, Integer> metadata;
        Map<String, TileEntity> tiles;
        int writes;
        /** 写入落地后再抛出：用来制造「世界已变、回执未知」。 */
        boolean failAfterWrite;

        CellWorld() {
            super(null, "fluid", (WorldProvider) null,
                new WorldSettings(0L, WorldSettings.GameType.SURVIVAL, false, false, WorldType.FLAT), (Profiler) null);
        }

        static CellWorld create() throws Exception {
            Field field = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            field.setAccessible(true);
            CellWorld world = (CellWorld) ((sun.misc.Unsafe) field.get(null)).allocateInstance(CellWorld.class);
            world.cells = new HashMap<String, Block>();
            world.metadata = new HashMap<String, Integer>();
            world.tiles = new HashMap<String, TileEntity>();
            return world;
        }

        void put(int x, int y, int z, Block block, int meta) {
            cells.put(key(x, y, z), block);
            metadata.put(key(x, y, z), Integer.valueOf(meta));
        }

        void clear(int x, int y, int z) {
            cells.remove(key(x, y, z));
            metadata.remove(key(x, y, z));
            tiles.remove(key(x, y, z));
        }

        private static String key(int x, int y, int z) { return x + "," + y + "," + z; }

        @Override public Block getBlock(int x, int y, int z) { return cells.get(key(x, y, z)); }
        @Override public boolean isAirBlock(int x, int y, int z) { return cells.get(key(x, y, z)) == null; }
        @Override public int getBlockMetadata(int x, int y, int z) {
            Integer meta = metadata.get(key(x, y, z));
            return meta == null ? 0 : meta.intValue();
        }
        @Override public TileEntity getTileEntity(int x, int y, int z) { return tiles.get(key(x, y, z)); }
        @Override public boolean setBlock(int x, int y, int z, Block block, int meta, int flags) {
            writes++;
            put(x, y, z, block, meta);
            if (failAfterWrite) throw new IllegalStateException("邻块回调在写入后抛出");
            return true;
        }
        @Override public boolean setBlockMetadataWithNotify(int x, int y, int z, int meta, int flags) {
            metadata.put(key(x, y, z), Integer.valueOf(meta));
            return true;
        }
        @Override public void markBlockForUpdate(int x, int y, int z) {}
        @Override protected IChunkProvider createChunkProvider() { throw new UnsupportedOperationException(); }
        @Override protected int func_152379_p() { return 0; }
        @Override public Entity getEntityByID(int id) { return null; }
    }
}
