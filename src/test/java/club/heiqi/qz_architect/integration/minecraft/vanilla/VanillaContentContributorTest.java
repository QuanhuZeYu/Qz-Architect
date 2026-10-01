package club.heiqi.qz_architect.integration.minecraft.vanilla;

import static org.junit.Assert.*;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;
import org.junit.Test;
import cpw.mods.fml.common.registry.FMLControlledNamespacedRegistry;
import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.item.Item;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;
import club.heiqi.qz_architect.blueprint.adapter.BoundContribution;
import club.heiqi.qz_architect.blueprint.adapter.ContributionDescriptor;
import club.heiqi.qz_architect.blueprint.adapter.ContributionRegistry;
import club.heiqi.qz_architect.blueprint.adapter.ContentSelection;
import club.heiqi.qz_architect.blueprint.adapter.ConversionResult;
import club.heiqi.qz_architect.blueprint.adapter.RuleSnapshot;
import club.heiqi.qz_architect.blueprint.adapter.SchemaRange;
import club.heiqi.qz_architect.blueprint.capture.CaptureCell;
import club.heiqi.qz_architect.blueprint.capture.CaptureCompleteness;
import club.heiqi.qz_architect.blueprint.capture.CaptureIgnoreReason;
import club.heiqi.qz_architect.blueprint.capture.LegacyBlockStateEncoding;
import club.heiqi.qz_architect.blueprint.model.Blueprint;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.model.CubicCell;
import club.heiqi.qz_architect.blueprint.model.PaletteIdVolume;
import club.heiqi.qz_architect.blueprint.placement.PlacementSlot;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.EnvironmentManifest;
import club.heiqi.qz_architect.blueprint.model.SourceManifest;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.integration.minecraft.HostContentContributor;
import club.heiqi.qz_architect.integration.minecraft.MaterialPrice;
import club.heiqi.qz_architect.integration.minecraft.MinecraftContentRules;
import club.heiqi.qz_architect.integration.minecraft.MinecraftContentCapabilities;
import club.heiqi.qz_architect.integration.minecraft.MinecraftRegistryView;
import club.heiqi.qz_architect.integration.minecraft.PlacementTargetResolver;
import club.heiqi.qz_architect.integration.minecraft.TrustedComponentServices;
import club.heiqi.qz_architect.integration.minecraft.TransformedPlacementCursor;
import club.heiqi.qz_architect.integration.minecraft.TransformedBlueprintMaterializer;

/** 非空目录穿过真实贡献装配与公共消费端口；夹具对象不冒充实机注册初始化证据。 */
public class VanillaContentContributorTest {
    /** 复用真实原版贡献者；局部宿主对象只留在测试夹具内。 */
    public static MinecraftContentRules fluidRules(Block water) {
        ContributionRegistry registry = new ContributionRegistry();
        Supplier<TrustedComponentServices> services = TrustedComponentServices.register(registry);
        Map<ContentId, Block> blocks = Collections.singletonMap(ContentId.parse("minecraft:water"), water);
        VanillaContentContributor.register(registry, services, (view, trusted) ->
            new VanillaContentCatalog(blocks, view.blocks(), view.items(), trusted));
        HostContentContributor.register(registry, services);
        registry.freeze();
        return new MinecraftContentRules(registry.snapshot());
    }

