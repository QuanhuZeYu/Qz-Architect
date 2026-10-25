package club.heiqi.qz_architect.integration.minecraft.vanilla;

import java.io.IOException;
import java.util.Arrays;
import net.minecraft.block.Block;
import club.heiqi.qz_architect.blueprint.adapter.ContentRelations;
import club.heiqi.qz_architect.blueprint.adapter.ConversionResult;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.StateValue;
import club.heiqi.qz_architect.blueprint.model.StateValue.Direction;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.integration.minecraft.ResolvedBlockState;

/**
 * 原版显式语义族的公共严格边界。
 *
 * <p>metadata 只在捕获输入、族内部编码与平台恢复输出出现；持久状态必须先通过 {@link VanillaBlockStateEncoding#SCHEMA} 校验，
 * 并由 {@code semanticMetadata} 得到完整、无残余位的合法值。捕获还会把命名状态重新编码一次，
 * 要求 metadata 原样往返，借此拒绝“声明了合法位却命名不出语义”的残余位与别名。</p>
 */
abstract class MetadataStateFamily implements VanillaStateRule {
    protected abstract int map(ContentId id, int metadata, OrthogonalTransform transform);

    @Override public final club.heiqi.qz_architect.blueprint.model.ConversionResult<BlueprintState> capture(
        ContentId id, int metadata) {
        if (id == null) {
            return club.heiqi.qz_architect.blueprint.model.ConversionResult.unsupported("缺少原版内容身份");
        }
        if (!"minecraft".equals(id.getNamespace())) {
            return club.heiqi.qz_architect.blueprint.model.ConversionResult.unsupported(
                "非原版内容不能由原版状态族声明: " + id);
        }
        if (metadata < 0 || metadata > 15) {
            return club.heiqi.qz_architect.blueprint.model.ConversionResult.unsupported(
                "metadata 超出 1.7.10 原版状态域: " + metadata);
        }
        club.heiqi.qz_architect.blueprint.model.ConversionResult<BlueprintState> captured = captureState(id, metadata);
        if (captured.kind() != club.heiqi.qz_architect.blueprint.model.ConversionResult.Kind.SUPPORTED) {
            return captured;
        }
        try {
            if (metadata(captured.value()) != metadata) {
                return club.heiqi.qz_architect.blueprint.model.ConversionResult.unsupported(
                    "原版 metadata 含无法命名的残余位或别名: " + id + ":" + metadata);
            }
        } catch (IOException exception) {
            return club.heiqi.qz_architect.blueprint.model.ConversionResult.unsupported(
                "原版 metadata 无法稳定命名: " + id + ":" + metadata + "（" + exception.getMessage() + "）");
        }
        return captured;
    }

    /** 子族必须把可观察位全部翻译为命名属性；未知剩余位直接拒绝。 */
    protected club.heiqi.qz_architect.blueprint.model.ConversionResult<BlueprintState> captureState(
        ContentId id, int metadata) {
        return club.heiqi.qz_architect.blueprint.model.ConversionResult.unsupported(
            "原版状态族没有完整显式语义: " + id + ":" + metadata);
    }

    /**
     * 从显式属性恢复捕获边界的 metadata。
     *
     * <p>每个子族必须同时校验属性数量、类型、值域与互斥关系；返回 -1 表示不是该身份的唯一合法状态。</p>
     */
    protected int semanticMetadata(BlueprintState state) { return -1; }

