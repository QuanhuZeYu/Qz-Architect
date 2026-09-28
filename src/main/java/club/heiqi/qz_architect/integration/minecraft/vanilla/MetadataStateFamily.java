package club.heiqi.qz_architect.integration.minecraft.vanilla;

import java.io.IOException;
import net.minecraft.block.Block;
import club.heiqi.qz_architect.blueprint.adapter.ContentRelations;
import club.heiqi.qz_architect.blueprint.adapter.ConversionResult;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.SchemaRef;
import club.heiqi.qz_architect.blueprint.model.StateValue;
import club.heiqi.qz_architect.blueprint.model.StateValue.Direction;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.integration.minecraft.ResolvedBlockState;

/** 旧 metadata 只在 capture/resolve 边界使用；持久状态必须先经过显式语义族。 */
abstract class MetadataStateFamily implements VanillaStateRule {
    protected abstract int map(ContentId id, int metadata, OrthogonalTransform transform);

    public final club.heiqi.qz_architect.blueprint.model.ConversionResult<BlueprintState> capture(
        ContentId id, int metadata) {
        if (id == null) return club.heiqi.qz_architect.blueprint.model.ConversionResult.unsupported("缺少原版内容身份");
        if (!"minecraft".equals(id.getNamespace())) {
            return club.heiqi.qz_architect.blueprint.model.ConversionResult.unsupported("非原版内容不能由原版状态族声明: " + id);
        }
        if (metadata < 0 || metadata > 15) {
            return club.heiqi.qz_architect.blueprint.model.ConversionResult.unsupported("metadata 超出 1.7.10 域: " + metadata);
        }
        return captureState(id, metadata);
    }

    /** 子族必须把可观察位全部翻译为命名属性；未知剩余位直接拒绝。 */
    protected club.heiqi.qz_architect.blueprint.model.ConversionResult<BlueprintState> captureState(
        ContentId id, int metadata) {
        return club.heiqi.qz_architect.blueprint.model.ConversionResult.unsupported(
            "原版状态族没有完整显式语义: " + id + ":" + metadata);
    }

    /** 从显式属性恢复 capture 边界的 metadata，仅用于宿主安装前校验。 */
    protected int semanticMetadata(BlueprintState state) { return -1; }

    public final int metadata(BlueprintState state) throws IOException {
        if (state == null) throw new IOException("缺少原版显式状态");
        int meta = hasMetadata(state) ? VanillaBlockStateEncoding.metadata(state) : semanticMetadata(state);
        if (meta < 0 || meta > 15) throw new IOException("显式原版状态无法编码为合法 metadata: " + state.getType());
        return meta;
    }

    public final ConversionResult<BlueprintState> transform(BlueprintState state, OrthogonalTransform transform)
        throws IOException {
        if (hasMetadata(state)) {
            int meta = VanillaBlockStateEncoding.metadata(state);
            int mapped = "minecraft".equals(state.getType().getNamespace()) ? map(state.getType(), meta, transform) : -1;
            return mapped < 0 ? ConversionResult.unsupported("原版状态或目标姿态不可表达: " + state.getType() + ":" + meta)
                : ConversionResult.supported(VanillaBlockStateEncoding.encode(state.getType(), mapped));
        }
        int meta = semanticMetadata(state);
        if (meta < 0) return ConversionResult.unsupported("显式原版状态属性无法编码: " + state.getType());
        int mapped = "minecraft".equals(state.getType().getNamespace()) ? map(state.getType(), meta, transform) : -1;
        if (mapped < 0) return ConversionResult.unsupported("原版状态或目标姿态不可表达: " + state.getType() + ":" + meta);
        club.heiqi.qz_architect.blueprint.model.ConversionResult<BlueprintState> recaptured = capture(state.getType(), mapped);
        return recaptured.kind() == club.heiqi.qz_architect.blueprint.model.ConversionResult.Kind.SUPPORTED
            ? ConversionResult.supported(recaptured.value())
            : ConversionResult.unsupported(recaptured.diagnostic());
    }

    public final ConversionResult<ResolvedBlockState> resolve(BlueprintState state, Block block) throws IOException {
        ConversionResult<BlueprintState> checked = transform(state, OrthogonalTransform.identity());
        if (checked.kind() != ConversionResult.Kind.SUPPORTED) return ConversionResult.unsupported("原版状态无法可靠恢复: " + state.getType());
        int meta = metadataFor(checked.value());
        String problem = restorationProblem(state.getType(), meta);
        return problem == null ? ConversionResult.supported(new ResolvedBlockState(block, meta)) : ConversionResult.unsupported(problem);
    }

    protected String restorationProblem(ContentId id, int meta) { return null; }
    public ContentRelations relations() { return VanillaContentDefinition.SINGLE; }

    protected static BlueprintState semantic(ContentId id, String[] names, StateValue[] values) {
        ContentId[] keys = new ContentId[names.length];
        for (int i = 0; i < names.length; i++) keys[i] = ContentId.parse("qz_architect:" + names[i]);
        for (int i = 1; i < keys.length; i++) {
            if (keys[i - 1].compareTo(keys[i]) >= 0) throw new IllegalArgumentException("显式属性未按规范排序");
        }
        return BlueprintState.content(VanillaBlockStateEncoding.SCHEMA, id, keys, values);
    }

    protected static StateValue property(BlueprintState state, String name) {
        ContentId key = ContentId.parse("qz_architect:" + name);
        for (int i = 0; i < state.getPropertyCount(); i++) if (key.equals(state.getPropertyKey(i))) return state.getPropertyValue(i);
        return null;
    }
    protected static boolean has(BlueprintState state, String name) { return property(state, name) != null; }
    protected static String token(BlueprintState state, String name) {
        StateValue value = property(state, name);
        return value != null && value.getKind() == StateValue.Kind.TOKEN ? value.getToken() : null;
    }
    protected static Integer integer(BlueprintState state, String name) {
        StateValue value = property(state, name);
        return value != null && value.getKind() == StateValue.Kind.INTEGER ? Integer.valueOf(value.getInteger()) : null;
    }
    protected static Boolean bool(BlueprintState state, String name) {
        StateValue value = property(state, name);
        return value != null && value.getKind() == StateValue.Kind.BOOLEAN ? Boolean.valueOf(value.getBoolean()) : null;
    }
    protected static boolean hasMetadata(BlueprintState state) {
        return state != null && state.getPropertyCount() == 1
            && VanillaBlockStateEncoding.METADATA.equals(state.getPropertyKey(0));
    }
    private int metadataFor(BlueprintState state) throws IOException {
        return hasMetadata(state) ? VanillaBlockStateEncoding.metadata(state) : semanticMetadata(state);
    }
    static boolean vertical(OrthogonalTransform transform) {
        Direction up = transform.transformDirection(Direction.UP);
        return up == Direction.UP || up == Direction.DOWN;
    }
    static boolean upright(OrthogonalTransform transform) { return transform.transformDirection(Direction.UP) == Direction.UP; }
    static int directionIndex(Direction[] directions, Direction value) {
        for (int i = 0; i < directions.length; i++) if (directions[i] == value) return i;
        return -1;
    }
}