    private static final ContentId FURNACE = ContentId.parse("minecraft:lit_furnace");
    private static final ContentId WATER = ContentId.parse("minecraft:water");
    @Test public void capturedFurnaceFlowsThroughIdentityRotationPreviewAndSurvivalPrice() throws Exception {
        try (Fixture fixture = new Fixture()) {
            ContributionRegistry registry = fixture.registry();
            registry.freeze();
            MinecraftContentRules rules = new MinecraftContentRules(registry.snapshot());
            ObservedWorld world = world(fixture.blocks.get(FURNACE));
            BlueprintContent captured = rules.capture(world, 11, 12, 13);
            assertArrayEquals(new int[] { 1, 1, 1 }, new int[] { world.blockReads, world.metadataReads, world.tileReads });
            assertEquals(VanillaBlockStateEncoding.SCHEMA, captured.getState().getSchema());
            assertEquals(2, new DirectionalFamily().metadata(captured.getState()));
            world.tile.burn = 0;
            assertEquals(120, rules.components().readFields(captured.getComponent(ComponentData.BLOCK_ENTITY)).getShort("BurnTime"));
            assertFalse(rules.components().readFields(captured.getComponent(ComponentData.BLOCK_ENTITY)).hasKey("x"));
            BlueprintContent identity = rules.transform(captured, OrthogonalTransform.identity()).value();
            assertSame(world.block, rules.resolve(identity).getBlock());
            BlueprintContent rotated = rules.transform(captured, OrthogonalTransform.quarterTurnY()).value();
            assertEquals(5, rules.resolve(rotated).getMetadata());
            assertEquals(120, rules.components().readFields(rotated.getComponent(ComponentData.BLOCK_ENTITY)).getShort("BurnTime"));
            BlueprintHeader header = new BlueprintHeader(ContentId.parse("test:furnace"), "Furnace", 1, 1, 1);
            club.heiqi.qz_architect.blueprint.capture.DenseBlueprintCellSource cells =
                club.heiqi.qz_architect.blueprint.capture.CaptureTestSources.cells(header, (x,y,z) -> captured.getState(),
                    (x,y,z) -> captured.getComponents());
            Blueprint blueprint = Blueprint.builder(header).append(cells.getCell(0)).build();
            assertTrue(new TransformedPlacementCursor(blueprint, OrthogonalTransform.identity(), rules).get(0).isSupported());
            Blueprint preview = TransformedBlueprintMaterializer.materialize(blueprint, OrthogonalTransform.quarterTurnY(), rules);
            assertSame(world.block, rules.resolve(new BlueprintContent(preview.getCell(0).getPaletteState(preview.getCell(0).getPaletteId(0)), preview.getCell(0).getComponents(0))).getBlock());
            BlueprintContent budget = new PlacementTargetResolver(rules).prepareMaterialBudget(rotated).value().getContent();
            assertEquals(0, budget.getComponentCount());
            MaterialPrice price = rules.cost(budget, rules.resolve(budget)).value();
            assertEquals(1, price.items().size());
            assertSame(fixture.item, price.items().get(0).getItem());
            assertEquals(1, price.items().get(0).getCount());
            assertNull(price.items().get(0).getItemTag());
        }
    }
    @Test public void naturalTallgrassVariantsCaptureAndResolveThroughTheRealContributor() throws Exception {
        try (Fixture fixture = new Fixture()) {
            ContentId id = ContentId.parse("minecraft:tallgrass");
            Constructor<net.minecraft.block.BlockTallGrass> constructor =
                net.minecraft.block.BlockTallGrass.class.getDeclaredConstructor();
            constructor.setAccessible(true);
            Block block = constructor.newInstance();
            Item item = new Item();
            fixture.blocks.put(id, block);
            Fixture.add(Block.blockRegistry, 31, id.toString(), block);
            Fixture.add(Item.itemRegistry, 4097, id.toString(), item);
            ContributionRegistry registry = fixture.registry();
            registry.freeze();
            MinecraftContentRules rules = new MinecraftContentRules(registry.snapshot());
            // 实机草地在合法的非零变体上中断整个捕获；不能只检查 metadata=0。
            String[] variants = { "dead_bush", "grass", "fern" };
            for (int metadata : new int[] { 1, 2, 0 }) {
                BlueprintContent captured;
                try {
                    captured = rules.capture(world(block, metadata), 11, 12, 13);
                } catch (java.io.IOException failure) {
                    throw new AssertionError("合法草丛变体必须可捕获: " + metadata, failure);
                }
                assertEquals(BlueprintContent.Kind.CONTENT, captured.kind());
                assertEquals(1, captured.getState().getPropertyCount());
                assertEquals(ContentId.parse("qz_architect:variant"), captured.getState().getPropertyKey(0));
                assertEquals(variants[metadata], captured.getState().getPropertyValue(0).getToken());
                assertFalse("不得回退为不解释的 metadata", MetadataStateFamily.hasMetadata(captured.getState()));
                BlueprintContent rotated = rules.transform(captured, OrthogonalTransform.quarterTurnY()).value();
                assertSame(block, rules.resolve(rotated).getBlock());
                assertEquals("草与蕨不能被规范化成枯灌木", metadata, rules.resolve(rotated).getMetadata());
                MaterialPrice price = rules.cost(rotated, rules.resolve(rotated)).value();
                assertSame(item, price.items().get(0).getItem());
                assertEquals(metadata, price.items().get(0).getDamage());
            }
            BlueprintState oldZero = BlueprintState.content(VanillaBlockStateEncoding.SCHEMA, id,
                new ContentId[0], new club.heiqi.qz_architect.blueprint.model.StateValue[0]);
            assertEquals(0, rules.resolve(new BlueprintContent(oldZero, new ComponentData[0])).getMetadata());
            assertEquals(club.heiqi.qz_architect.blueprint.model.ConversionResult.Kind.UNSUPPORTED,
                BasicStateFamily.ruleFor(id).capture(id, 3).kind());
        }
    }

