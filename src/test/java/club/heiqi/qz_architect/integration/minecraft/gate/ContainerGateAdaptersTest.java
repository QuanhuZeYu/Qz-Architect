package club.heiqi.qz_architect.integration.minecraft.gate;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.FixMethodOrder;
import org.junit.Test;
import org.junit.runners.MethodSorters;

import club.heiqi.qz_architect.integration.minecraft.CreativeModeAdapter;
import club.heiqi.qz_architect.integration.minecraft.SurvivalModeAdapter;
import net.minecraft.block.Block;
import net.minecraft.block.material.Material;

/**
 * 容器门控扩展点的契约：<b>并集语义</b>（任一贡献者认为是容器即受门控）+ <b>接线</b>
 * （模式适配器确实问扩展点、且把 metadata 传下来）。
 *
 * <p>它与其它四个扩展点<b>刻意不同</b>——那四个是"同一 ID 上优先级最高者说了算"，
 * 这里是"问遍所有贡献者、任一为真即真"。本用例把这个差别固定下来，免得后来者按其它扩展点的直觉
 * 改成"取一个胜者"。</p>
 *
 * <p><b>为什么"接线"也要测</b>：独立审查的变异实测表明，把 {@code SurvivalModeAdapter} 或
 * {@code PlacementItemCostResolver} 里的调用点改回直接问原版清单类，<b>当时全量用例依然全绿</b>
 * ——也就是说"门控被整个摘掉"当时没有任何防线。裸机 {@code Block} 实例在纯 JVM 里可构造
 * （本类既有的 {@code new Block(Material.rock) {}}），因此调用点级用例在这里是可达的。</p>
 *
 * <p>进程级单例且冻结不可重开，故用 {@link FixMethodOrder} 把冻结用例压到最后。</p>
 */
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
public class ContainerGateAdaptersTest {

    private static final Block PLAIN = new Block(Material.rock) {};
    private static final Block MODDED_CHEST = new Block(Material.wood) {};
    private static final Block MODDED_MACHINE = new Block(Material.iron) {};
    /** 该机器方块<b>只有这一个 metadata</b> 带物品栏（模组里很常见）。 */
    private static final int MACHINE_CONTAINER_METADATA = 3;

    @Test
    public void aNullBlockIsNeverAContainer() {
        assertFalse("没有方块就没有容器", ContainerGateAdapters.isContainer(null, 0));
    }

    @Test
    public void bSecondContributorWidensTheGateInsteadOfBeingIgnored() {
        ContainerGateAdapters.register(new FixedGate("test:modded_chests", MODDED_CHEST));

        assertTrue("第二贡献者声明为容器的方块必须受门控（并集，不是取胜者）",
            ContainerGateAdapters.isContainer(MODDED_CHEST, 0));
        assertFalse("未被任何贡献者声明的方块仍不是容器", ContainerGateAdapters.isContainer(PLAIN, 0));
    }

    /**
     * 回归防线：<b>并集语义</b>。
     *
     * <p>若有人按其它扩展点的直觉把这里改成"取优先级最高者"，本用例会失败——那时第一个贡献者
     * 声明的容器会被第二个（只声明别的方块）的贡献者"盖掉"，表现为<b>容器门控时好时坏</b>。</p>
     */
    @Test
    public void cOneContributorClaimingIsEnoughEvenWithSeveralRegistered() {
        ContainerGateAdapters.register(new FixedGate("test:plain_gate", PLAIN));

        assertTrue("先注册的贡献者仍然有效（不能被后注册的盖掉）",
            ContainerGateAdapters.isContainer(MODDED_CHEST, 0));
        assertTrue("后注册的贡献者同样有效", ContainerGateAdapters.isContainer(PLAIN, 0));
        assertEquals("诊断快照应列出全部贡献者", 2, ContainerGateAdapters.describe().size());
    }

    @Test
    public void dDuplicateInstanceAndNullAreRejected() {
        FixedGate gate = new FixedGate("test:dup_gate", PLAIN);
        ContainerGateAdapters.register(gate);

        assertThrows(IllegalStateException.class, () -> ContainerGateAdapters.register(gate));
        assertThrows(IllegalArgumentException.class, () -> ContainerGateAdapters.register(null));
    }

