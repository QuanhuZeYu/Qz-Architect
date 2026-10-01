package club.heiqi.qz_architect.integration.minecraft.vanilla;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.LinkedHashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.junit.Assume;
import org.junit.Test;
import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.init.Blocks;
import net.minecraft.init.Items;
import net.minecraft.item.Item;
import net.minecraft.nbt.NBTTagCompound;
import club.heiqi.qz_architect.blueprint.adapter.ConversionResult;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.integration.minecraft.MinecraftRegistryView;
import club.heiqi.qz_architect.integration.minecraft.MinecraftTileEntityDataAdapter;
import club.heiqi.qz_architect.integration.minecraft.ResolvedBlockState;

/** 非空规则覆盖与真实注册覆盖分开报告；开发命名反射仅用于独立检查生产目录遗漏。 */
public class VanillaCoverageTest {
    @Test public void everyDeclaredIdentityHasCompleteNonemptyCapabilities() throws Exception {
        Map<ContentId, Block> blocks = new LinkedHashMap<>();
        Map<ContentId, Item> items = new LinkedHashMap<>();
        for (Field field : Blocks.class.getFields()) {
            if (!Modifier.isStatic(field.getModifiers()) || !Block.class.isAssignableFrom(field.getType())) continue;
            ContentId id = ContentId.parse("minecraft:" + field.getName());
            blocks.put(id, new Block(Material.rock) {});
            items.put(id, new Item());
        }
        for (Field field : Items.class.getFields()) {
            if (Modifier.isStatic(field.getModifiers()) && Item.class.isAssignableFrom(field.getType())) {
                items.put(ContentId.parse("minecraft:" + field.getName()), new Item());
            }
        }
        assertFalse("原版声明集合不能为空", blocks.isEmpty());
        assertEquals("生产身份表必须覆盖开发环境的全部声明", blocks.keySet(), VanillaIdentities.observe().keySet());
        VanillaContentCatalog catalog = new VanillaContentCatalog(blocks, blocks, items);
        verify(catalog);
    }
    @Test public void actualRegistryCoverageIsExplicitlyUnverifiedWithoutBootstrap() throws Exception {
        Map<ContentId, Block> identities = VanillaIdentities.observe();
        assertFalse("身份声明为空是失败，不是跳过", identities.isEmpty());
        Assume.assumeFalse("未验证：纯JVM未初始化真实原版注册表；非空替身目录仍由独立用例覆盖", identities.containsValue(null));
        VanillaContentCatalog catalog = VanillaContentCatalog.bind(new MinecraftRegistryView(), new MinecraftTileEntityDataAdapter());
        assertEquals(identities.keySet(), new HashSet<>(catalog.ids()));
        verify(catalog);
    }
    private static void verify(VanillaContentCatalog catalog) throws Exception {
        Set<ContentId> seen = new HashSet<>();
        for (ContentId id : catalog.ids()) {
            VanillaContentDefinition definition = catalog.definition(id);
            assertNotNull(id.toString(), definition);
            assertTrue("重复定义: " + id, seen.add(definition.id()));
            assertNotNull(definition.states().relations());
            int expressible = 0, recoverable = 0;
            for (int meta = 0; meta < 16; meta++) {
                club.heiqi.qz_architect.blueprint.model.ConversionResult<BlueprintContent> capturedResult =
                    definition.capture(new ResolvedBlockState(definition.block(), meta), components(id, meta));
                assertTrue(id + ": " + meta + ": " + capturedResult.kind(),
                    capturedResult.kind() == club.heiqi.qz_architect.blueprint.model.ConversionResult.Kind.SUPPORTED
                        || capturedResult.kind() == club.heiqi.qz_architect.blueprint.model.ConversionResult.Kind.UNSUPPORTED);
                if (capturedResult.kind() == club.heiqi.qz_architect.blueprint.model.ConversionResult.Kind.UNSUPPORTED) {
                    assertFalse("拒绝必须说明原因: " + id + ":" + meta, capturedResult.diagnostic().isEmpty());
                    continue;
                }
                BlueprintContent captured = capturedResult.value();
                assertFalse("持久状态不得泄漏 metadata: " + id + ":" + meta,
                    captured.getState().getPropertyCount() == 1
                        && VanillaBlockStateEncoding.METADATA.equals(captured.getState().getPropertyKey(0)));
                ConversionResult<ResolvedBlockState> restored = definition.resolve(captured.getState());
                decided(id, restored);
                if (id.getPath().equals("piston_extension")) {
                    assertEquals(ConversionResult.Kind.UNSUPPORTED, restored.kind());
                    assertTrue(restored.diagnostic().contains("上下文"));
                }
                if (restored.kind() == ConversionResult.Kind.SUPPORTED) {
                    recoverable++;
                    assertSame(definition.block(), restored.value().getBlock());
                    assertEquals(meta, restored.value().getMetadata());
                }
                for (OrthogonalTransform transform : new OrthogonalTransform[] { OrthogonalTransform.identity(),
                    OrthogonalTransform.quarterTurnX(), OrthogonalTransform.quarterTurnY(), OrthogonalTransform.quarterTurnZ(),
                    OrthogonalTransform.mirrorX(), OrthogonalTransform.mirrorY(), OrthogonalTransform.mirrorZ() }) {
                    ConversionResult<BlueprintState> mapped = definition.states().transform(captured.getState(), transform);
                    decided(id, mapped);
                    if (mapped.kind() == ConversionResult.Kind.SUPPORTED) {
                        expressible++;
                        assertEquals(captured.getState(), definition.states().transform(mapped.value(), transform.inverse()).value());
                    }
                }
                ConversionResult<ComponentData[]> componentResult = definition.components().transform(
                    captured, captured.getState(), OrthogonalTransform.identity());
                decided(id, componentResult);
                if (restored.kind() == ConversionResult.Kind.SUPPORTED) {
                    assertEquals("有效持久组件应可恒等恢复: " + id, ConversionResult.Kind.SUPPORTED, componentResult.kind());
                    assertEquals(captured.getComponentCount(), componentResult.value().length);
                }
                if (restored.kind() == ConversionResult.Kind.SUPPORTED) {
                    ConversionResult<?> price = definition.cost().cost(captured, restored.value());
                    decided(id, price);
                    // 无普通物品的身份是显式材料边界；其余有效夹具不能以任意拒绝掩盖缺实现。
                    String name = id.getPath();
                    boolean fluid = name.equals("water") || name.equals("lava")
                        || name.equals("flowing_water") || name.equals("flowing_lava");
                    boolean noItem = name.equals("air") || name.equals("fire")
                        || name.equals("portal") || name.equals("end_portal");
                    if (fluid) {
                        // 原版水/岩浆（含未规范化的 flowing_* 0 级源）只有可证明的源（低 3 位 0 且无下落位）按流体单位供料；
                        // 其余 metadata 必须显式拒绝并说明非源原因，绝不静默 SUPPORTED。
                        if (meta == 0) {
                            assertEquals("源流体必须按单位供料: " + id + ":" + meta,
                                ConversionResult.Kind.SUPPORTED, price.kind());
                        } else {
                            assertEquals("非源流体必须显式拒绝: " + id + ":" + meta,
                                ConversionResult.Kind.UNSUPPORTED, price.kind());
                            assertTrue("非源流体拒绝必须说明原因: " + id + ":" + meta,
                                price.diagnostic().contains("非源原版流体"));
                        }
                    } else {
                        assertEquals("材料结论: " + id + ":" + meta,
                            noItem ? ConversionResult.Kind.UNSUPPORTED : ConversionResult.Kind.SUPPORTED, price.kind());
                        if (noItem) assertTrue(price.diagnostic().contains("没有普通安装物品"));
                    }
                    definition.classify().isContainer(captured, restored.value());
                }
            }
            assertTrue("身份缺少任何可表达姿态: " + id, expressible > 0);
            if (!id.getPath().equals("piston_extension")) {
                assertTrue("身份不能用全部不可恢复掩盖缺实现: " + id, recoverable > 0);
            }
        }
        assertFalse("覆盖不得空循环", seen.isEmpty());
        System.out.println("覆盖身份=" + seen.size() + "，逐身份 metadata 输入=" + seen.size() * 16);
    }
    private static ComponentData[] components(ContentId id, int meta) throws Exception {
        String entity = VanillaTileEntityRules.entityIdFor(id);
        if (entity == null) return new ComponentData[0];
        NBTTagCompound fields = VanillaTileEntityRulesTest.tag(entity);
        if (entity.equals("Skull")) { fields.setByte("SkullType", (byte)0); fields.setByte("Rot", (byte)0); }
        if (entity.equals("FlowerPot")) { fields.setInteger("Item", 0); fields.setInteger("Data", 0); }
        if (entity.equals("Piston")) {
            fields.setInteger("blockId", 1); fields.setInteger("blockData", meta); fields.setInteger("facing", 5);
            fields.setFloat("progress", 0.5F); fields.setBoolean("extending", true);
        }
        return VanillaTileEntityRulesTest.content(id.getPath(), meta, fields).getComponents();
    }
    private static void decided(ContentId id, ConversionResult<?> result) {
        assertTrue(id + ": " + result.kind(), result.kind() == ConversionResult.Kind.SUPPORTED || result.kind() == ConversionResult.Kind.UNSUPPORTED);
        if (result.kind() == ConversionResult.Kind.UNSUPPORTED) assertFalse("拒绝必须说明原因: " + id, result.diagnostic().isEmpty());
    }
}