    @Test public void oldVanillaSchemaNeverFallsBackAndCostCanBeOverriddenAlone() throws Exception {
        try (Fixture fixture = new Fixture()) {
            ContributionRegistry registry = fixture.registry();
            int[] calls = { 0 };
            ContentId plugin = ContentId.parse("test:cost_override");
            registry.register(plugin, MinecraftContentCapabilities.COST, () -> new BoundContribution<>(
                new ContributionDescriptor<>(plugin, MinecraftContentCapabilities.COST, ContentSelection.indexed(Collections.singleton(FURNACE)),
                    SchemaRange.exactly(VanillaBlockStateEncoding.SCHEMA), 10, "cost-only", ContributionDescriptor.ExecutionDomain.OWNER_THREAD),
                (source, resolved) -> { calls[0]++; return ConversionResult.supported(MaterialPrice.of(fixture.item, 0, 3, null)); }));
            registry.freeze();
            MinecraftContentRules rules = new MinecraftContentRules(registry.snapshot());
            BlueprintContent old = new BlueprintContent(LegacyBlockStateEncoding.opaque(FURNACE, 2), new ComponentData[0]);
            ConversionResult<BlueprintContent> rejected = rules.transform(old, OrthogonalTransform.identity());
            assertEquals(ConversionResult.Kind.UNSUPPORTED, rejected.kind());
            assertTrue(rejected.diagnostic().contains("重新捕获"));
            assertNull(rules.resolve(old));
            BlueprintContent content = rules.capture(world(fixture.blocks.get(FURNACE)), 0, 0, 0);
            assertEquals(ConversionResult.Kind.SUPPORTED, rules.transform(content, OrthogonalTransform.identity()).kind());
            assertEquals(3, rules.cost(content, rules.resolve(content)).value().items().get(0).getCount());
            assertEquals(1, calls[0]);
            assertTrue(rules.isContainer(content, rules.resolve(content)));
        }
    }
    @Test public void failedRebindDoesNotPublishPartialTrustedServicesOrReplaceOldSnapshot() throws Exception {
        try (Fixture fixture = new Fixture()) {
            ContributionRegistry registry = fixture.registry();
            registry.freeze();
            RuleSnapshot before = registry.snapshot();
            MinecraftContentRules old = new MinecraftContentRules(before);
            BlueprintContent captured = old.capture(world(fixture.blocks.get(FURNACE)), 0, 0, 0);
            fixture.failBind = true;
            assertThrows(IllegalStateException.class, registry::invalidate);
            assertSame(before, registry.snapshot());
            assertEquals(ConversionResult.Kind.SUPPORTED, old.transform(captured, OrthogonalTransform.identity()).kind());
            fixture.failBind = false;
            registry.invalidate();
            MinecraftContentRules next = new MinecraftContentRules(registry.snapshot());
            assertNotSame(old.components(), next.components());
            assertEquals(ConversionResult.Kind.SUPPORTED, old.transform(captured, OrthogonalTransform.identity()).kind());
            assertEquals(ConversionResult.Kind.SUPPORTED, next.transform(captured, OrthogonalTransform.identity()).kind());
        }
    }
    @Test public void nonSourceFluidIsCapturedAsExplicitIgnoreInsteadOfAirOrBlock() throws Exception {
        try (Fixture fixture = new Fixture()) {
            ContributionRegistry registry = fixture.registry();
            registry.freeze();
            MinecraftContentRules rules = new MinecraftContentRules(registry.snapshot());
            BlueprintContent flowing = rules.capture(world(fixture.blocks.get(WATER), 3), 0, 0, 0);
            assertEquals(BlueprintContent.Kind.UNKNOWN, flowing.kind());
            assertFalse("忽略的流体不是空气", flowing.isEmpty());
            assertEquals(CaptureIgnoreReason.Kind.UNDETERMINED_FLUID, flowing.reason().kind());
            assertEquals(WATER, flowing.reason().originalContent().getState().getType());
            assertEquals(CaptureCompleteness.complete(1L), flowing.completeness());

            BlueprintContent falling = rules.capture(world(fixture.blocks.get(WATER), 8), 0, 0, 0);
            assertEquals(CaptureIgnoreReason.Kind.UNDETERMINED_FLUID, falling.reason().kind());
            assertTrue(falling.reason().cause().contains("下落"));

            BlueprintContent source = rules.capture(world(fixture.blocks.get(WATER), 0), 0, 0, 0);
            assertEquals(BlueprintContent.Kind.CONTENT, source.kind());
            assertEquals(VanillaBlockStateEncoding.SCHEMA, source.getState().getSchema());
            assertEquals(WATER, source.getState().getType());
        }
    }
    @Test public void previewMaterializationPreservesTheCapturedSourceManifest() throws Exception {
        try (Fixture fixture = new Fixture()) {
            ContributionRegistry registry = fixture.registry();
            registry.freeze();
            MinecraftContentRules rules = new MinecraftContentRules(registry.snapshot());
            BlueprintContent captured = rules.capture(world(fixture.blocks.get(FURNACE)), 0, 0, 0);
            SourceManifest source = capturedSource();
            BlueprintHeader header = new BlueprintHeader(FURNACE, "Furnace", 1, 1, 1);
            club.heiqi.qz_architect.blueprint.capture.DenseBlueprintCellSource cells =
                club.heiqi.qz_architect.blueprint.capture.CaptureTestSources.cells(header,
                    (x, y, z) -> captured.getState(), (x, y, z) -> captured.getComponents());
            Blueprint blueprint = Blueprint.builder(header).source(source).append(cells.getCell(0)).build();

            Blueprint materialized = TransformedBlueprintMaterializer.materialize(
                blueprint, OrthogonalTransform.quarterTurnY(), rules);

            assertEquals("变换另存不得把来源代降级为 unknown", source, materialized.getSource());
            assertEquals(41L, materialized.getSource().captureGeneration());
        }
    }

