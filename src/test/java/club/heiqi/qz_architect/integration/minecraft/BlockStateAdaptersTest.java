package club.heiqi.qz_architect.integration.minecraft;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.Collections;

import org.junit.FixMethodOrder;
import org.junit.Test;
import org.junit.runners.MethodSorters;

import club.heiqi.qz_architect.blueprint.capture.LegacyBlockStateEncoding;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.StateValue;
import club.heiqi.qz_architect.blueprint.model.SchemaRef;
import club.heiqi.qz_architect.integration.minecraft.state.BlockStateAdapter;
import club.heiqi.qz_architect.integration.minecraft.state.BlockStateAdapters;

/**
 * 状态适配扩展点的接线契约。
 *
 * <p>纯 JVM 里方块注册表为空，因此本用例只走"注册与查询"这条不依赖注册表的路径。
 * 它要防住的回归是——<b>插件接管某个 ID 之后，其余方块必须仍然回落到原版语义</b>：
 * 若没有这条防线，一个只关心自己那几个 ID 的插件会把所有别的方块变成"不可放置"。</p>
 *
 * <p>{@link BlockStateAdapters} 是进程级单例且注册窗口一旦冻结不可重开，故用
 * {@link FixMethodOrder} 固定顺序：注册类用例在前，冻结用例（{@code z} 前缀）在最后。</p>
 */
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
public class BlockStateAdaptersTest {

    private static BlueprintState state(String type) {
        return BlueprintState.content(
            LegacyBlockStateEncoding.SCHEMA,
            ContentId.parse(type),
            new ContentId[0],
            new StateValue[0]);
    }

    @Test
    public void aPluginTakesOverItsOwnIdsAndLeavesOthersUntouched() throws Exception {
        long revision = BlockStateAdapters.revision();
        BlockStateAdapters.register(
            Collections.singletonList("test:claimed"),
            new NamedAdapter("test:plugin", false));

        assertTrue(BlockStateAdapters.revision() > revision);
        assertNull("无语义签名的已注册贡献不能伪造跨重启命中", BlockStateAdapters.semanticFingerprint());
        revision = BlockStateAdapters.revision();
        BlockStateAdapters.invalidate();
        assertTrue(BlockStateAdapters.revision() > revision);
        BlockStateAdapter.Result claimed = BlockStateAdapters.resolve(state("test:claimed"));
        assertFalse("插件明确不支持时不得回落原版语义", claimed.isSupported());
        assertTrue("诊断快照必须能看见这个贡献者（含优先级）：" + BlockStateAdapters.describe(),
            BlockStateAdapters.describe().contains("test:claimed -> test:plugin (priority 0)"));
    }

    @Test
    public void bUnregisteredContentIdsAreLeftToTheVanillaFallback() throws Exception {
        assertNull("无人接管时必须返回 null，让原版兜底接管",
            BlockStateAdapters.resolveIfRegistered(state("test:unknown")));
    }

    @Test
    public void cDuplicateRegistrationOnTheSameIdFailsFast() {
        BlockStateAdapters.register(Collections.singletonList("test:dup"), new NamedAdapter("test:first", false));

        IllegalStateException failure = assertThrows(IllegalStateException.class,
            () -> BlockStateAdapters.register(
                Collections.singletonList("test:dup"), new NamedAdapter("test:second", false)));

        assertTrue("报错要点出冲突双方：" + failure.getMessage(),
            failure.getMessage().contains("test:first") && failure.getMessage().contains("test:second"));
    }

    @Test
    public void dResolveRejectsEmptyStatesInsteadOfGuessing() {
        assertThrows(IllegalArgumentException.class, () -> BlockStateAdapters.resolve(BlueprintState.empty()));
        assertThrows(IllegalArgumentException.class, () -> BlockStateAdapters.resolve(null));
    }

    @Test
    public void eClaimedContentRequiresExplicitSchemaSupportBeforeResolve() throws Exception {
        SchemaRef custom = new SchemaRef(ContentId.parse("test:plugin_format"), 3);
        net.minecraft.block.Block block = new net.minecraft.block.Block(net.minecraft.block.material.Material.rock) {};
        int[] calls = { 0 };
        BlockStateAdapters.register(Collections.singletonList("test:schema_claimed"), new BlockStateAdapter() {
            @Override
            public boolean supportsSchema(SchemaRef schema) {
                return custom.equals(schema);
            }

            @Override
            public Result resolve(BlueprintState state) {
                calls[0]++;
                return Result.supported(block, 7);
            }

            @Override
            public String id() {
                return "test:schema_plugin";
            }
        });
        LegacyBlockStateAdapter host = new LegacyBlockStateAdapter();
        BlueprintState legacy = LegacyBlockStateEncoding.opaque(ContentId.parse("test:schema_claimed"), 0);
        // 已有贡献者但格式不支持，不能调用其解析器，也不能回落到旧宿主。
        assertFalse(BlockStateAdapters.resolveIfRegistered(legacy).isSupported());
        assertNull(host.resolve(legacy));
        assertEquals(0, calls[0]);
        BlueprintState owned = BlueprintState.content(custom, legacy.getType(),
            legacy.getPropertyKeys(), legacy.getPropertyValues());
        LegacyBlockStateAdapter.ResolvedState resolved = host.resolve(owned);
        assertSame(block, resolved.getBlock());
        assertEquals(7, resolved.getMetadata());
        assertEquals(1, calls[0]);
        BlueprintState future = BlueprintState.content(new SchemaRef(custom.getFormatId(), 4),
            owned.getType(), owned.getPropertyKeys(), owned.getPropertyValues());
        assertNull(host.resolve(future));
        assertEquals(1, calls[0]);
    }

    /** 冻结必须关闭注册窗口；放在最后执行（{@code z} 前缀 + 名字序）。 */
    @Test
    public void zFreezeClosesTheRegistrationWindow() {
        assertFalse(BlockStateAdapters.isFrozen());
        BlockStateAdapters.freeze();
        BlockStateAdapters.freeze();

        assertTrue(BlockStateAdapters.isFrozen());
        assertThrows(IllegalStateException.class,
            () -> BlockStateAdapters.register(Collections.singletonList("test:late"), new NamedAdapter("test:late", false)));
        assertThrows(IllegalStateException.class,
            () -> BlockStateAdapters.registerFallback(new NamedAdapter("test:fallback", false)));
    }

    private static final class NamedAdapter implements BlockStateAdapter {

        @Override
        public boolean supportsSchema(SchemaRef schema) {
            return LegacyBlockStateEncoding.SCHEMA.equals(schema);
        }

        private final String name;
        private final boolean supported;

        private NamedAdapter(String name, boolean supported) {
            this.name = name;
            this.supported = supported;
        }

        @Override
        public BlockStateAdapter.Result resolve(BlueprintState state) {
            return supported
                ? BlockStateAdapter.Result.supported(net.minecraft.init.Blocks.stone, 0)
                : BlockStateAdapter.Result.unsupported();
        }

        @Override
        public String id() {
            return name;
        }

        @Override
        public String toString() {
            return name;
        }
    }
}
