package club.heiqi.qz_architect.content.vanilla;

import club.heiqi.qz_architect.core.construction.ConstructionData;
import club.heiqi.qz_architect.core.content.ContentRegistry;
import club.heiqi.qz_architect.core.space.SpatialTransform;

/** 注册集合来自共同内容快照；原版与模组身份共用同一安装消费者。 */
public final class VanillaConstruction {

    private VanillaConstruction() {}

    public static ContentRegistry<ConstructionData.Capability> registry(ConstructionData.Interpreter interpreter,
        Iterable<String> identities, SpatialTransform transform) {
        ContentRegistry<ConstructionData.Capability> registry = new ContentRegistry<>("construction-body");
        ConstructionData.Capability capability = new VanillaContentConstruction(interpreter, transform);
        for (String identity : identities) registry.register(identity, "qz:common-content", null, capability);
        return registry;
    }
}
