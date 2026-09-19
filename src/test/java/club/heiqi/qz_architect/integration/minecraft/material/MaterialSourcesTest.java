package club.heiqi.qz_architect.integration.minecraft.material;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.projection.MaterialBuffer;
import club.heiqi.qz_architect.blueprint.projection.MaterialKey;
import club.heiqi.qz_architect.integration.minecraft.MaterialIdentities;
import club.heiqi.qz_architect.integration.minecraft.MaterialRequirements;
import club.heiqi.qz_architect.integration.minecraft.PlacementModeAdapter;
import club.heiqi.qz_architect.integration.minecraft.RequiredItemStack;
import net.minecraft.item.Item;

/**
 * 材料来源扩展点的查询语义（{@link MaterialSources}）——蓝图 §3 第 7 项的定点验收：
 * <b>注册一个自定义来源即可让填充从别处取料</b>。
 *
 * <p><b>测试之间的隔离</b>：注册表是进程级的，且 {@link MaterialSources#freeze()} 之后不能再注册。
 * 因此这里的每条来源都只在"自己的触发物品出现在需求里"时才接管，与本次填充无关时返回 null ——
 * 同进程内的其它用例因此互不干扰。</p>
 *
 * <p>冻结窗口本身是 {@code AdapterRegistry} 的既有能力（由其它扩展点的用例覆盖），本类不重复测。</p>
 */
public class MaterialSourcesTest {

    private static final Item ITEM_A = new Item().setUnlocalizedName("test:source-a");
    private static final Item ITEM_B = new Item().setUnlocalizedName("test:source-b");
    /** 没有任何来源认领它：用来验证"无人接管即返回 null"。 */
    private static final Item ITEM_C = new Item().setUnlocalizedName("test:source-c");
    /** 与撤销用例配对，避免与其它用例的来源互相抢占。 */
    private static final Item ITEM_D = new Item().setUnlocalizedName("test:source-d");
    /** 与顺序用例配对：两条来源认领同一个触发物品，用来验证"注册顺序即优先级"。 */
    private static final Item ITEM_E = new Item().setUnlocalizedName("test:source-e");

    /** 注册一条来源后，它就该接管相应需求的填充。 */
    @Test
    public void aRegisteredSourceProvidesTheMaterials() {
        TriggeredSource source = new TriggeredSource("source-a", ITEM_A);
        MaterialSources.register(source);
        MaterialBuffer buffer = new MaterialBuffer();

        PlacementModeAdapter.Escrow provided = MaterialSources.provide(
            null, requirements(ITEM_A, 3), buffer);

        assertNotNull("接管的来源必须给出凭据", provided);
        assertEquals("来源必须被问过一次", 1, source.calls);
        assertTrue("凭据必须是充足的", provided.getVerdict().isSufficient());
        assertEquals("材料必须真的进了容器",
            8L, buffer.amountOf(MaterialIdentities.keyOf(RequiredItemStack.of(ITEM_A, 0, null))));
    }

    /** 与本次填充无关的来源返回 null（不接管），查询继续往下问。 */
    @Test
    public void sourcesThatDoNotTakeOverAreSkipped() {
        TriggeredSource other = new TriggeredSource("source-b-unrelated", ITEM_B);
        MaterialSources.register(other);
        MaterialBuffer buffer = new MaterialBuffer();

        assertNull("没有来源接管时必须返回 null（调用方回落默认物品栏语义）",
            MaterialSources.provide(null, requirements(ITEM_C, 1), buffer));
        assertEquals("不该被无关来源碰到", 0, other.calls);
        assertTrue("不接管时容器必须保持原样", buffer.isEmpty());
    }

    /** 用户点名的定点验收：换一条来源，材料就从别处来——链路无需改动。 */
    @Test
    public void registeringAnotherSourceMovesWhereTheMaterialsComeFrom() {
        TriggeredSource source = new TriggeredSource("source-b", ITEM_B);
        MaterialSources.register(source);
        MaterialBuffer buffer = new MaterialBuffer();

        PlacementModeAdapter.Escrow provided = MaterialSources.provide(
            null, requirements(ITEM_B, 5), buffer);

        assertNotNull(provided);
        assertEquals(1, source.calls);
        assertEquals("由这条来源补齐的量必须落到容器里",
            8L, buffer.amountOf(MaterialIdentities.keyOf(RequiredItemStack.of(ITEM_B, 0, null))));
    }

