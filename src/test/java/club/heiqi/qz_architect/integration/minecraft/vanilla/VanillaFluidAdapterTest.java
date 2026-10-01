package club.heiqi.qz_architect.integration.minecraft.vanilla;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

import cpw.mods.fml.common.registry.FMLControlledNamespacedRegistry;
import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import club.heiqi.qz_architect.blueprint.fluid.FluidContainerAction;
import club.heiqi.qz_architect.blueprint.fluid.FluidContainerOffer;
import club.heiqi.qz_architect.blueprint.fluid.FluidContainerReturn;
import club.heiqi.qz_architect.blueprint.fluid.FluidRequirement;
import club.heiqi.qz_architect.blueprint.fluid.FluidSourceObservation;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.EnvironmentManifest;

/**
 * 用真实注册身份驱动原版流体适配器；退出时恢复全局方块与物品注册表。
 *
 * <p>纯 JVM 未 bootstrap 时 {@code Blocks.water} 与 {@code Items.water_bucket} 都是 {@code null}，
 * 因此这里按注册名建立替身身份，顺带覆盖「恒等比较在空静态字段下误判」这条回归。</p>
 */
public class VanillaFluidAdapterTest {
    private static final ContentId WATER = ContentId.parse("minecraft:water");
    private static final ContentId LAVA = ContentId.parse("minecraft:lava");
    private static final ContentId UNITS = ContentId.parse("qz_architect:fluid_units");

    private final VanillaFluidSourceAdapter sources = new VanillaFluidSourceAdapter();
    private final VanillaFluidContainerAdapter containers = new VanillaFluidContainerAdapter();
    private Object previousBlocks;
    private Object previousItems;
    private Item waterBucket;
    private Item lavaBucket;
    private Item emptyBucket;
    private Block water;
    private Block flowingWater;
    private Block lava;
    private Block stone;

    @Before public void installRegistryFixture() throws Exception {
        previousBlocks = freshRegistriesAndSwap(Block.class, 4095, 0, (char) 1, true);
        previousItems = freshRegistriesAndSwap(Item.class, 31999, 4096, (char) 2, false);
        water = block("minecraft:water");
        flowingWater = block("minecraft:flowing_water");
        lava = block("minecraft:lava");
        stone = block("minecraft:stone");
        waterBucket = item("minecraft:water_bucket");
        lavaBucket = item("minecraft:lava_bucket");
        emptyBucket = item("minecraft:bucket");
    }

    @After public void restoreRegistries() throws Exception {
        // 夹具可能在中途失败，未建立的快照不得以 null 回写（会掩盖原始失败）。
        if (previousBlocks != null) swap(Block.class, previousBlocks);
        if (previousItems != null) swap(Item.class, previousItems);
    }

    @Test public void onlyMetadataLevelZeroIsAProvenSource() {
        assertEquals(FluidSourceObservation.Kind.SOURCE, sources.observe(water, 0).kind());
        assertEquals(FluidSourceObservation.Kind.FLOWING, sources.observe(water, 3).kind());
        assertEquals(FluidSourceObservation.Kind.FLOWING, sources.observe(flowingWater, 1).kind());
        assertEquals(FluidSourceObservation.Kind.FALLING, sources.observe(water, 8).kind());
        assertEquals(FluidSourceObservation.Kind.FALLING, sources.observe(lava, 9).kind());
        assertEquals(FluidSourceObservation.Kind.SOURCE, sources.observe(flowingWater, 0).kind());
        assertEquals(WATER, sources.observe(flowingWater, 0).getFluid());
        assertEquals(LAVA, sources.observe(lava, 0).getFluid());
    }

    @Test public void unprovableBlockKeepsCauseAndRawIdentity() {
        FluidSourceObservation observation = sources.observe(stone, 0);

        assertEquals(FluidSourceObservation.Kind.UNKNOWN, observation.kind());
        assertFalse(observation.isReliableSource());
        assertNotNull(observation.cause());
        assertEquals("minecraft:stone#0",
            new String(observation.getRaw().getBytes(), java.nio.charset.StandardCharsets.UTF_8));
        assertEquals(FluidSourceObservation.Kind.UNKNOWN, sources.observe(stone, 15).kind());
    }

