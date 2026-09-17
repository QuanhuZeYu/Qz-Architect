package club.heiqi.qz_architect.integration.minecraft.gate;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.FixMethodOrder;
import org.junit.Test;
import org.junit.runners.MethodSorters;

import net.minecraft.block.Block;
import net.minecraft.block.material.Material;

/**
 * 容器门控扩展点的契约：<b>并集语义</b>（任一贡献者认为是容器即受门控）。
 *
 * <p>它与其它四个扩展点<b>刻意不同</b>——那四个是"同一 ID 上优先级最高者说了算"，
 * 这里是"问遍所有贡献者、任一为真即真"。理由是不对称代价：漏判会让物品可被复制（数据安全），
 * 误判只是容器放下去是空的。本用例把这个差别固定下来，免得后来者按其它扩展点的直觉改成"取一个胜者"。</p>
 *
 * <p>进程级单例且冻结不可重开，故用 {@link FixMethodOrder} 把冻结用例压到最后。</p>
 */
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
public class ContainerGateAdaptersTest {

    private static final Block PLAIN = new Block(Material.rock) {};
    private static final Block MODDED_CHEST = new Block(Material.wood) {};

    @Test
    public void aNullBlockIsNeverAContainer() {
        assertFalse("没有方块就没有容器", ContainerGateAdapters.isContainer(null));
    }

    @Test
    public void bSecondContributorWidensTheGateInsteadOfBeingIgnored() {
        ContainerGateAdapters.register(new FixedGate("test:modded_chests", MODDED_CHEST));

        assertTrue("第二贡献者声明为容器的方块必须受门控（并集，不是取胜者）",
            ContainerGateAdapters.isContainer(MODDED_CHEST));
        assertFalse("未被任何贡献者声明的方块仍不是容器", ContainerGateAdapters.isContainer(PLAIN));
    }

    /**
     * 回归防线：<b>并集语义</b>。
     *
     * <p>若有人按其它扩展点的直觉把这里改成"取优先级最高者"，本用例会失败——那时第一个贡献者
     * 声明的容器会被第二个（只声明别的方块）的贡献者"盖掉"，表现为<b>容器门控时好时坏</b>，
     * 而后果是物品复制。</p>
     */
    @Test
    public void cOneContributorClaimingIsEnoughEvenWithSeveralRegistered() {
        ContainerGateAdapters.register(new FixedGate("test:plain_gate", PLAIN));

        assertTrue("先注册的贡献者仍然有效（不能被后注册的盖掉）",
            ContainerGateAdapters.isContainer(MODDED_CHEST));
        assertTrue("后注册的贡献者同样有效", ContainerGateAdapters.isContainer(PLAIN));
        assertEquals("诊断快照应列出全部贡献者", 2, ContainerGateAdapters.describe().size());
    }

    @Test
    public void dDuplicateInstanceAndNullAreRejected() {
        FixedGate gate = new FixedGate("test:dup_gate", PLAIN);
        ContainerGateAdapters.register(gate);

        assertThrows(IllegalStateException.class, () -> ContainerGateAdapters.register(gate));
        assertThrows(IllegalArgumentException.class, () -> ContainerGateAdapters.register(null));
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
        assertTrue("冻结后既有贡献者仍生效", ContainerGateAdapters.isContainer(PLAIN));
    }

    private static final class FixedGate implements ContainerGateAdapter {

        private final String name;
        private final Block claimed;

        private FixedGate(String name, Block claimed) {
            this.name = name;
            this.claimed = claimed;
        }

        @Override
        public boolean isContainer(Block block) {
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
}
