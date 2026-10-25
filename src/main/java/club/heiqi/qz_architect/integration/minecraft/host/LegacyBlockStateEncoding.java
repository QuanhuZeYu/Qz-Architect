package club.heiqi.qz_architect.integration.minecraft.host;

import java.util.Objects;

import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.StateValue;
import club.heiqi.qz_architect.blueprint.model.SchemaRef;

/** 非原版宿主的未解释 metadata 格式；原版使用独立的内容族定义。 */
public final class LegacyBlockStateEncoding {

    /** Minecraft 1.7.10 宿主状态格式；版本标识属性含义，不是 QZBP wire 版本。 */
    public static final SchemaRef SCHEMA =
        new SchemaRef(ContentId.parse("qz_architect:minecraft_1_7_10_block_state"), 0);

    public static final ContentId LEGACY_METADATA = ContentId.parse("qz_architect:legacy_metadata");
    public static final ContentId ORIENTATION_OPAQUE = ContentId.parse("qz_architect:orientation_opaque");
    /**
     * GTNH 2.9 的 EndlessIDs 用 M1Low(4 位) + M1High(4 位) + M2(8 位) 组合平台 metadata；
     * 依据其 1.7.4 的 {@code ExtendedBlockStorageMixin.func_76665_b}（原版 getExtBlockMetadata）
     * 实际返回 0..65535，原版 4 位域不再是本格式的上限。
     *
     * <p>非原版宿主仍是无语义 opaque：这里保留原始值，交给放置侧在真实平台上判断是否可写；
     * 不能在捕获阶段把整份蓝图判死。该上限同时由 {@code LegacyBlockStateAdapter.resolve} 使用。</p>
     */
    public static final int MAX_OPAQUE_METADATA = 0xFFFF;
    private LegacyBlockStateEncoding() {}

    public static BlueprintState opaque(ContentId blockId, int metadata) {
        Objects.requireNonNull(blockId, "blockId");
        if (metadata < 0 || metadata > MAX_OPAQUE_METADATA) {
            throw new IllegalArgumentException("Legacy block metadata must be between 0 and " + MAX_OPAQUE_METADATA);
        }
        return BlueprintState.content(
            SCHEMA,
            blockId,
            new ContentId[] { LEGACY_METADATA, ORIENTATION_OPAQUE },
            new StateValue[] { StateValue.integer(metadata), StateValue.booleanValue(true) });
    }

}
