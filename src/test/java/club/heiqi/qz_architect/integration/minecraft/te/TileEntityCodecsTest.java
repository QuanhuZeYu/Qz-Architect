package club.heiqi.qz_architect.integration.minecraft.te;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;

import org.junit.Test;

import net.minecraft.nbt.NBTTagCompound;

/**
 * TE 编解码扩展点的契约：按实体 id 命中、优先级接管、同优先级 fail-fast、诊断快照、入参校验。
 *
 * <p><b>刻意不复测的两项</b>：① 兜底注册——它是共享机制（{@code AdapterRegistry.registerFallback}）
 * 的既有能力，已由 {@code AdapterRegistryTest} / {@code MaterialCostAdaptersTest} 覆盖，而在这里注册
 * 一个进程级兜底会污染同 JVM 的接线用例（兜底对"无人接管的 id"也生效）；② 冻结窗口——同上属共享
 * 机制，且本类是进程级单例、冻结后不可重开，冻结会把同 JVM 的接线用例一并锁死。</p>
 */
public class TileEntityCodecsTest {

    @Test
    public void aRegisteredEntityIdsHitAndUnregisteredOnesReturnNull() {
        TileEntityCodecs.register(
            Collections.singletonList("test:codec_te"), new NamedCodec("test:te-plugin"));

        assertEquals("test:te-plugin", TileEntityCodecs.lookup("test:codec_te").id());
        assertNull("无人接管的实体 id 必须返回 null，由调用方按原版行为处理",
            TileEntityCodecs.lookup("test:no_such_te"));
        assertNull(TileEntityCodecs.lookup(null));
    }

    @Test
    public void bHigherPriorityOverridesTheSameEntityId() {
        TileEntityCodecs.register(Collections.singletonList("test:te_override"), new NamedCodec("test:te-builtin"));
        TileEntityCodecs.register(Collections.singletonList("test:te_override"), new NamedCodec("test:te-plugin"), 100);

        assertEquals("高优先级必须接管", "test:te-plugin", TileEntityCodecs.lookup("test:te_override").id());
        assertTrue("诊断快照要同时看得见被覆盖者与接管者：" + TileEntityCodecs.describe(),
            TileEntityCodecs.describe().get("test:te_override").contains("test:te-builtin"));
    }

    @Test
    public void cSamePriorityOnTheSameEntityIdFailsFast() {
        TileEntityCodecs.register(Collections.singletonList("test:te_dup"), new NamedCodec("test:te-first"), 5);

        assertThrows(IllegalStateException.class, () -> TileEntityCodecs.register(
            Collections.singletonList("test:te_dup"), new NamedCodec("test:te-second"), 5));
    }

    @Test
    public void dRegisterRejectsEmptyInputs() {
        assertThrows(IllegalArgumentException.class, () -> TileEntityCodecs.register(
            Collections.<String>emptyList(), new NamedCodec("test:te-empty")));
        assertThrows(IllegalArgumentException.class, () -> TileEntityCodecs.register(
            Arrays.asList("test:te_null", null), new NamedCodec("test:te-null")));
        assertThrows(IllegalArgumentException.class, () -> TileEntityCodecs.register(
            Collections.singletonList("test:te_ok"), null));
        assertThrows("null 列表必须是 IllegalArgumentException（此前抛 NPE，与 javadoc 不符）",
            IllegalArgumentException.class, () -> TileEntityCodecs.register(null, new NamedCodec("test:te-null-list")));
        assertThrows("同一次注册里重复列同一个实体 id 是入参错误",
            IllegalArgumentException.class, () -> TileEntityCodecs.register(
                Arrays.asList("test:te_twice", "test:te_twice"), new NamedCodec("test:te-twice")));
    }

    /** 只关心注册表语义的插件：钩子原样返回。 */
    private static final class NamedCodec implements TileEntityCodec {
        @Override public TileEntityCodec bind() { return this; }

        private final String name;

        private NamedCodec(String name) {
            this.name = name;
        }

        @Override
        public String id() {
            return name;
        }

        @Override
        public NBTTagCompound onCapture(NBTTagCompound nbt) throws IOException {
            return nbt;
        }

        @Override
        public NBTTagCompound onApply(NBTTagCompound nbt) throws IOException {
            return nbt;
        }

        @Override
        public String toString() {
            return name;
        }
    }
}
