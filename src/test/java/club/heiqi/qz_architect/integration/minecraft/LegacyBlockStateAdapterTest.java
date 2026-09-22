package club.heiqi.qz_architect.integration.minecraft;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.capture.DenseBlueprintCellSource;
import club.heiqi.qz_architect.blueprint.capture.LegacyBlockStateEncoding;
import club.heiqi.qz_architect.blueprint.model.Blueprint;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.SchemaRef;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import net.minecraft.block.Block;
import net.minecraft.block.material.Material;

/**
 * 非注册表方块的目录分类与透传语义。
 *
 * <p>其余用例（原版方块的语义变换、复合配对、resolve 元数据往返、TileEntity NBT 旋转等）都要求
 * 原版方块注册表已初始化：纯 JUnit JVM 里 {@code Block.blockRegistry} 可访问但为空（方块注册要经
 * FML {@code GameData}，而测试 JVM 没有 LaunchClassLoader），这些用例已删除；相关行为当前只能由
 * 实机或带注册表的构建验证，见 {@link LegacyBlockStateAdapter} 与 {@link VanillaBlockCatalog} 类注释。
 */
public class LegacyBlockStateAdapterTest {

    @Test
    public void unknownSchemasRemainUnsupportedThroughPlacementAndPreview() throws Exception {
        BlueprintState legacy = LegacyBlockStateEncoding.opaque(ContentId.parse("minecraft:stone"), 0);
        LegacyBlockStateAdapter adapter = new LegacyBlockStateAdapter();
        // 内容 ID 和属性完全相同也不得把未知格式或未知版本解释成旧宿主状态。
        for (SchemaRef schema : new SchemaRef[] {
            new SchemaRef(ContentId.parse("test:foreign_state"), 0),
            new SchemaRef(LegacyBlockStateEncoding.SCHEMA.getFormatId(), 1) }) {
            BlueprintState state = BlueprintState.content(schema, legacy.getType(),
                legacy.getPropertyKeys(), legacy.getPropertyValues());
            assertNull(adapter.resolve(state));
            assertNull(adapter.compositePartnerOffset(state));
            assertNull(adapter.finiteGroupPartnerOffset(state));
            assertFalse(adapter.isCanonicalGroupAnchor(state));
            assertFalse(adapter.isCompatibleCompositePair(state, legacy));
            assertFalse(adapter.isCompatibleCompositePair(legacy, state));
            BlueprintHeader header = new BlueprintHeader(ContentId.parse("test:unknown"), "Unknown", 1, 1, 1);
            DenseBlueprintCellSource cells = new DenseBlueprintCellSource(header, (x, y, z) -> state,
                (x, y, z) -> new club.heiqi.qz_architect.blueprint.model.ComponentData[0]);
            Blueprint blueprint = Blueprint.builder(header).append(cells.getCell(0)).build();
            assertFalse(new TransformedPlacementCursor(blueprint, OrthogonalTransform.identity(), adapter)
                .get(0).isSupported());
            Blueprint preview = TransformedBlueprintMaterializer.materialize(blueprint,
                OrthogonalTransform.identity(), adapter);
            BlueprintState diagnostic = preview.getCell(0).getPaletteState(1);
            assertFalse(diagnostic.isEmpty());
            assertEquals(ContentId.parse("qz_architect:transform_unsupported"), diagnostic.getType());
        }
    }

    @Test
    public void unknownComponentsCannotDisappearAndSchemaCannotBypassNbtGate() throws Exception {
        BlueprintState state = LegacyBlockStateEncoding.opaque(ContentId.parse("test:block"), 0);
        LegacyBlockStateAdapter adapter = new LegacyBlockStateAdapter();
        ComponentData unknown = new ComponentData(ContentId.parse("test:unknown"),
            ComponentData.MINECRAFT_1_7_10_NBT, null, new byte[] { 1 });
        ComponentData foreignNbt = new ComponentData(ComponentData.BLOCK_ENTITY,
            new SchemaRef(ContentId.parse("test:foreign_nbt"), 0), null, new byte[] { 1 });
        for (ComponentData component : new ComponentData[] { unknown, foreignNbt }) {
            assertFalse(adapter.transform(new BlueprintContent(state, new ComponentData[] { component }),
                OrthogonalTransform.identity()).isSupported());
            org.junit.Assert.assertThrows(java.io.IOException.class,
                () -> new MinecraftTileEntityDataAdapter().validate(component));
        }
        ComponentData malformed = new ComponentData(ComponentData.BLOCK_ENTITY,
            ComponentData.MINECRAFT_1_7_10_NBT, null, new byte[] { 1 });
        org.junit.Assert.assertThrows(java.io.IOException.class,
            () -> adapter.transform(new BlueprintContent(state, new ComponentData[] { malformed }),
                OrthogonalTransform.identity()));
    }

    @Test
    public void exactCatalogDoesNotTreatArbitraryBlocksAsVanillaSubtypes() {
        Block unregisteredModBlock = new Block(Material.rock) {};
        assertEquals(VanillaBlockCatalog.Kind.MOD_PASSTHROUGH,
            VanillaBlockCatalog.kindOf(unregisteredModBlock));
        assertTrue(VanillaBlockCatalog.canPassOpaque(unregisteredModBlock, 15));
    }
}