    @Test public void previewMaterializationKeepsIgnoredPositionsAsUnknownInsteadOfAFakeIdentity() throws Exception {
        try (Fixture fixture = new Fixture()) {
            ContributionRegistry registry = fixture.registry();
            registry.freeze();
            MinecraftContentRules rules = new MinecraftContentRules(registry.snapshot());
            BlueprintContent captured = rules.capture(world(fixture.blocks.get(FURNACE)), 0, 0, 0);
            BlueprintHeader header = new BlueprintHeader(ContentId.parse("test:preview_kinds"), "Kinds", 3, 1, 1);
            Blueprint blueprint = Blueprint.builder(header)
                .append(cellWithCaptureKinds(captured.getState(), captured.getComponents())).build();

            Blueprint materialized = TransformedBlueprintMaterializer.materialize(
                blueprint, OrthogonalTransform.identity(), rules);

            // 预览物化曾把不可执行位置落成 qz_architect:transform_unsupported 常量内容：原状态与忽略
            // 原因双失，旋转预览还会把它画成一个「不支持」标记。现在必须按忽略语义保留身份与原因。
            CubicCell cell = materialized.getCell(0);
            CaptureCell ignored = cell.getCaptureCell(1);
            assertTrue("预览物化必须保留忽略记录", ignored != null);
            assertEquals(CaptureCell.Kind.IGNORED, ignored.kind());
            assertEquals(CaptureIgnoreReason.Kind.UNSUPPORTED, ignored.reason().kind());
            assertEquals("忽略位置必须保留原内容身份，不得伪造占位方块", FURNACE,
                cell.getPaletteState(cell.getPaletteId(1)).getType());
        }
    }

