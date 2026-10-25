package club.heiqi.qz_architect.integration.minecraft.gate;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import club.heiqi.qz_architect.blueprint.model.ContentId;

import net.minecraft.block.Block;

/**
 * 容器门控的注册与查询中心（common 侧，零 UI 依赖）。
 *
 * <p><b>与其它扩展点的关键差别：这里是"或"关系，不是"覆盖"关系。</b>
 * 状态适配 / 材料成本 / 模型解析都是"同一 ID 上取优先级最高者"（一个胜者说了算）；
 * 而容器门控的语义是<b>并集</b>——只要<b>任一</b>贡献者认为是容器，它就受门控。
 * 理由是判定必须<b>保守</b>：门控为真时该方块的 TE 数据整体不进世界（宁可丢配置），为假时
 * 蓝图 TE 可能被恢复、也可能因需求 NBT 匹配而放不下来——但两条路径都不是"静默复制物品"
 * （见 {@link ContainerGateAdapter} 的实测订正）。因此这里<b>不用优先级挑选胜者，而是问遍所有
 * 贡献者</b>；原版清单只是其中一个贡献者。</p>
 *
 * <p><b>与原版清单的关系</b>：原版判定由 {@link VanillaContainerGate} 作为内置贡献者提供，
 * 与第三方插件并列注册——它不再享有"写死在判定函数里"的隐藏特权；整合包若认为某个原版方块
 * <b>不该</b>受门控，没有"取消"通道（并集语义下无法取消），这是刻意的：让"排除"需要改核心，
 * 从而不会因为某个插件的疏忽把门控整体关掉。</p>
 */
public final class ContainerGateAdapters {

    private static final List<ContainerGateAdapter> CONTRIBUTORS = new ArrayList<ContainerGateAdapter>();
    private static volatile boolean frozen;
    private static long revision;
    private static long fingerprintRevision = -1L;
    private static String semanticFingerprint;

    private ContainerGateAdapters() {}

    /**
     * 注册一个容器门控贡献者。
     *
     * @param adapter 贡献者
     * @throws IllegalStateException    注册表已冻结，或同一实例重复注册
     * @throws IllegalArgumentException adapter 为 null
     */
    public static synchronized void register(ContainerGateAdapter adapter) {
        if (adapter == null) {
            throw new IllegalArgumentException("Container gate adapter must not be null");
        }
        if (frozen) {
            throw new IllegalStateException(
                "Container gate extension point is frozen; adapters must register during load");
        }
        for (ContainerGateAdapter existing : CONTRIBUTORS) {
            if (existing == adapter) {
                throw new IllegalStateException("Container gate adapter is already registered: " + adapter);
            }
        }
        CONTRIBUTORS.add(adapter);
        invalidate();
    }

    /** 与状态/成本注册表同义的运行期变化水位，不能替代稳定签名。 */
    public static synchronized long revision() {
        return revision;
    }

    /** 门控规则或有效配置改变后调用，失效信号与注册共用同一水位。 */
    public static synchronized void invalidate() {
        revision++;
    }

    /** 逐贡献者取显式语义签名；无签名不伪造跨重启命中，按水位缓存结果。 */
    public static synchronized String semanticFingerprint() {
        if (fingerprintRevision != revision) {
            List<String> fields = new ArrayList<String>();
            fields.add("container-gate:union:v1");
            boolean signed = true;
            for (ContainerGateAdapter adapter : CONTRIBUTORS) {
                String signature = adapter.budgetSemanticSignature();
                if (signature == null || signature.isEmpty()) {
                    signed = false;
                    break;
                }
                fields.add(signature);
            }
            semanticFingerprint = signed
                ? club.heiqi.qz_architect.blueprint.projection.BudgetIdentity.fingerprint(fields) : null;
            fingerprintRevision = revision;
        }
        return semanticFingerprint;
    }

    /** 关闭注册窗口（加载期末调用）。幂等。 */
    public static synchronized void freeze() {
        frozen = true;
    }

    /** @return 注册窗口是否已关闭 */
    public static synchronized boolean isFrozen() {
        return frozen;
    }

    /** 在绑定期冻结注册对象与门控并集；在途作业不再读取后续配置变化。 */
    public static synchronized ContainerGateSnapshot bind(Map<ContentId, Block> blocks) {
        return new ContainerGateSnapshot(blocks, new ArrayList<>(CONTRIBUTORS), semanticFingerprint());
    }

    /**
     * 该方块是否受容器门控：<b>问遍所有贡献者，任一认为是即认为</b>。
     *
     * @param block    方块；null 时返回 false（没有方块就没有容器）
     * @param metadata 放置目标格的 metadata（0..15；原版清单不看它，模组方块常靠它区分机器）
     * @return true 表示按容器处理
     */
    public static boolean isContainer(Block block, int metadata) {
        if (block == null) {
            return false;
        }
        // 快照遍历：注册只在加载期，但查询可能在服务端线程反复发生，避免在读路径上加锁
        List<ContainerGateAdapter> snapshot;
        synchronized (ContainerGateAdapters.class) {
            snapshot = new ArrayList<ContainerGateAdapter>(CONTRIBUTORS);
        }
        for (ContainerGateAdapter adapter : snapshot) {
            if (adapter.isContainer(block, metadata)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 诊断快照：当前注册了哪些容器门控贡献者。
     *
     * @return 贡献者描述（有序、不可变）
     */
    public static synchronized List<String> describe() {
        List<String> lines = new ArrayList<String>(CONTRIBUTORS.size());
        for (ContainerGateAdapter adapter : CONTRIBUTORS) {
            lines.add(String.valueOf(adapter));
        }
        return java.util.Collections.unmodifiableList(lines);
    }
}
