package club.heiqi.qz_architect.integration.minecraft;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertArrayEquals;
import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import org.junit.Test;
import cpw.mods.fml.common.registry.FMLControlledNamespacedRegistry;
import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.item.Item;
import net.minecraft.world.World;
import net.minecraft.world.WorldSettings;
import net.minecraft.world.WorldType;
import net.minecraft.world.WorldProvider;
import net.minecraft.profiler.Profiler;
import net.minecraft.entity.Entity;
import net.minecraft.world.chunk.IChunkProvider;
import club.heiqi.qz_architect.blueprint.adapter.BoundContribution;
import club.heiqi.qz_architect.blueprint.adapter.Capability;
import club.heiqi.qz_architect.blueprint.adapter.ContentRelations;
import club.heiqi.qz_architect.blueprint.adapter.ContentSelection;
import club.heiqi.qz_architect.blueprint.adapter.ContributionDescriptor;
import club.heiqi.qz_architect.blueprint.adapter.ContributionRegistry;
import club.heiqi.qz_architect.blueprint.adapter.ConversionResult;
import club.heiqi.qz_architect.blueprint.adapter.RuleSnapshot;
import club.heiqi.qz_architect.blueprint.adapter.SchemaRange;
import club.heiqi.qz_architect.blueprint.capture.DenseBlueprintCellSource;
import club.heiqi.qz_architect.blueprint.capture.LegacyBlockStateEncoding;
import club.heiqi.qz_architect.blueprint.model.Blueprint;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.RelativeOffset;
import club.heiqi.qz_architect.blueprint.model.SchemaRef;
import club.heiqi.qz_architect.blueprint.model.StateValue;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;

/** 真实捕获→完整cell→变换/关系→宿主解析/成本闭环，及旧快照不受重新绑定影响。 */
public class MinecraftContentRulesTest {
    private static final ContentId HOST = ContentId.parse("content_test:host");
    private static final ContentId BLUEPRINT = ContentId.parse("content_test:blueprint");
    private static final ContentId OWNER = ContentId.parse("content_test:provider");
    private static final ContentId PART = ContentId.parse("content_test:part");
    private static final SchemaRef SCHEMA = new SchemaRef(ContentId.parse("content_test:format"), 0);

