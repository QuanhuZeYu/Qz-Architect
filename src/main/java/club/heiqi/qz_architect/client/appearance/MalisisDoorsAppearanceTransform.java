package club.heiqi.qz_architect.client.appearance;

import club.heiqi.qz_architect.content.malisisdoors.MalisisDoorsContracts;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.SemanticValue;

/** MalisisDoors 选择外观提供者；内容、状态和资料统一消费共同目标输出。 */
final class MalisisDoorsAppearanceTransform {

    private MalisisDoorsAppearanceTransform() {}

    static void register(String name) {
        AppearanceTransforms.Capability previous = AppearanceTransforms.registry()
            .find(name);
        AppearanceTransforms.registry()
            .register(
                name,
                "malisisdoors:transform",
                previous == null ? null : "qz:vanilla",
                (part, key, record, transform) -> {
                    SemanticValue data = part.appearanceData.get(key);
                    // 语义合同直接标识提供者；重名来源沿用已提取的模组独立快照裁决。
                    boolean semantic = ContentRecord.ENTRY.equals(record.ref.partition)
                        && MalisisDoorsContracts.contract(record.contract) != null;
                    if (!semantic && !name.startsWith("malisisdoors:")
                        && AppearanceSnapshots.field(data, "raw") == null)
                        return previous == null ? VanillaAppearanceTransform.transform(part, key, record, transform)
                            : previous.transform(part, key, record, transform);
                    return VanillaAppearanceTransform.transform(part, key, record, transform);
                });
    }
}
