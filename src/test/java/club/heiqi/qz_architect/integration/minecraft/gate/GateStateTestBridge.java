package club.heiqi.qz_architect.integration.minecraft.gate;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

/**
 * 测试夹具的<b>状态回滚桥</b>：进门时取一份进程级门控状态，出门时原样还回去。
 *
 * <p><b>为什么需要它</b>：{@link ContainerGateAdapters} 的注册表与冻结标志都是进程级静态量，而
 * {@code test} 任务默认<b>全部用例共用一个 JVM</b>（无 {@code forkEvery}）。本包的用例必须注册
 * "对任何输入都说是容器"的贡献者、并且必须调用 {@link ContainerGateAdapters#freeze()}，否则
 * {@code y}（null 短路承重）与 {@code z}（冻结关窗）这两条判据没有防线。副作用是：<b>整个 JVM 里此后的
 * 门控判定都会认为任何方块都是容器、模式适配器一律不恢复 TE</b>——独立审查的探针实测过（消费者单独跑
 * 绿、紧跟本包用例跑 2/2 失败）。</p>
 *
 * <p><b>回滚的是"进门时的状态"，不是"出厂状态"</b>：{@code @BeforeClass} 取快照、{@code @AfterClass}
 * 还原。这样无论此前有没有别的类改过门控（本轮实测没有，但那是执行顺序的巧合，不是契约），本类都只还回
 * 自己借走的那一份，不会替别的类"顺手解冻"或"顺手清空"。</p>
 *
 * <p><b>为什么用反射而不是给生产加测试口</b>：{@code unfreeze()} / {@code unregister()} 这类方法一旦
 * 进入生产 API，就默认开放了"运行期把注册窗口重新打开"的能力——注册窗口只能关一次是刻意语义
 * （{@code AdapterRegistry} 同样只有 {@code freeze()}）。回滚是<b>测试夹具</b>的事，故落在测试源：
 * 生产可见性与语义都不动。</p>
 */
public final class GateStateTestBridge {

    private GateStateTestBridge() {}

    /**
     * 进程级门控状态的一份快照（贡献者对象列表 + 冻结标志）。
     *
     * <p>持有的是<b>贡献者对象本身</b>而不是 {@code describe()} 的字符串快照——还原要能真的把对象放回去，
     * 字符串还回去的话门控判定就没了。</p>
     */
    public static final class Snapshot {

        private final List<ContainerGateAdapter> contributors;
        private final boolean frozen;

        private Snapshot(List<ContainerGateAdapter> contributors, boolean frozen) {
            this.contributors = contributors;
            this.frozen = frozen;
        }

        /** @return 快照里的贡献者数量（用例可据此断言"进门时注册表是空的"） */
        public int contributorCount() {
            return contributors.size();
        }

        /** @return 快照里的冻结标志 */
        public boolean frozen() {
            return frozen;
        }
    }

    /** @return 当前进程级门控状态的可还原快照 */
    @SuppressWarnings("unchecked")
    public static Snapshot snapshot() {
        List<ContainerGateAdapter> current = contributorsField();
        return new Snapshot(new ArrayList<ContainerGateAdapter>(current), frozenField());
    }

    /** @return 当前贡献者对象（保序），用于断言注册表内容而不只是字符串诊断快照 */
    @SuppressWarnings("unchecked")
    public static List<ContainerGateAdapter> contributors() {
        return new ArrayList<ContainerGateAdapter>(contributorsField());
    }

    /** 还原快照：先复位冻结标志再放回贡献者，避免还原过程本身被注册窗口状态影响。 */
    public static void restore(Snapshot snapshot) {
        if (snapshot == null) {
            throw new IllegalArgumentException("snapshot must not be null");
        }
        setFrozen(snapshot.frozen);
        List<ContainerGateAdapter> current = contributorsField();
        current.clear();
        current.addAll(snapshot.contributors);
        // 夹具恢复同样要通知已缓存的解释环境，避免把测试贡献者签名留给后续用例。
        ContainerGateAdapters.invalidate();
    }

    @SuppressWarnings("unchecked")
    private static List<ContainerGateAdapter> contributorsField() {
        try {
            Field field = ContainerGateAdapters.class.getDeclaredField("CONTRIBUTORS");
            field.setAccessible(true);
            return (List<ContainerGateAdapter>) field.get(null);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("读取门控贡献者列表失败", e);
        }
    }

    private static boolean frozenField() {
        try {
            Field field = ContainerGateAdapters.class.getDeclaredField("frozen");
            field.setAccessible(true);
            return field.getBoolean(null);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("读取门控冻结标志失败", e);
        }
    }

    private static void setFrozen(boolean value) {
        try {
            Field field = ContainerGateAdapters.class.getDeclaredField("frozen");
            field.setAccessible(true);
            field.setBoolean(null, value);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("复位门控冻结标志失败", e);
        }
    }
}