    @Test public void oneBundleBindsBothSidesAndAllInterpretationsForWholePreparation() throws Exception {
        try (HostRegistry host = new HostRegistry()) {
            ContributionRegistry registry = new ContributionRegistry();
            HostContentContributor.register(registry);
            int[] configuration = { 1 };
            int[] binds = { 0 };
            registry.register(OWNER, Arrays.<Capability<?>>asList(MinecraftContentCapabilities.CAPTURE,
                MinecraftContentCapabilities.RESOLVE, MinecraftContentCapabilities.TRANSFORM,
                MinecraftContentCapabilities.RELATIONS, MinecraftContentCapabilities.COST,
                MinecraftContentCapabilities.CLASSIFY), () -> {
                    int value = configuration[0];
                    binds[0]++;
                    ContentRelations relations = new ContentRelations() {
                        public RelativeOffset partner(BlueprintContent content) { return groupPartner(content); }
                        public RelativeOffset groupPartner(BlueprintContent content) {
                            return new RelativeOffset(content.getState().getPropertyValue(0).getInteger() == 0 ? 1 : -1, 0, 0);
                        }
                        public boolean compatible(BlueprintContent first, BlueprintContent second) {
                            return first.getState().getPropertyValue(0).getInteger() != second.getState().getPropertyValue(0).getInteger();
                        }
                        public boolean canonicalAnchor(BlueprintContent content) { return content.getState().getPropertyValue(0).getInteger() == 0; }
                    };
                    return Arrays.<BoundContribution<?>>asList(
                        binding(MinecraftContentCapabilities.CAPTURE, HOST, MinecraftContentCapabilities.OBSERVATION, value,
                            observation -> ConversionResult.supported(content(observation.x()))),
                        binding(MinecraftContentCapabilities.RESOLVE, BLUEPRINT, SCHEMA, value,
                            content -> ConversionResult.supported(new ResolvedBlockState(host.block, value))),
                        binding(MinecraftContentCapabilities.TRANSFORM, BLUEPRINT, SCHEMA, value,
                            (content, transform) -> ConversionResult.supported(content)),
                        binding(MinecraftContentCapabilities.RELATIONS, BLUEPRINT, SCHEMA, value, relations),
                        binding(MinecraftContentCapabilities.COST, BLUEPRINT, SCHEMA, value,
                            (content, resolved) -> ConversionResult.supported(MaterialPrice.of(host.item, value))),
                        binding(MinecraftContentCapabilities.CLASSIFY, BLUEPRINT, SCHEMA, value,
                            (content, resolved) -> true));
                });
            registry.freeze();
            assertEquals(1, binds[0]);
            MinecraftContentRules first = new MinecraftContentRules(registry.snapshot());
            ProbeWorld world = world(host.block);
            world.alternate = host.alternate;
            BlueprintHeader header = new BlueprintHeader(ContentId.parse("content_test:blueprint_file"), "P", 3, 1, 1);
            DenseBlueprintCellSource source = new DenseBlueprintCellSource(header,
                (x,y,z) -> first.capture(world, Math.toIntExact(x), Math.toIntExact(y), Math.toIntExact(z)), first.policy());
            Blueprint blueprint = Blueprint.builder(header).append(source.getCell(0)).build();
            TransformedPlacementCursor cursor = new TransformedPlacementCursor(blueprint, OrthogonalTransform.identity(), first);
            BlueprintContent target = cursor.get(0).getContent();
            assertEquals(BLUEPRINT, target.getState().getType());
            BlueprintContent vanillaTarget = cursor.get(2).getContent();
            assertEquals(ContentId.parse("content_test:alternate"), vanillaTarget.getState().getType());
            assertSame(host.alternate, first.resolve(vanillaTarget).getBlock());
            assertTrue(first.isContainer(target, first.resolve(target)));
            assertFalse(SurvivalModeAdapter.INSTANCE.restoreTileEntityData(host.block, 1, null,
                first.isContainer(target, first.resolve(target))));
            assertArrayEquals(new int[] { 1, 0, 0 }, cursor.targetPartnerOffset(0));
            assertTrue(cursor.isCanonicalAnchor(0));
            assertFalse(cursor.isCanonicalAnchor(1));
            assertEquals(1, first.resolve(target).getMetadata());
            assertEquals(1, first.cost(target, first.resolve(target)).value().items().get(0).getDamage());
            configuration[0] = 2;
            registry.invalidate();
            MinecraftContentRules second = new MinecraftContentRules(registry.snapshot());
            assertEquals(2, binds[0]);
            assertNotEquals(first.snapshot().semanticFingerprint(), second.snapshot().semanticFingerprint());
            assertEquals(1, first.resolve(target).getMetadata());
            assertEquals(1, first.cost(target, first.resolve(target)).value().items().get(0).getDamage());
            assertEquals(2, second.resolve(target).getMetadata());
            assertEquals(2, second.cost(target, second.resolve(target)).value().items().get(0).getDamage());
            host.removeBlocks();
            assertThrows(java.io.IOException.class, () -> first.resolve(target));
        }
    }