    @Test public void ignoredPositionWithoutOriginalContentStillYieldsADiagnostic() throws Exception {
        try (Fixture fixture = new Fixture()) {
            ContributionRegistry registry = fixture.registry();
            registry.freeze();
            MinecraftContentRules rules = new MinecraftContentRules(registry.snapshot());
            BlueprintHeader header = new BlueprintHeader(ContentId.parse("test:unrecoverable_ignore"), "Unrecoverable", 2, 1, 1);
            Blueprint blueprint = Blueprint.builder(header).append(cellWithUnrecoverableIgnore()).build();
            TransformedPlacementCursor cursor =
                new TransformedPlacementCursor(blueprint, OrthogonalTransform.identity(), rules);

            // 读取失败时原内容不可得、调色板只能置空：该位置没有内容身份，取 getType() 会抛
            // IllegalStateException（不是 IOException，会直穿只捕 IOException 的放置/预览/验收入口）。
            PlacementSlot ignored = cursor.get(1);
            assertFalse(ignored.isSupported());
            assertEquals("ignored", ignored.getDiagnostic().getStage());
            assertEquals(club.heiqi.qz_architect.blueprint.placement.PlacementDiagnostic.NO_CONTENT,
                ignored.getDiagnostic().getContentId());
            assertTrue("忽略原因必须传到诊断", ignored.getDiagnostic().getReason().contains("读取"));
        }
    }

    /** localIndex 1：明确忽略但原内容不可得（readFailure 无 originalContent，调色板只能置空）。 */
    private static CubicCell cellWithUnrecoverableIgnore() {
        PaletteIdVolume.Builder ids = new PaletteIdVolume.Builder(CubicCell.VOLUME, 1);
        for (int index = 0; index < CubicCell.VOLUME; index++) {
            ids.append(0);
        }
        return new CubicCell(new BlueprintState[] { BlueprintState.empty() }, ids.freeze(),
            new int[0], new ComponentData[0][],
            new CaptureCell[] { CaptureCell.ignored(1, CaptureIgnoreReason.readFailure("读取该位置失败")) });
    }

    @Test public void ignoredAndUnobservedPositionsNeverBecomeExecutableTargets() throws Exception {
        try (Fixture fixture = new Fixture()) {
            ContributionRegistry registry = fixture.registry();
            registry.freeze();
            MinecraftContentRules rules = new MinecraftContentRules(registry.snapshot());
            BlueprintContent captured = rules.capture(world(fixture.blocks.get(FURNACE)), 0, 0, 0);
            BlueprintHeader header = new BlueprintHeader(ContentId.parse("test:capture_kinds"), "Kinds", 3, 1, 1);
            Blueprint blueprint = Blueprint.builder(header)
                .append(cellWithCaptureKinds(captured.getState(), captured.getComponents())).build();
            TransformedPlacementCursor cursor =
                new TransformedPlacementCursor(blueprint, OrthogonalTransform.identity(), rules);

            PlacementSlot observed0 = cursor.get(0);
            assertTrue("普通观察位置仍照常安装: " + observed0.getDiagnostic(), observed0.isSupported());
            PlacementSlot ignored = cursor.get(1);
            assertFalse("明确忽略的位置不得成为可执行目标", ignored.isSupported());
            assertEquals("ignored", ignored.getDiagnostic().getStage());
            assertTrue("忽略原因必须传到诊断", ignored.getDiagnostic().getReason().contains("流动"));
            assertFalse("明确忽略的位置不是空气，不得参与清理", cursor.isEmpty(1));
            PlacementSlot unobserved = cursor.get(2);
            assertFalse("未观察的位置不得成为可执行目标", unobserved.isSupported());
            assertEquals("unobserved", unobserved.getDiagnostic().getStage());
            assertFalse("未观察的位置不是空气，不得被清理或覆盖", cursor.isEmpty(2));
        }
    }

