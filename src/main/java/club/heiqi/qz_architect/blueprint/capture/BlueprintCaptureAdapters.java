package club.heiqi.qz_architect.blueprint.capture;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import club.heiqi.qz_architect.blueprint.adapter.AdapterRegistry;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.CellSource;

/**
 * 蓝图创建扩展点的注册表与查询入口。
 *
 * <p><b>为什么用兜底顺序表而不是按 ID 索引</b>：本扩展点没有「内容 ID」这个键——它管的是整片区域的
 * 采集口径（见 {@link BlueprintCaptureAdapter}）。因此复用 {@link AdapterRegistry#fallbacks()}
 * 提供的<b>有序兜底表</b>，逐个询问、第一个返回非 null 的胜出（与客户端幽灵模型解析同一形态）。</p>
 *
 * <p><b>顺序语义（很要紧）</b>：询问顺序就是<b>注册顺序</b>。内置的原版实现由
 * {@code CommonProxy.loadComplete} 在冻结之前<b>最后注册</b>，因此在正常加载流程里，第三方的
 * {@code preInit}/{@code init} 注册总是排在它前面——「第三方可接管、原版兜底」是<b>顺序的产物</b>，
 * 不是特权。谁都不接管时返回 {@code null}，由调用方如实报错，不猜。</p>
 */
public final class BlueprintCaptureAdapters {

    private static final AdapterRegistry<BlueprintCaptureAdapter> REGISTRY =
        AdapterRegistry.create("blueprint capture");

    private BlueprintCaptureAdapters() {}

    /**
     * 注册一个创建适配器（加载期；冻结后抛错）。
     *
     * <p>第三方请在 {@code preInit}/{@code init} 注册——内置实现最后注册，先注册者先被询问。</p>
     */
    public static void register(BlueprintCaptureAdapter adapter) {
        REGISTRY.registerFallback(adapter);
    }

    /**
     * 按注册顺序逐个询问，第一个返回非 null 的胜出。
     *
     * @return 采集来源；<b>无人接管时返回 null</b>（调用方必须如实报错，不得猜一个来源）
     */
    public static CellSource capture(
        BlueprintHeader header,
        LocalStateSource states,
        LocalTileEntitySource tileEntities) throws IOException {
        for (BlueprintCaptureAdapter adapter : REGISTRY.fallbacks()) {
            CellSource source = adapter.capture(header, states, tileEntities);
            if (source != null) {
                // 接纳来源前守住本次授权的头部与范围；无效输出是失败，不继续询问后续适配器。
                if (!header.equals(source.getHeader()) || source.getCellCount() != header.getCellCount()) {
                    throw new IOException("Capture source header or cell count does not match the capture request");
                }
                return source;
            }
        }
        return null;
    }

    /** 冻结注册窗口；之后任何注册都抛错。幂等。 */
    public static void freeze() {
        REGISTRY.freeze();
    }

    /** @return 是否已冻结 */
    public static boolean isFrozen() {
        return REGISTRY.isFrozen();
    }

    /** @return 当前注册的适配器（按询问顺序的拷贝；诊断用） */
    public static List<BlueprintCaptureAdapter> registered() {
        return REGISTRY.fallbacks();
    }

    /** @return 诊断快照（标识 → 描述） */
    public static Map<String, String> describe() {
        return REGISTRY.describe();
    }
}
