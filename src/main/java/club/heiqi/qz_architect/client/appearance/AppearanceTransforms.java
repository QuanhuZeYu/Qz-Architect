package club.heiqi.qz_architect.client.appearance;

import club.heiqi.qz_architect.client.PreviewPart;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.ContentRegistry;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.space.SpatialTransform;

/** 目标外观按内容能力分派；姿态、组成与来源回退由注册的贡献者解释。 */
public final class AppearanceTransforms {

    public interface Capability {

        Result transform(PreviewPart part, PreviewPart.Key key, ContentRecord record, SpatialTransform transform);
    }

    private static final ContentRegistry<Capability> REGISTRY = new ContentRegistry<>("appearance-transform");

    private AppearanceTransforms() {}

    public static ContentRegistry<Capability> registry() {
        return REGISTRY;
    }

    public static ContentRegistry<Capability> snapshot() {
        return REGISTRY.snapshot();
    }

    public static long revision() {
        return REGISTRY.revision();
    }

    public static final class Result {

        public final ContentRecord record;
        public final SemanticValue data;
        public final String problem;
        public final club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation content;

        public Result(ContentRecord record, SemanticValue data, String problem) {
            this(record, data, problem, null);
        }

        public Result(ContentRecord record, SemanticValue data, String problem,
            club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation content) {
            this.record = record;
            this.data = data;
            this.problem = problem;
            this.content = content;
        }
    }

    public static Result transform(PreviewPart part, PreviewPart.Key key, ContentRecord record,
        SpatialTransform transform) {
        return transform(snapshot(), part, key, record, transform);
    }

    /** 一轮目标外观消费同一注册快照，版本变化由外观失效链重建下一轮网格。 */
    public static Result transform(ContentRegistry<Capability> capabilities, PreviewPart part, PreviewPart.Key key,
        ContentRecord record, SpatialTransform transform) {
        String identity = ForgeAppearanceRecords.identity(record);
        Capability capability = identity == null ? null : capabilities.find(identity);
        return capability == null ? VanillaAppearanceTransform.transform(part, key, record, transform)
            : capability.transform(part, key, record, transform);
    }
}
