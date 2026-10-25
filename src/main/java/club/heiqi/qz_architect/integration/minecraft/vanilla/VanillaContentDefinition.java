package club.heiqi.qz_architect.integration.minecraft.vanilla;

import java.io.IOException;
import java.util.Objects;
import net.minecraft.block.Block;
import club.heiqi.qz_architect.blueprint.adapter.ContentRelations;
import club.heiqi.qz_architect.blueprint.adapter.ConversionResult;
import club.heiqi.qz_architect.blueprint.model.BlueprintContent;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.RelativeOffset;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.integration.minecraft.MinecraftContentCapabilities;
import club.heiqi.qz_architect.integration.minecraft.ResolvedBlockState;

/** 一个原版身份的一组能力；捕获忠实存储，不等同于承诺所有状态可恢复。 */
public final class VanillaContentDefinition {
    private final ContentId id;
    private final Block block;
    private final VanillaStateRule states;
    private final VanillaComponentRule components;
    private final MinecraftContentCapabilities.Cost cost;
    private final MinecraftContentCapabilities.Classify classify;
    public VanillaContentDefinition(ContentId id, Block block, VanillaStateRule states, VanillaComponentRule components,
        MinecraftContentCapabilities.Cost cost, MinecraftContentCapabilities.Classify classify) {
        this.id = Objects.requireNonNull(id, "id");
        this.block = Objects.requireNonNull(block, "block");
        this.states = Objects.requireNonNull(states, "states");
        this.components = Objects.requireNonNull(components, "components");
        this.cost = Objects.requireNonNull(cost, "cost");
        this.classify = Objects.requireNonNull(classify, "classify");
    }
    public ContentId id() { return id; }
    public Block block() { return block; }
    public VanillaStateRule states() { return states; }
    public VanillaComponentRule components() { return components; }
    public MinecraftContentCapabilities.Cost cost() { return cost; }
    public MinecraftContentCapabilities.Classify classify() { return classify; }
    public club.heiqi.qz_architect.blueprint.model.ConversionResult<BlueprintContent> capture(ResolvedBlockState observed, ComponentData[] data) {
        if (observed.getBlock() != block) throw new IllegalArgumentException("Observed block differs from bound vanilla identity");
        club.heiqi.qz_architect.blueprint.model.ConversionResult<BlueprintState> state = states.capture(id, observed.getMetadata());
        switch (state.kind()) {
            case SUPPORTED:
                return club.heiqi.qz_architect.blueprint.model.ConversionResult.supported(new BlueprintContent(state.value(), data));
            case UNCLAIMED:
                return club.heiqi.qz_architect.blueprint.model.ConversionResult.unclaimed();
            case UNSUPPORTED:
                // @1 的唯一路径：声明域与可命名域必须同源。状态族拒绝说明该 metadata 不在本身份
                // 完整命名域内，不能再退回裸 metadata 保存；旧 @0 蓝图由 RESOLVE/TRANSFORM 能力缺失
                // 提示重新捕获。
                return club.heiqi.qz_architect.blueprint.model.ConversionResult.unsupported(state.diagnostic());
            case FAILED:
                return club.heiqi.qz_architect.blueprint.model.ConversionResult.failed(state.cause());
            case LOSSY:
                return club.heiqi.qz_architect.blueprint.model.ConversionResult.lossy(
                    new BlueprintContent(state.value(), data), state.losses(), state.diagnostic());
            default:
                throw new IllegalArgumentException("Unknown conversion result: " + state.kind());
        }
    }
    public ConversionResult<ResolvedBlockState> resolve(BlueprintState state) throws IOException {
        if (!id.equals(state.getType())) return ConversionResult.unsupported("Content differs from bound vanilla identity");
        return states.resolve(state, block);
    }
    /** 最小组缺省为空；支撑与邻接不隐式扩大装配单元。 */
    public static final ContentRelations SINGLE = new ContentRelations() {
        public RelativeOffset partner(BlueprintContent content) { return null; }
        public RelativeOffset groupPartner(BlueprintContent content) { return null; }
        public boolean compatible(BlueprintContent first, BlueprintContent second) { return false; }
        public boolean canonicalAnchor(BlueprintContent content) { return true; }
    };
    static VanillaContentDefinition withStates(ContentId id, Block block, VanillaStateRule states, VanillaMaterialRules materials,
        club.heiqi.qz_architect.integration.minecraft.MinecraftTileEntityDataAdapter trusted) {
        return new VanillaContentDefinition(id, block, states, VanillaTileEntityRules.forBlock(id, trusted),
            (source, resolved) -> materials.price(source, resolved, states), (source, resolved) -> VanillaTileEntityRules.isContainer(id));
    }

}
