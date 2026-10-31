package club.heiqi.qz_architect.client.appearance;

import java.io.IOException;

import club.heiqi.qz_architect.client.PreviewPart;
import club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.ContentSemantics;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent;

/**
 * 姿态由独立核心解释；宿主仅把同一目标语义投影为可呈现的注册身份与 metadata。
 * 编码和完整成员缺口保留目标解释并显示占位，不把来源外观当作已完成的目标外观。
 */
final class VanillaAppearanceTransform {

    private static boolean installed;

    private VanillaAppearanceTransform() {}

    static synchronized void install() {
        if (installed) return;
        for (String identity : ContentSemantics.snapshot()
            .identities())
            AppearanceTransforms.registry()
                .register(identity, "qz:vanilla", null, VanillaAppearanceTransform::transform);
        installed = true;
    }

    static AppearanceTransforms.Result transform(PreviewPart part, PreviewPart.Key key, ContentRecord record,
        SpatialTransform transform) {
        SemanticValue data = part.appearanceData.get(key);
        ForgeBlockContent host = part.blockContent;
        try {
            Interpretation before = part.contentStates.get(key);
            if (before == null && part.appearanceProblems.containsKey(key))
                return new AppearanceTransforms.Result(record, null, part.appearanceProblems.get(key));
            if (before == null)
                throw new IllegalStateException("预览缺少共同语义解释 cell=" + key + " contract=" + record.contract);
            Interpretation after = part.semantics.transform(before, transform);
            if (!after.semanticComplete)
                return new AppearanceTransforms.Result(record, data, "内容语义保留了能力缺口：" + after.problem, after);
            if (before.hasCompanion) {
                PreviewPart.Key adjacent = new PreviewPart.Key(
                    Math.addExact(key.x, before.companionX),
                    Math.addExact(key.y, before.companionY),
                    Math.addExact(key.z, before.companionZ));
                Interpretation member = part.contentStates.get(adjacent);
                if (!before.matchesCompanion(member, adjacent.x - key.x, adjacent.y - key.y, adjacent.z - key.z))
                    return new AppearanceTransforms.Result(record, data, "共同内容缺少匹配成员：" + adjacent, after);
            }
            int metadata = host.encode(after);
            String identity = host.installationIdentity(after);
            if (metadata < 0 || identity == null)
                return new AppearanceTransforms.Result(record, data, "当前宿主无法呈现该目标姿态；蓝图语义与变换已保留", after);
            try {
                data = AppearanceSnapshots
                    .project(AppearanceSnapshots.snapshot(), record, host, after, transform, key.x, key.y, key.z);
            } catch (ForgeBlockContent.HostEncodingGap unavailable) {
                return new AppearanceTransforms.Result(
                    record,
                    null,
                    "当前宿主无法提供目标外观资料：" + unavailable.getMessage(),
                    after);
            }
            return new AppearanceTransforms.Result(
                ForgeAppearanceRecords.source(record, identity, metadata),
                data,
                null,
                after);
        } catch (IOException error) {
            throw new IllegalArgumentException("共同外观姿态解释失败 cell=" + key + " contract=" + record.contract, error);
        }
    }
}