    @Override public final int metadata(BlueprintState state) throws IOException {
        if (state == null || state.isEmpty()) {
            throw new IOException("缺少原版显式状态，请重新捕获蓝图");
        }
        if (!VanillaBlockStateEncoding.SCHEMA.equals(state.getSchema())) {
            throw new IOException("原版状态格式不受支持，请重新捕获蓝图: " + state.getSchema());
        }
        if (!"minecraft".equals(state.getType().getNamespace())) {
            throw new IOException("非原版内容不能由原版状态族解析: " + state.getType());
        }
        int metadata = semanticMetadata(state);
        if (metadata < 0 || metadata > 15) {
            throw new IOException("原版命名属性不完整、含额外属性或值域非法，请重新捕获蓝图: " + state.getType());
        }
        club.heiqi.qz_architect.blueprint.model.ConversionResult<BlueprintState> canonical = captureState(state.getType(), metadata);
        if (canonical.kind() != club.heiqi.qz_architect.blueprint.model.ConversionResult.Kind.SUPPORTED) {
            throw new IOException("原版命名属性无法重新编码，请重新捕获蓝图: " + state.getType()
                + "（" + canonical.diagnostic() + "）");
        }
        if (!state.equals(canonical.value())) {
            throw new IOException("原版命名属性不是该状态的完整最小集合，请重新捕获蓝图: " + state.getType());
        }
        return metadata;
    }

    @Override public final ConversionResult<BlueprintState> transform(BlueprintState state, OrthogonalTransform transform)
        throws IOException {
        if (state == null || state.isEmpty()) {
            return ConversionResult.unsupported("缺少原版显式状态，请重新捕获蓝图");
        }
        if (!VanillaBlockStateEncoding.SCHEMA.equals(state.getSchema())) {
            return ConversionResult.unsupported("原版状态格式不受支持，请重新捕获蓝图: " + state.getSchema());
        }
        int metadata;
        try {
            metadata = metadata(state);
        } catch (IOException exception) {
            return ConversionResult.unsupported(exception.getMessage());
        }
        int mapped = map(state.getType(), metadata, transform);
        if (mapped < 0 || mapped > 15) {
            return ConversionResult.unsupported("原版状态或目标姿态不可表达: " + state.getType() + ":" + metadata);
        }
        club.heiqi.qz_architect.blueprint.model.ConversionResult<BlueprintState> recaptured =
            capture(state.getType(), mapped);
        switch (recaptured.kind()) {
            case SUPPORTED:
                return ConversionResult.supported(recaptured.value());
            case UNCLAIMED:
                return ConversionResult.unclaimed();
            case FAILED:
                return ConversionResult.failed(recaptured.cause());
            case UNSUPPORTED:
            case LOSSY:
            default:
                return ConversionResult.unsupported("原版状态或目标姿态不可表达: " + state.getType() + ":" + metadata
                    + "（" + recaptured.diagnostic() + "）");
        }
    }

    /**
     * 只做平台观察编码，不授予施工资格。
     *
     * <p>运行中的触发位、处于活动状态的压力板等“可捕获但施工不可达”的判定属于施工准备阶段，
     * 不能在这里拒绝合法观察状态。</p>
     */
    @Override public final ConversionResult<ResolvedBlockState> resolve(BlueprintState state, Block block) throws IOException {
        if (state == null || state.isEmpty()) {
            return ConversionResult.unsupported("缺少原版显式状态，请重新捕获蓝图");
        }
        if (!VanillaBlockStateEncoding.SCHEMA.equals(state.getSchema())) {
            return ConversionResult.unsupported("原版状态格式不受支持，请重新捕获蓝图: " + state.getSchema());
        }
        return ConversionResult.supported(new ResolvedBlockState(block, metadata(state)));
    }

    @Override public final int[] legalMetadata(ContentId id) {
        int[] legal = new int[16];
        int count = 0;
        for (int metadata = 0; metadata < 16; metadata++) {
            if (capture(id, metadata).kind() == club.heiqi.qz_architect.blueprint.model.ConversionResult.Kind.SUPPORTED) {
                legal[count++] = metadata;
            }
        }
        return Arrays.copyOf(legal, count);
    }

    /** 施工可达性策略由后续施工准备消费；观察解析不再调用它。 */
    protected String restorationProblem(ContentId id, int metadata) { return null; }

    @Override public ContentRelations relations() { return VanillaContentDefinition.SINGLE; }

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
        for (int i = 0; i < state.getPropertyCount(); i++) {
            if (key.equals(state.getPropertyKey(i))) return state.getPropertyValue(i);
        }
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