    @Test public void explicitRefusalAndWrongSchemaNeverFallBackToVanilla() throws Exception {
        try (HostRegistry host = new HostRegistry()) {
            ContributionRegistry registry = new ContributionRegistry();
            HostContentContributor.register(registry);
            int[] calls = { 0 };
            registry.register(OWNER, MinecraftContentCapabilities.RESOLVE, () -> binding(
                MinecraftContentCapabilities.RESOLVE, HOST, LegacyBlockStateEncoding.SCHEMA, 1,
                content -> { calls[0]++; return ConversionResult.unsupported("explicit refusal"); }));
            registry.freeze();
            MinecraftContentRules rules = new MinecraftContentRules(registry.snapshot());
            BlueprintContent vanilla = new BlueprintContent(LegacyBlockStateEncoding.opaque(HOST, 0), new ComponentData[0]);
            assertNotNull(new LegacyBlockStateAdapter().resolve(vanilla.getState()));
            assertNull(rules.resolve(vanilla));
            BlueprintContent foreign = new BlueprintContent(BlueprintState.content(SCHEMA, HOST,
                new ContentId[0], new StateValue[0]), new ComponentData[0]);
            assertNull(rules.resolve(foreign));
            assertEquals(1, calls[0]);
            assertTrue(rules.snapshot().descriptors().stream().anyMatch(value -> value.id().equals(OWNER)));
        }
    }

    @Test public void identityTransformRequiresRestorationAndPreservesItsRefusal() throws Exception {
        try (HostRegistry host = new HostRegistry()) {
            BlueprintContent source = content(0);
            List<ConversionResult<ResolvedBlockState>> refusals = Arrays.asList(
                ConversionResult.unsupported("缺少恢复上下文"),
                ConversionResult.lossy(new ResolvedBlockState(host.block, 0),
                    Collections.singletonList(PART), "恢复会丢失运行位"));
            for (ConversionResult<ResolvedBlockState> refusal : refusals) {
                ContributionRegistry registry = new ContributionRegistry();
                HostContentContributor.register(registry);
                registry.register(OWNER, MinecraftContentCapabilities.TRANSFORM, () -> binding(
                    MinecraftContentCapabilities.TRANSFORM, BLUEPRINT, SCHEMA, 0,
                    (cell, transform) -> ConversionResult.supported(cell)));
                registry.register(OWNER, MinecraftContentCapabilities.RESOLVE, () -> binding(
                    MinecraftContentCapabilities.RESOLVE, BLUEPRINT, SCHEMA, 0, cell -> refusal));
                registry.freeze();
                ConversionResult<BlueprintContent> result = new MinecraftContentRules(registry.snapshot())
                    .transform(source, OrthogonalTransform.identity());
                assertEquals(refusal.kind(), result.kind());
                assertEquals(refusal.diagnostic(), result.diagnostic());
                assertEquals(refusal.losses(), result.losses());
                MinecraftContentRules rules = new MinecraftContentRules(registry.snapshot());
                BlueprintHeader header = new BlueprintHeader(ContentId.parse("content_test:diagnostics"), "D", 3, 1, 1);
                DenseBlueprintCellSource cells = new DenseBlueprintCellSource(header, (x,y,z) -> source, rules.policy());
                TransformedPlacementCursor cursor = new TransformedPlacementCursor(cells, OrthogonalTransform.mirrorX(), rules);
                club.heiqi.qz_architect.blueprint.placement.PlacementSlot slot = cursor.get(0);
                assertFalse(slot.isSupported());
                assertEquals(BLUEPRINT, slot.getDiagnostic().getContentId());
                assertEquals(2L, slot.getDiagnostic().getSourceIndex());
                assertEquals(0L, slot.getDiagnostic().getTargetIndex());
                assertEquals("transform", slot.getDiagnostic().getStage());
                assertTrue(slot.getDiagnostic().getReason().contains(refusal.kind().name()));
                assertTrue(slot.getDiagnostic().getReason().contains(refusal.diagnostic()));
            }
        }
    }

    @Test public void restorationFailureRetainsTheOriginalCause() throws Exception {
        try (HostRegistry host = new HostRegistry()) {
            IOException cause = new IOException("恢复器故障");
            ContributionRegistry registry = new ContributionRegistry();
            HostContentContributor.register(registry);
            registry.register(OWNER, MinecraftContentCapabilities.TRANSFORM, () -> binding(
                MinecraftContentCapabilities.TRANSFORM, BLUEPRINT, SCHEMA, 0,
                (cell, transform) -> ConversionResult.supported(cell)));
            registry.register(OWNER, MinecraftContentCapabilities.RESOLVE, () -> binding(
                MinecraftContentCapabilities.RESOLVE, BLUEPRINT, SCHEMA, 0,
                cell -> ConversionResult.failed(cause)));
            registry.freeze();
            MinecraftContentRules rules = new MinecraftContentRules(registry.snapshot());
            IOException failure = assertThrows(IOException.class,
                () -> rules.transform(content(0), OrthogonalTransform.identity()));
            assertSame(cause, failure.getCause());
        }
    }

