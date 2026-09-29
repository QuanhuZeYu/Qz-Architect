package club.heiqi.qz_architect.integration.minecraft.vanilla;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

import club.heiqi.qz_architect.blueprint.model.ConversionResult;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.StateValue;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;

/**
 * 原版液体状态族：metadata 低 3 位是液面等级，bit 3 表示下落。
 *
 * <p>这里声明完整字段而不是只接受零值，是为了让流动与下落的液体仍能被如实捕获：它们随后由
 * {@code FluidCapturePolicy} 判为非源并显式忽略，而不是在捕获阶段被拒绝、也不会被当成空气。
 * 液面等级与方向无关，因此任何正交变换都保持 metadata 不变。</p>
 */
public final class LiquidStateFamily extends MetadataStateFamily {
    private static final Set<ContentId> IDS = Collections.unmodifiableSet(new HashSet<ContentId>(Arrays.asList(
        ContentId.parse("minecraft:water"), ContentId.parse("minecraft:flowing_water"),
        ContentId.parse("minecraft:lava"), ContentId.parse("minecraft:flowing_lava"))));

    public static boolean contains(ContentId id) { return IDS.contains(id); }

    @Override protected ConversionResult<BlueprintState> captureState(ContentId source, int metadata) {
        if (!IDS.contains(source)) {
            return ConversionResult.unsupported("不是原版液体身份: " + source);
        }
        return ConversionResult.supported(semantic(source, new String[] { "falling", "level" },
            new StateValue[] { StateValue.booleanValue((metadata & 8) != 0),
                StateValue.integer(metadata & 7) }));
    }

    @Override protected int semanticMetadata(BlueprintState state) {
        if (state == null || !IDS.contains(state.getType()) || state.getPropertyCount() != 2) return -1;
        Boolean falling = bool(state, "falling");
        Integer level = integer(state, "level");
        if (falling == null || level == null || level.intValue() < 0 || level.intValue() > 7) return -1;
        return (falling.booleanValue() ? 8 : 0) | level.intValue();
    }

    @Override protected int map(ContentId source, int metadata, OrthogonalTransform transform) {
        return IDS.contains(source) && metadata >= 0 && metadata <= 15 ? metadata : -1;
    }
}