    /** 撤销凭据必须能把来源刚补的部分撤回（容器的落盘失败要能整份退回）。 */
    @Test
    public void theCredentialCanBeUndone() {
        TriggeredSource source = new TriggeredSource("source-undo", ITEM_D);
        MaterialSources.register(source);
        MaterialBuffer buffer = new MaterialBuffer();

        MaterialKey key = MaterialIdentities.keyOf(RequiredItemStack.of(ITEM_D, 0, null));
        PlacementModeAdapter.Escrow provided = MaterialSources.provide(
            null, requirements(ITEM_D, 2), buffer);
        assertNotNull(provided);
        assertEquals(8L, buffer.amountOf(key));

        provided.undo();

        assertEquals("撤销后容器必须回到调用前", 0L, buffer.amountOf(key));
    }

    /**
     * <b>注册顺序就是优先级</b>：两条来源都认领同一份需求时，先注册的那条胜出并短路。
     *
     * <p>第 58 路变异 M24 实测：把"第一条接管者胜出"改成"最后一条胜出"后全仓用例全绿——
     * 这个顺序是扩展点语义的一部分（插件作者靠它决定谁先被问、谁兜底），必须钉住。</p>
     */
    @Test
    public void theFirstRegisteredSourceWins() {
        TriggeredSource first = new TriggeredSource("source-order-first", ITEM_E);
        TriggeredSource second = new TriggeredSource("source-order-second", ITEM_E);
        MaterialSources.register(first);
        MaterialSources.register(second);
        MaterialBuffer buffer = new MaterialBuffer();

        PlacementModeAdapter.Escrow provided = MaterialSources.provide(
            null, requirements(ITEM_E, 2), buffer);

        assertNotNull("接管的来源必须给出凭据", provided);
        assertEquals("先注册的来源必须被问到", 1, first.calls);
        assertEquals("后注册的来源不该被问到：第一条接管即短路", 0, second.calls);
    }

    /** 诊断快照必须列出已注册的来源（插件作者据此确认"注册上了没有"）。 */
    @Test
    public void describeListsRegisteredSources() {
        TriggeredSource source = new TriggeredSource("source-described", ITEM_B);
        MaterialSources.register(source);

        assertTrue("诊断快照必须包含刚注册的来源",
            MaterialSources.describe().values().toString().contains("source-described"));
    }

    private static MaterialRequirements requirements(Item item, int count) {
        MaterialRequirements required = new MaterialRequirements();
        for (int index = 0; index < count; index++) {
            required.add(RequiredItemStack.of(item, 0, null));
        }
        return required;
    }

    /**
     * 只在自己的触发物品出现在需求里时才接管的来源。
     *
     * <p>接管时会"凭空"补 8 个进容器——真实来源（箱子 / ME 网络）会从自己的库存里取，
     * 但那是它自己的事；本类要钉的是<b>查询链路</b>：谁被问、谁接管、凭据能不能撤销。</p>
     */
    private static final class TriggeredSource implements MaterialSourceAdapter {

        private final String id;
        private final Item trigger;
        private int calls;

        private TriggeredSource(String id, Item trigger) {
            this.id = id;
            this.trigger = trigger;
        }

        @Override
        public String id() {
            return id;
        }

        @Override
        public PlacementModeAdapter.Escrow provide(
            net.minecraft.entity.player.EntityPlayerMP player,
            MaterialRequirements required,
            MaterialBuffer buffer) {
            boolean triggered = false;
            for (MaterialRequirements.Entry entry : required.entries()) {
                if (entry.getRequirement().getItem() == trigger) {
                    triggered = true;
                    break;
                }
            }
            if (!triggered) {
                return null;
            }
            calls++;
            final MaterialKey key = MaterialIdentities.keyOf(RequiredItemStack.of(trigger, 0, null));
            buffer.deposit(key, 8L);
            return new PlacementModeAdapter.Escrow(
                PlacementModeAdapter.InventoryVerdict.sufficient(),
                new Runnable() {

                    @Override
                    public void run() {
                        buffer.withdraw(key, 8L);
                    }
                });
        }

        @Override
        public String toString() {
            return id;
        }
    }
}