    private static BlueprintContent content(int x) {
        return new BlueprintContent(BlueprintState.content(SCHEMA, BLUEPRINT,
            new ContentId[] { PART }, new StateValue[] { StateValue.integer(x) }), new ComponentData[0]);
    }
    @Test public void pricingPreservesRejectionLossAndFailureInsteadOfMakingThemFree() throws Exception {
        try (HostRegistry host = new HostRegistry()) {
            BlueprintContent content = new BlueprintContent(BlueprintState.content(SCHEMA, BLUEPRINT,
                new ContentId[0], new StateValue[0]), new ComponentData[0]);
            List<ConversionResult<MaterialPrice>> outcomes = Arrays.asList(
                ConversionResult.unsupported("没有可靠的物品映射"),
                ConversionResult.lossy(MaterialPrice.free(), Collections.singletonList(PART), "不能恢复附载"),
                ConversionResult.failed(new IOException("计价失败")));
            for (ConversionResult<MaterialPrice> outcome : outcomes) {
                ContributionRegistry registry = new ContributionRegistry();
                HostContentContributor.register(registry);
                registry.register(OWNER, MinecraftContentCapabilities.COST, () -> binding(
                    MinecraftContentCapabilities.COST, BLUEPRINT, SCHEMA, 0, (cell, state) -> outcome));
                registry.freeze();
                MinecraftContentRules rules = new MinecraftContentRules(registry.snapshot());
                ResolvedBlockState resolved = new ResolvedBlockState(host.block, 0);
                assertSame(outcome, rules.cost(content, resolved));
                assertSame(outcome, new PlacementItemCostResolver(rules).resolve(content, resolved));
            }
        }
    }

    @Test public void hostFallbackExcludesReservedVanillaNamesWhileTrustRemainsAvailable() throws Exception {
        try (HostRegistry host = new HostRegistry()) {
            HostRegistry.add(Block.blockRegistry, 3, "minecraft:stone", new Block(Material.rock) {});
            ContributionRegistry registry = new ContributionRegistry();
            HostContentContributor.register(registry);
            registry.freeze();
            RuleSnapshot snapshot = registry.snapshot();
            MinecraftContentRules rules = new MinecraftContentRules(snapshot);
            assertNotNull(rules.components());
            assertEquals(RuleSnapshot.SelectionKind.SELECTED, snapshot.select(MinecraftContentCapabilities.CAPTURE,
                HOST, MinecraftContentCapabilities.OBSERVATION).kind());
            assertEquals(RuleSnapshot.SelectionKind.SELECTED, snapshot.select(MinecraftContentCapabilities.RESOLVE,
                HOST, LegacyBlockStateEncoding.SCHEMA).kind());
            assertNotEquals(RuleSnapshot.SelectionKind.SELECTED, snapshot.select(MinecraftContentCapabilities.CAPTURE,
                ContentId.parse("minecraft:stone"), MinecraftContentCapabilities.OBSERVATION).kind());
            assertNotEquals(RuleSnapshot.SelectionKind.SELECTED, snapshot.select(MinecraftContentCapabilities.RESOLVE,
                ContentId.parse("minecraft:stone"), LegacyBlockStateEncoding.SCHEMA).kind());
        }
    }

