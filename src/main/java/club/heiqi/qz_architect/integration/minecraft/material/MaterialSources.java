package club.heiqi.qz_architect.integration.minecraft.material;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.adapter.AdapterRegistry;
import club.heiqi.qz_architect.blueprint.projection.MaterialRequirement;
import club.heiqi.qz_architect.integration.minecraft.PlacementModeAdapter;
import net.minecraft.entity.player.EntityPlayerMP;

/**
 * 材料来源扩展点的注册与查询中心（common 侧）。
 *
 * <p><b>为什么复用 {@link AdapterRegistry} 的无索引通道</b>：其它扩展点是"按内容 ID 索引"
 *（哪个方块归谁管），而材料来源是<b>一条有序的提供者链</b>——没有索引键，只有"先问谁"。
 * {@code registerFallback} / {@code fallbacks()} 恰好表达这件事：按注册顺序排列、第一个拒绝
 * 就继续问下一个。名字里的 "fallback" 是它在别的扩展点里的角色，在这里它就是全部。</p>
 *
 * <p><b>无人接管即回落</b>：一条来源都没注册、或所有来源都返回 {@code null} 时，查询返回 null，
 * 调用方回落到"当前 GameType 的物品栏语义"——与其它扩展点"无人接管即回落原版"同一条取舍。</p>
 */
public final class MaterialSources {

    private static final AdapterRegistry<MaterialSourceAdapter> REGISTRY =
        AdapterRegistry.create("material-source");

    private MaterialSources() {}

    /**
     * 注册一个材料来源。
     *
     * @param source 来源实例
     * @throws IllegalStateException    同一实例重复注册，或注册窗口已关闭
     * @throws IllegalArgumentException 入参为空
     */
    public static void register(MaterialSourceAdapter source) {
        REGISTRY.registerFallback(source);
    }

    /** 关闭注册窗口（加载期末调用）。幂等。 */
    public static void freeze() {
        REGISTRY.freeze();
    }

    /** @return 注册窗口是否已关闭 */
    public static boolean isFrozen() {
        return REGISTRY.isFrozen();
    }

    /**
     * 诊断快照：当前注册了哪些材料来源。
     *
     * @return 注册顺序 → 来源描述（有序、不可变）
     */
    public static Map<String, String> describe() {
        return REGISTRY.describe();
    }

    /**
     * 按注册顺序依次询问已注册来源，返回第一个接管的。
     *
     * @return 托管凭据；<b>无人接管时返回 null</b>（调用方回落默认物品栏语义）
     */
    public static PlacementModeAdapter.Escrow provide(
        EntityPlayerMP player, Map<MaterialRequirement, Long> missing) {
        Map<MaterialRequirement, Long> copy = new LinkedHashMap<MaterialRequirement, Long>();
        for (Map.Entry<MaterialRequirement, Long> entry : Objects.requireNonNull(missing, "missing").entrySet()) {
            MaterialRequirement key = Objects.requireNonNull(entry.getKey(), "material key");
            Long amount = Objects.requireNonNull(entry.getValue(), "material amount");
            if (amount.longValue() <= 0L) {
                throw new IllegalArgumentException("Missing material amount must be positive");
            }
            copy.put(key, amount);
        }
        Map<MaterialRequirement, Long> requested = Collections.unmodifiableMap(copy);
        for (MaterialSourceAdapter source : REGISTRY.fallbacks()) {
            PlacementModeAdapter.Escrow provided = source.provide(player, requested);
            if (provided != null) {
                try {
                    provided.validateAgainst(requested);
                } catch (RuntimeException | Error failure) {
                    try {
                        provided.undo();
                    } catch (RuntimeException | Error rollbackFailure) {
                        failure.addSuppressed(rollbackFailure);
                    }
                    throw failure;
                }
                return provided;
            }
        }
        return null;
    }
}
