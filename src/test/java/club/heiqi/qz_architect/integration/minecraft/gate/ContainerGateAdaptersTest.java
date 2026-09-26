package club.heiqi.qz_architect.integration.minecraft.gate;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.FixMethodOrder;
import org.junit.Test;
import org.junit.runners.MethodSorters;

import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.integration.minecraft.AdventureModeAdapter;
import club.heiqi.qz_architect.integration.minecraft.CostSeamTestBridge;
import club.heiqi.qz_architect.integration.minecraft.CreativeModeAdapter;
import club.heiqi.qz_architect.integration.minecraft.SurvivalModeAdapter;
import club.heiqi.qz_architect.integration.minecraft.VanillaContainerBlocks;
import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;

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
 *
 * <p><b>入站前提</b>：本类<b>假定</b>自己之前没有别的类往门控注册表里注册"对任何输入都说是容器"的贡献者、
 * 也没有冻结它——那样 {@code b}（PLAIN 不是容器）、{@code e}/{@code g}（metadata+1 不受门控）与整类都会
 * 失败。当前 46 个测试类里没有这样的消费者，十五种执行顺序实测均绿。</p>
 *
 * <p><b>出站后果（本类必须自己收尾）</b>：{@code y} 注册的正是"对任何输入都说是容器"的贡献者、
 * {@code z} 会冻结注册表，两者都是<b>进程级、不可逆</b>的。少了收尾，同一 JVM 里此后的门控判定会认为
 * 任何方块都是容器、模式适配器一律不恢复 TE、注册表也不可再注册——独立审查的探针实测过：消费者单独跑
 * 2/2 绿，紧跟本类之后 2/2 失败。因此 {@code @AfterClass} 经 {@link GateStateTestBridge} 把注册表清空、
 * 冻结标志复位（{@code test} 任务无 {@code forkEvery}，全部用例共用一个 JVM）。这是<b>夹具清场</b>，
 * 不改生产可见性：注册窗口只能关一次是刻意语义，回滚只存在于测试源。</p>
 */
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
public class ContainerGateAdaptersTest {

    private static final net.minecraft.item.Item GATE_ITEM =
        new net.minecraft.item.Item().setUnlocalizedName("test:gate_seam_item");
    private static final Block PLAIN = new Block(Material.rock) {};
    private static final Block MODDED_CHEST = new Block(Material.wood) {};
    private static final Block MODDED_MACHINE = new Block(Material.iron) {};
    /** 该机器方块<b>只有这一个 metadata</b> 带物品栏（模组里很常见）。 */
    private static final int MACHINE_CONTAINER_METADATA = 3;

    /** 进门时的进程级门控状态（{@code @BeforeClass} 取，{@code @AfterClass} 原样还回）。 */
    private static GateStateTestBridge.Snapshot entryState;

    /**
     * 进门取快照：本类会往进程级注册表里加"对任何输入都说是容器"的贡献者并冻结它，出门必须还回去。
     *
     * <p>放在 {@code @BeforeClass} / {@code @AfterClass} 而不是每个方法前后：{@code b}→{@code c}→
     * {@code e}→{@code g} 之间<b>依赖</b>先前注册的贡献者仍在（并集语义的用例链），逐方法回滚会把它们
     * 全部打散。</p>
     */
    @BeforeClass
    public static void captureProcessWideGateState() {
        entryState = GateStateTestBridge.snapshot();
        assertTrue("前提：进门时门控注册表未被冻结（本类的注册用例依赖这一点）",
            !entryState.frozen());
    }

    /**
     * 出门还原：见类注释「出站后果」——{@code y} 注册的"对任何输入都说是容器"贡献者与 {@code z} 的冻结
     * 都会污染同一 JVM 里此后的用例（独立审查的探针实测：消费者单独跑 2/2 绿，紧跟本类之后 2/2 失败）。
     *
     * <p>还原的是<b>进门时的快照</b>，不是"空注册表 + 未冻结"：本类只还回自己借走的那一份，不会替别的类
     * 顺手解冻或清空（当前没有别的类碰门控，但那是执行顺序的巧合，不是契约）。</p>
     */
    @AfterClass
    public static void restoreProcessWideGateState() {
        GateStateTestBridge.restore(entryState);
        assertEquals("收尾后贡献者数量必须与进门时一致",
            entryState.contributorCount(), GateStateTestBridge.contributors().size());
        assertEquals("收尾后冻结标志必须与进门时一致",
            entryState.frozen(), ContainerGateAdapters.isFrozen());
        assertFalse("收尾后不得再有对所有输入都说是容器的贡献者（PLAIN 应回到「不是容器」）",
            ContainerGateAdapters.isContainer(PLAIN, 0));
    }