    /**
     * 接线 + metadata 贯穿：贡献者能按 metadata 区分同一个方块，模式适配器确实问扩展点。
     *
     * <p>把 {@code SurvivalModeAdapter} 的调用点改回直接问 {@code VanillaContainerBlocks}，
     * 或把 metadata 丢掉（只传 Block），本用例都会失败。</p>
     */
    @Test
    public void eMetadataReachesContributorsAndTheModeAdapterConsultsTheGate() {
        ContainerGateAdapters.register(
            new MetadataGate("test:meta_machine", MODDED_MACHINE, MACHINE_CONTAINER_METADATA));

        assertTrue("该 metadata 是容器", ContainerGateAdapters.isContainer(MODDED_MACHINE, MACHINE_CONTAINER_METADATA));
        assertFalse("同一方块别的 metadata 不是容器（判定必须拿到 metadata）",
            ContainerGateAdapters.isContainer(MODDED_MACHINE, MACHINE_CONTAINER_METADATA + 1));

        assertFalse("生存模式：受门控的格不恢复 TE（接线必须问扩展点，含第三方贡献者）",
            SurvivalModeAdapter.INSTANCE.restoreTileEntityData(
                MODDED_MACHINE, MACHINE_CONTAINER_METADATA, null));
        assertTrue("生存模式：同一方块未受门控的 metadata 照常恢复 TE",
            SurvivalModeAdapter.INSTANCE.restoreTileEntityData(
                MODDED_MACHINE, MACHINE_CONTAINER_METADATA + 1, null));
        assertTrue("创造模式不承担防复制职责：门控对它不生效",
            CreativeModeAdapter.INSTANCE.restoreTileEntityData(
                MODDED_MACHINE, MACHINE_CONTAINER_METADATA, null));
    }

    /**
     * null 短路必须<b>承重</b>：先注册一个"对任何输入都说是容器"的贡献者，再看 null。
     *
     * <p>此前这条用例排在首个执行、当时贡献者列表还是空的，且其它贡献者判定形如
     * {@code block == claimed}（对 null 恒 false）——把 null 短路整段删掉，用例依然全绿，
     * 等于没有防线（独立审查实测）。</p>
     */
    @Test
    public void yNullBlockIsNeverAContainerEvenWhenAContributorClaimsEverything() {
        ContainerGateAdapters.register(new ContainerGateAdapter() {
            @Override
            public boolean isContainer(Block block, int metadata) {
                return true;
            }

            @Override
            public String id() {
                return "test:claims_everything";
            }

            @Override
            public String toString() {
                return id();
            }
        });

        assertFalse("null 方块永远不是容器（即使有贡献者对任何输入都返回 true）",
            ContainerGateAdapters.isContainer(null, 0));
        assertTrue("而真实方块此时一律受门控", ContainerGateAdapters.isContainer(PLAIN, 0));
    }

    /** 冻结必须关闭注册窗口；放在最后执行（z 前缀 + 名字序）。 */
    @Test
    public void zFreezeClosesTheRegistrationWindow() {
        assertFalse(ContainerGateAdapters.isFrozen());
        ContainerGateAdapters.freeze();
        ContainerGateAdapters.freeze();

        assertTrue(ContainerGateAdapters.isFrozen());
        assertThrows(IllegalStateException.class,
            () -> ContainerGateAdapters.register(new FixedGate("test:late", PLAIN)));
        assertTrue("冻结后既有贡献者仍生效", ContainerGateAdapters.isContainer(PLAIN, 0));
    }

    /** 按方块身份判定（不看 metadata）：原版清单就是这个形态。 */
    private static final class FixedGate implements ContainerGateAdapter {

        private final String name;
        private final Block claimed;

        private FixedGate(String name, Block claimed) {
            this.name = name;
            this.claimed = claimed;
        }

        @Override
        public boolean isContainer(Block block, int metadata) {
            return block == claimed;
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

    /** 模组机器方块的形态：同一个 Block 只有某个 metadata 带物品栏。 */
    private static final class MetadataGate implements ContainerGateAdapter {

        private final String name;
        private final Block claimed;
        private final int claimedMetadata;

        private MetadataGate(String name, Block claimed, int claimedMetadata) {
            this.name = name;
            this.claimed = claimed;
            this.claimedMetadata = claimedMetadata;
        }

        @Override
        public boolean isContainer(Block block, int metadata) {
            return block == claimed && metadata == claimedMetadata;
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