    @Test public void captureObservesBlockMetadataAndTileEntityOnlyOnce() throws Exception {
        try (HostRegistry host = new HostRegistry()) {
            ContributionRegistry registry = new ContributionRegistry();
            HostContentContributor.register(registry);
            registry.freeze();
            ProbeWorld world = world(host.block);
            BlueprintContent captured = new MinecraftContentRules(registry.snapshot()).capture(world, 0, 64, 0);
            assertEquals(HOST, captured.getState().getType());
            assertArrayEquals(new int[] { 1, 1, 1, 0 }, new int[] {
                world.blockReads, world.metadataReads, world.tileReads, world.airReads });
        }
    }

    private static <T> BoundContribution<T> binding(Capability<T> capability, ContentId content, SchemaRef schema, int version, T value) {
        return new BoundContribution<T>(new ContributionDescriptor<T>(OWNER, capability,
            ContentSelection.indexed(Collections.singletonList(content)), SchemaRange.exactly(schema), 10,
            "configuration=" + version, ContributionDescriptor.ExecutionDomain.OWNER_THREAD), value);
    }
    private static ProbeWorld world(Block block) throws Exception {
        java.lang.reflect.Field field = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        ProbeWorld world = (ProbeWorld) ((sun.misc.Unsafe) field.get(null)).allocateInstance(ProbeWorld.class);
        world.block = block;
        return world;
    }
    private static final class ProbeWorld extends World {
        private Block block;
        private Block alternate;
        private int blockReads, metadataReads, tileReads, airReads;
        ProbeWorld(Block block) { super(null, "content", (WorldProvider) null,
            new WorldSettings(0L, WorldSettings.GameType.CREATIVE, false, false, WorldType.FLAT), (Profiler) null); this.block = block; }
        public boolean isAirBlock(int x,int y,int z) { airReads++; return false; }
        public Block getBlock(int x,int y,int z) { blockReads++; return x == 2 ? alternate : block; }
        public net.minecraft.tileentity.TileEntity getTileEntity(int x,int y,int z) { tileReads++; return null; }
        public int getBlockMetadata(int x,int y,int z) { metadataReads++; return 0; }
        protected IChunkProvider createChunkProvider() { throw new UnsupportedOperationException(); }
        protected int func_152379_p() { return 0; }
        public Entity getEntityByID(int id) { return null; }
    }
    static final class HostRegistry implements AutoCloseable {
        final Block block = new Block(Material.rock) {};
        final Item item = new Item();
        final Block alternate = new Block(Material.rock) {};
        final Object blocks;
        final Object items;
        HostRegistry() throws Exception {
            blocks = fresh(Block.class, 4095, 0, (char)1);
            items = fresh(Item.class, 31999, 4096, (char)2);
            copy(blocks, Block.blockRegistry); copy(items, Item.itemRegistry);
            removeBlocks(); copy(Item.itemRegistry, fresh(Item.class, 31999, 4096, (char)2));
            add(Block.blockRegistry, 1, HOST.toString(), block);
            add(Block.blockRegistry, 2, "content_test:alternate", alternate);
            add(Item.itemRegistry, 4096, "content_test:item", item);
        }
        void removeBlocks() throws Exception { copy(Block.blockRegistry, fresh(Block.class, 4095, 0, (char)1)); }
        public void close() throws Exception { copy(Block.blockRegistry, blocks); copy(Item.itemRegistry, items); }
        static Object fresh(Class<?> type, int max, int min, char kind) throws Exception {
            Constructor<?> c = FMLControlledNamespacedRegistry.class.getDeclaredConstructor(String.class,int.class,int.class,Class.class,char.class);
            c.setAccessible(true); return c.newInstance(null,max,min,type,kind);
        }
        static void copy(Object target,Object source) throws Exception {
            Method m = FMLControlledNamespacedRegistry.class.getDeclaredMethod("set",FMLControlledNamespacedRegistry.class);
            m.setAccessible(true); m.invoke(target,source);
        }
        static void add(Object registry,int id,String name,Object value) throws Exception {
            Method m = FMLControlledNamespacedRegistry.class.getDeclaredMethod("addObjectRaw",int.class,String.class,Object.class);
            m.setAccessible(true); m.invoke(registry,id,name,value);
        }
    }
}