    /** 一个 cell：x=0 普通观察（带必要组件）、x=1 明确忽略（原始状态仍占调色板）、x=2 未观察（调色板为空）。 */
    private static CubicCell cellWithCaptureKinds(BlueprintState observed, ComponentData[] observedComponents) {
        PaletteIdVolume.Builder ids = new PaletteIdVolume.Builder(CubicCell.VOLUME, 2);
        for (int index = 0; index < CubicCell.VOLUME; index++) {
            ids.append(index == 0 || index == 1 ? 1 : 0);
        }
        BlueprintContent original = new BlueprintContent(observed, new ComponentData[0]);
        return new CubicCell(new BlueprintState[] { BlueprintState.empty(), observed }, ids.freeze(),
            new int[] { 0 }, new ComponentData[][] { observedComponents },
            new CaptureCell[] {
                CaptureCell.ignored(1, CaptureIgnoreReason.undeterminedFluid(original,
                    "流体处于流动状态，只有可证明的源流体才能被捕获")),
                CaptureCell.unobserved(2, "该位置未被观察") });
    }

    private static SourceManifest capturedSource() {
        return new SourceManifest(SourceManifest.CaptureOrigin.CLIENT, EnvironmentManifest.unknown(),
            Collections.<SourceManifest.AdapterUse>emptyList(), 41L);
    }

    @Test public void capturePathRecordsExplicitIgnoreInsteadOfFailingTheCell() throws Exception {
        try (Fixture fixture = new Fixture()) {
            ContributionRegistry registry = fixture.registry();
            registry.freeze();
            MinecraftContentRules rules = new MinecraftContentRules(registry.snapshot());
            ObservedWorld observed = world(fixture.blocks.get(WATER), 3);
            BlueprintHeader header = new BlueprintHeader(ContentId.parse("test:flowing_water_cell"), "Flowing", 1, 1, 1);
            club.heiqi.qz_architect.blueprint.capture.DenseBlueprintCellSource cells =
                new club.heiqi.qz_architect.blueprint.capture.DenseBlueprintCellSource(
                    header, (x, y, z) -> rules.capture(observed, 0, 0, 0), rules.policy());

            club.heiqi.qz_architect.blueprint.model.CubicCell cell = cells.getCell(0);

            club.heiqi.qz_architect.blueprint.capture.CaptureCell ignored = cell.getCaptureCell(0);
            assertTrue("非源液体必须落成显式捕获记录", ignored != null);
            assertEquals(club.heiqi.qz_architect.blueprint.capture.CaptureCell.Kind.IGNORED, ignored.kind());
            assertEquals(CaptureIgnoreReason.Kind.UNDETERMINED_FLUID, ignored.reason().kind());
            assertEquals(WATER, ignored.reason().originalContent().getState().getType());
            assertEquals("明确忽略不得用空气 palette 代替", WATER,
                cell.getPaletteState(cell.getPaletteId(0)).getType());
        }
    }