    /** 有效配置改变时门控判据与解释身份同源失效；暖查询不再读取签名。 */
    @Test
    public void aBudgetSignatureTracksTheEffectiveGateConfiguration() {
        GateStateTestBridge.Snapshot before = GateStateTestBridge.snapshot();
        final int[] metadata = { 3 };
        final int[] signatureQueries = { 0 };
        try {
            long revision = ContainerGateAdapters.revision();
            ContainerGateAdapters.register(new ContainerGateAdapter() {
                @Override
                public boolean isContainer(Block block, int meta) {
                    return block == MODDED_MACHINE && meta == metadata[0];
                }

                @Override
                public String id() {
                    return "test:signed-machine";
                }

                @Override
                public String budgetSemanticSignature() {
                    signatureQueries[0]++;
                    return "test:signed-machine:v1:container-meta=" + metadata[0];
                }
            });
            assertTrue(ContainerGateAdapters.revision() > revision);
            String original = ContainerGateAdapters.semanticFingerprint();
            assertNotNull(original);
            int queries = signatureQueries[0];
            assertEquals(original, ContainerGateAdapters.semanticFingerprint());
            assertEquals(queries, signatureQueries[0]);
            assertTrue(ContainerGateAdapters.isContainer(MODDED_MACHINE, 3));
            metadata[0] = 4;
            revision = ContainerGateAdapters.revision();
            ContainerGateAdapters.invalidate();
            assertTrue(ContainerGateAdapters.revision() > revision);
            assertFalse(original.equals(ContainerGateAdapters.semanticFingerprint()));
            assertFalse(ContainerGateAdapters.isContainer(MODDED_MACHINE, 3));
            assertTrue(ContainerGateAdapters.isContainer(MODDED_MACHINE, 4));
            assertNotNull(VanillaContainerGate.INSTANCE.budgetSemanticSignature());
            ContainerGateAdapters.register(new FixedGate("test:unsigned", PLAIN));
            assertNull(ContainerGateAdapters.semanticFingerprint());
        } finally {
            GateStateTestBridge.restore(before);
        }
    }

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
        // 不断言总数：门控注册表是进程级单例，同 JVM 的其它测试类也可能注册贡献者
        java.util.List<String> described = ContainerGateAdapters.describe();
        assertTrue("诊断快照应列出本类注册的两个贡献者：" + described,
            described.contains("test:modded_chests") && described.contains("test:plain_gate"));
    }

    @Test
    public void dDuplicateInstanceAndNullAreRejected() {
        FixedGate gate = new FixedGate("test:dup_gate", PLAIN);
        ContainerGateAdapters.register(gate);

        assertThrows(IllegalStateException.class, () -> ContainerGateAdapters.register(gate));
        assertThrows(IllegalArgumentException.class, () -> ContainerGateAdapters.register(null));
    }

    /**
     * metadata 贯穿门控绑定；模式只消费冻结分类，不在同一作业内重读全局贡献者。
     */
    @Test
    public void eMetadataReachesContributorsAndTheModeAdapterUsesFrozenClassification() {
        ContainerGateAdapters.register(
            new MetadataGate("test:meta_machine", MODDED_MACHINE, MACHINE_CONTAINER_METADATA));

        assertTrue("该 metadata 是容器", ContainerGateAdapters.isContainer(MODDED_MACHINE, MACHINE_CONTAINER_METADATA));
        assertFalse("同一方块别的 metadata 不是容器（判定必须拿到 metadata）",
            ContainerGateAdapters.isContainer(MODDED_MACHINE, MACHINE_CONTAINER_METADATA + 1));

        assertFalse("生存模式消费绑定时冻结的容器事实",
            SurvivalModeAdapter.INSTANCE.restoreTileEntityData(
                MODDED_MACHINE, MACHINE_CONTAINER_METADATA, null, true));
        assertTrue("同一个宿主也不能覆盖冻结的非容器事实",
            SurvivalModeAdapter.INSTANCE.restoreTileEntityData(
                MODDED_MACHINE, MACHINE_CONTAINER_METADATA, null, false));
        assertTrue("生存模式：同一方块未受门控的 metadata 照常恢复 TE",
            SurvivalModeAdapter.INSTANCE.restoreTileEntityData(
                MODDED_MACHINE, MACHINE_CONTAINER_METADATA + 1, null, false));
        assertTrue("创造模式不承担防复制职责：门控对它不生效",
            CreativeModeAdapter.INSTANCE.restoreTileEntityData(
                MODDED_MACHINE, MACHINE_CONTAINER_METADATA, null, false));
        assertFalse("冒险模式与生存一致（委托路径也要有防线）",
            AdventureModeAdapter.INSTANCE.restoreTileEntityData(
                MODDED_MACHINE, MACHINE_CONTAINER_METADATA, null, true));
        assertTrue("冒险模式在同一方块未受门控的 metadata 上照常恢复",
            AdventureModeAdapter.INSTANCE.restoreTileEntityData(
                MODDED_MACHINE, MACHINE_CONTAINER_METADATA + 1, null, false));
    }

    /**
     * 原版清单自己的 null 判据（hub 在问贡献者之前就挡掉了 null，所以这条判据只在直接调用时承重）。
     *
     * <p>注册表未初始化时 {@code Blocks.*} 全为 null，没有这条判据的旧实现会把 null 判成"是容器"
     * （null == 每个未初始化的原版容器）。</p>
     */
    @Test
    public void fVanillaListTreatsNullAsNotAContainer() {
        assertFalse("原版清单：null 不是容器", VanillaContainerBlocks.isVanillaContainer(null));
        assertFalse("内置贡献者同样如此", VanillaContainerGate.INSTANCE.isContainer(null, 0));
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

    /**
     * 计价侧的门控接线（独立审查 F-3）：{@code PlacementItemCostResolver} 必须问扩展点，且带着 metadata。
     *
     * <p>为什么在本类：门控注册表是进程级单例、冻结不可重开，只有本类能在 {@code zFreeze} 之前注册
     * 贡献者；判据本身在 {@code integration.minecraft} 包里可见，经测试源内的
     * {@link CostSeamTestBridge} 调用（不为测试放宽生产 API）。变异实测过：把该行改回直接问原版清单类，
     * 当时全量用例全绿。</p>
     */
    @Test
    public void gCostResolverSeamConsultsTheGateWithMetadata() throws Exception {
        ContainerGateAdapters.register(
            new MetadataGate("test:cost_seam_gate", MODDED_MACHINE, MACHINE_CONTAINER_METADATA));
        ComponentData data = new ComponentData(ComponentData.BLOCK_ENTITY, ComponentData.MINECRAFT_1_7_10_NBT, null, encode(sampleTileEntity()));

        assertNull("受门控的格：需求堆不带 TE NBT（否则蓝图物品栏内容会进入匹配）",
            CostSeamTestBridge.tileEntityNbtForCost(MODDED_MACHINE, MACHINE_CONTAINER_METADATA, data));
        assertTrue("同一方块别的 metadata：照常带 NBT",
            CostSeamTestBridge.tileEntityNbtForCost(MODDED_MACHINE, MACHINE_CONTAINER_METADATA + 1, data) != null);

        // 再压一层：整条 resolve（状态 → metadata → 门控 → 需求堆）也要承重。物品形态由桥注入，
        // 因此这条断言不依赖已初始化的原版物品注册表
        assertNotNull("前置：注入物品形态后确实产生了需求",
            CostSeamTestBridge.resolveTileEntityNbt(
                MODDED_MACHINE, MACHINE_CONTAINER_METADATA + 1, GATE_ITEM, data));
        assertNull("整条 resolve 链路：受门控的格不带 NBT",
            CostSeamTestBridge.resolveTileEntityNbt(MODDED_MACHINE, MACHINE_CONTAINER_METADATA, GATE_ITEM, data));
    }

    private static NBTTagCompound sampleTileEntity() {
        NBTTagCompound nbt = new NBTTagCompound();
        nbt.setString("id", "test:gate_seam_te");
        return nbt;
    }

    private static byte[] encode(NBTTagCompound nbt) throws Exception {
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        java.io.DataOutputStream output = new java.io.DataOutputStream(bytes);
        CompressedStreamTools.write(nbt, output);
        output.flush();
        return bytes.toByteArray();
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