    @Test public void nullBlockIsUnknownInsteadOfFalselyMatchingUninitializedStatics() {
        assertEquals(FluidSourceObservation.Kind.UNKNOWN, sources.observe(null, 0).kind());
        assertEquals(FluidSourceObservation.Kind.UNKNOWN, sources.observe(water, 16).kind());
        assertEquals(FluidSourceObservation.Kind.UNKNOWN, VanillaFluidSourceAdapter.classify(16));
    }

    @Test public void vanillaBucketsProvideOneThousandUnitsAndReturnEmptyBucket() {
        FluidContainerOffer offer = containers.inspect(new ItemStack(waterBucket, 1, 0),
            EnvironmentManifest.unknown());
        assertEquals(FluidContainerOffer.ContainerKind.CONSUMABLE, offer.kind());
        assertEquals(1000L, offer.transferable());

        FluidContainerAction action = containers.consume(new ItemStack(waterBucket, 1, 0),
            new FluidRequirement(WATER, 1000L, UNITS));
        assertEquals(1000L, action.consumedUnits());
        assertEquals(0L, action.remainingUnits());
        assertEquals(FluidContainerReturn.Kind.EMPTY, action.returnValue().getKind());
        assertEquals(ContentId.parse("minecraft:bucket"), action.returnValue().container());

        assertEquals(LAVA, containers.inspect(new ItemStack(lavaBucket, 1, 0),
            EnvironmentManifest.unknown()).fluid());
    }

    @Test public void unsupportedAndWrongFluidContainersNeverBecomeFreeSupply() {
        assertEquals(FluidContainerOffer.ContainerKind.UNSUPPORTED,
            containers.inspect(new ItemStack(emptyBucket, 1, 0), EnvironmentManifest.unknown()).kind());
        assertThrows(IllegalArgumentException.class, () -> containers.consume(
            new ItemStack(emptyBucket, 1, 0), new FluidRequirement(WATER, 1000L, UNITS)));
        assertThrows(IllegalArgumentException.class, () -> containers.consume(
            new ItemStack(lavaBucket, 1, 0), new FluidRequirement(WATER, 1000L, UNITS)));
        assertThrows("整桶容器不能证明部分余量，必须在副作用前拒绝", IllegalArgumentException.class,
            () -> containers.consume(new ItemStack(waterBucket, 1, 0),
                new FluidRequirement(WATER, 500L, UNITS)));
    }

    private Object freshRegistriesAndSwap(Class<?> type, int max, int min, char kind, boolean block)
        throws Exception {
        Object global = block ? Block.blockRegistry : Item.itemRegistry;
        Object previous = fresh(type, max, min, kind);
        copy(previous, global);
        copy(global, fresh(type, max, min, kind));
        return previous;
    }

    private static Block block(String name) throws Exception {
        Block value = new Block(Material.rock) {};
        add(Block.blockRegistry, nextBlockId(), name, value);
        return value;
    }

    private static int nextBlockId() {
        int id = 1;
        while (Block.blockRegistry.getObjectById(id) != null) id++;
        return id;
    }

    private static Item item(String name) throws Exception {
        Item value = new Item();
        add(Item.itemRegistry, nextItemId(), name, value);
        return value;
    }

    private static int nextItemId() {
        int id = 4096;
        while (Item.itemRegistry.getObjectById(id) != null) id++;
        return id;
    }

    private static void swap(Class<?> type, Object registry) throws Exception {
        copy(type == Block.class ? Block.blockRegistry : Item.itemRegistry, registry);
    }

    private static Object fresh(Class<?> type, int max, int min, char kind) throws Exception {
        Constructor<?> constructor = FMLControlledNamespacedRegistry.class
            .getDeclaredConstructor(String.class, int.class, int.class, Class.class, char.class);
        constructor.setAccessible(true);
        return constructor.newInstance(null, max, min, type, kind);
    }

    private static void copy(Object target, Object source) throws Exception {
        Method method = FMLControlledNamespacedRegistry.class
            .getDeclaredMethod("set", FMLControlledNamespacedRegistry.class);
        method.setAccessible(true);
        method.invoke(target, source);
    }

    private static void add(Object registry, int id, String name, Object value) throws Exception {
        Method method = FMLControlledNamespacedRegistry.class
            .getDeclaredMethod("addObjectRaw", int.class, String.class, Object.class);
        method.setAccessible(true);
        method.invoke(registry, id, name, value);
    }
}
