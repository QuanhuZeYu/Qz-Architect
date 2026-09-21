package club.heiqi.qz_architect.integration.minecraft.material;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;

import org.junit.FixMethodOrder;
import org.junit.Test;
import org.junit.runners.MethodSorters;

import net.minecraft.item.Item;

/**
 * 材料成本扩展点的契约：按注册名命中、优先级接管、同优先级 fail-fast、冻结窗口、诊断快照。
 *
 * <p>本类是进程级单例且冻结后不可重开，故用 {@link FixMethodOrder} 固定顺序（冻结类用例以 z 前缀压到最后）。</p>
 */
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
public class MaterialCostAdaptersTest {

    private static final Item SAMPLE_ITEM = new Item().setUnlocalizedName("test:material");

    @Test
    public void aCostResultCarriesItemAndDamageOrIsExplicitlyFree() {
        MaterialCostAdapter.Result priced = MaterialCostAdapter.Result.of(SAMPLE_ITEM, 3);
        assertFalse(priced.isFree());
        assertEquals(SAMPLE_ITEM, priced.getItem());
        assertEquals(3, priced.getDamage());

        MaterialCostAdapter.Result free = MaterialCostAdapter.Result.free();
        assertTrue(free.isFree());
        assertThrows("免费结果没有物品可读", IllegalStateException.class, free::getItem);
        assertThrows("免费结果没有损害值可读", IllegalStateException.class, free::getDamage);
        assertThrows("计价结果必须给物品（免费请用 free()）",
            IllegalArgumentException.class, () -> MaterialCostAdapter.Result.of(null, 0));
        assertThrows(IllegalArgumentException.class, () -> MaterialCostAdapter.Result.of(SAMPLE_ITEM, -1));
    }

    @Test
    public void bRegisteredBlockNamesHitAndUnregisteredOnesFallThroughToNull() {
        long revision = MaterialCostAdapters.revision();
        MaterialCostAdapters.register(
            Collections.singletonList("test:cheap_machine"),
            new NamedCost("test:cost-plugin", MaterialCostAdapter.Result.of(SAMPLE_ITEM, 0)));

        assertTrue(MaterialCostAdapters.revision() > revision);
        assertNull("无签名计价插件必须放弃跨会话缓存命中", MaterialCostAdapters.semanticFingerprint());
        revision = MaterialCostAdapters.revision();
        MaterialCostAdapters.invalidate();
        assertTrue(MaterialCostAdapters.revision() > revision);
        MaterialCostAdapter hit = MaterialCostAdapters.lookup("test:cheap_machine");
        assertEquals("test:cost-plugin", hit.id());
        assertNull("无人接管的方块必须返回 null，由调用方回落原版计价",
            MaterialCostAdapters.lookup("test:no_such_plugin"));
        assertNull(MaterialCostAdapters.lookup(null));
    }

    @Test
    public void cHigherPriorityOverridesTheSameBlockName() {
        MaterialCostAdapters.register(
            Collections.singletonList("test:vanilla_ish"), new NamedCost("test:builtin", MaterialCostAdapter.Result.free()));
        MaterialCostAdapters.register(
            Collections.singletonList("test:vanilla_ish"),
            new NamedCost("test:override", MaterialCostAdapter.Result.of(SAMPLE_ITEM, 1)),
            100);

        assertEquals("高优先级必须接管", "test:override", MaterialCostAdapters.lookup("test:vanilla_ish").id());
        assertTrue("诊断快照要同时看见被覆盖者与接管者：" + MaterialCostAdapters.describe(),
            MaterialCostAdapters.describe().get("test:vanilla_ish").contains("test:builtin"));
    }

    @Test
    public void dSamePriorityOnTheSameBlockFailsFast() {
        MaterialCostAdapters.register(
            Collections.singletonList("test:dup_cost"), new NamedCost("test:first", MaterialCostAdapter.Result.free()), 5);

        assertThrows(IllegalStateException.class, () -> MaterialCostAdapters.register(
            Collections.singletonList("test:dup_cost"), new NamedCost("test:second", MaterialCostAdapter.Result.free()), 5));
    }

    @Test
    public void eFallbackIsUsedWhenNoNameMatches() {
        MaterialCostAdapters.registerFallback(new NamedCost("test:fallback", MaterialCostAdapter.Result.free()));

        assertEquals("未命中索引时回落兜底", "test:fallback",
            MaterialCostAdapters.lookup("test:totally_unregistered").id());
    }

    @Test
    public void fRegisterRejectsEmptyInputs() {
        assertThrows(IllegalArgumentException.class,
            () -> MaterialCostAdapters.register(Collections.<String>emptyList(), new NamedCost("x", MaterialCostAdapter.Result.free())));
        assertThrows(IllegalArgumentException.class,
            () -> MaterialCostAdapters.register(Arrays.asList("test:a", null), new NamedCost("x", MaterialCostAdapter.Result.free())));
        assertThrows(IllegalArgumentException.class,
            () -> MaterialCostAdapters.register(Collections.singletonList("test:a"), null));
    }

    /** 冻结必须关闭注册窗口；放在最后执行（z 前缀 + 名字序）。 */
    @Test
    public void zFreezeClosesTheRegistrationWindow() {
        assertFalse(MaterialCostAdapters.isFrozen());
        MaterialCostAdapters.freeze();
        MaterialCostAdapters.freeze();

        assertTrue(MaterialCostAdapters.isFrozen());
        assertThrows(IllegalStateException.class, () -> MaterialCostAdapters.register(
            Collections.singletonList("test:late"), new NamedCost("late", MaterialCostAdapter.Result.free())));
    }

    private static final class NamedCost implements MaterialCostAdapter {

        private final String name;
        private final Result result;

        private NamedCost(String name, Result result) {
            this.name = name;
            this.result = result;
        }

        @Override
        public Result resolve(club.heiqi.qz_architect.integration.minecraft.LegacyBlockStateAdapter.ResolvedState state)
            throws IOException {
            return result;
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