    @Test public void tileEntityIsCapturedOnlyWhenTheContributorDeclaresOwnership() throws Exception {
        try (Fixture fixture = new Fixture()) {
            ContributionRegistry registry = fixture.registry();
            registry.freeze();
            MinecraftContentRules rules = new MinecraftContentRules(registry.snapshot());
            // 世界里的 TileEntity 存在且带 NBT，但水没有声明组件所有权：不得由任意 NBT 猜测出组件。
            ObservedWorld observed = world(fixture.blocks.get(WATER), 0);

            BlueprintContent source = rules.capture(observed, 0, 0, 0);

            assertEquals(BlueprintContent.Kind.CONTENT, source.kind());
            assertEquals("未声明的 TileEntity 不得被猜测成组件", 0, source.getComponentCount());
        }
    }

    private static ObservedWorld world(Block block) throws Exception {
        return world(block, 2);
    }
    private static ObservedWorld world(Block block, int metadata) throws Exception {
        java.lang.reflect.Field field = sun.misc.Unsafe.class.getDeclaredField("theUnsafe"); field.setAccessible(true);
        ObservedWorld world = (ObservedWorld) ((sun.misc.Unsafe) field.get(null)).allocateInstance(ObservedWorld.class);
        world.block = block; world.tile = new ObservedTile(); world.metadata = metadata; return world;
    }
    private static final class ObservedTile extends TileEntity {
        int burn = 120;
        public void writeToNBT(NBTTagCompound fields) {
            fields.setString("id", "Furnace"); fields.setShort("BurnTime", (short) burn);
            fields.setInteger("x", 11); fields.setInteger("y", 12); fields.setInteger("z", 13);
        }
    }
    private static final class ObservedWorld extends World {
        Block block; ObservedTile tile; int metadata = 2; int blockReads, metadataReads, tileReads;
        ObservedWorld() { super(null, "fixture", (net.minecraft.world.WorldProvider) null, (net.minecraft.world.WorldSettings) null, null); }
        public Block getBlock(int x,int y,int z) { blockReads++; return block; }
        public int getBlockMetadata(int x,int y,int z) { metadataReads++; return metadata; }
        public TileEntity getTileEntity(int x,int y,int z) { tileReads++; return tile; }
        protected net.minecraft.world.chunk.IChunkProvider createChunkProvider() { throw new UnsupportedOperationException(); }
        protected int func_152379_p() { return 0; }
        public net.minecraft.entity.Entity getEntityByID(int id) { return null; }
    }
    private static final class Fixture implements AutoCloseable {
        final Map<ContentId, Block> blocks = new LinkedHashMap<>();
        final Item item = new Item();
        final Object previousBlocks, previousItems;
        boolean failBind;
        Fixture() throws Exception {
            previousBlocks = fresh(Block.class, 4095, 0, (char) 1);
            previousItems = fresh(Item.class, 31999, 4096, (char) 2);
            copy(previousBlocks, Block.blockRegistry); copy(previousItems, Item.itemRegistry);
            copy(Block.blockRegistry, fresh(Block.class, 4095, 0, (char) 1));
            copy(Item.itemRegistry, fresh(Item.class, 31999, 4096, (char) 2));
            try {
                blocks.put(FURNACE, new Block(Material.rock) {});
                add(Block.blockRegistry, 62, FURNACE.toString(), blocks.get(FURNACE));
                blocks.put(WATER, new Block(Material.water) {});
                add(Block.blockRegistry, 64, WATER.toString(), blocks.get(WATER));
                add(Item.itemRegistry, 4096, "minecraft:furnace", item);
            } catch (Exception failure) { close(); throw failure; }
        }
        ContributionRegistry registry() {
            ContributionRegistry registry = new ContributionRegistry();
            Supplier<TrustedComponentServices> services = TrustedComponentServices.register(registry);
            VanillaContentContributor.register(registry, services, (view, trusted) -> {
                if (failBind) throw new IllegalStateException("fixture binding failed");
                return new VanillaContentCatalog(blocks, view.blocks(), view.items(), trusted);
            });
            HostContentContributor.register(registry, services);
            return registry;
        }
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
        public void close() throws Exception { copy(Block.blockRegistry,previousBlocks); copy(Item.itemRegistry,previousItems); }
    }
}
