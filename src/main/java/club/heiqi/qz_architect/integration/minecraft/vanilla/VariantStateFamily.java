package club.heiqi.qz_architect.integration.minecraft.vanilla;

import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.StateValue;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;

/**
 * 纯变体状态族：metadata 与具名 variant token 严格双向。
 *
 * <p>变体顺序全部对照 {@code build/rfg/minecraft-src} 的原版 Block 类确认，不按记忆重排。该族只用于
 * metadata 全部含义都是“颜色/材质/种类”的身份；任何运行位、方向、成长或持久位必须交给其它族，
 * 不能压成 variant。</p>
 */
public final class VariantStateFamily extends MetadataStateFamily {
    private static final Map<ContentId, VanillaStateRule> RULES = rules();
    private final ContentId id;
    private final Map<Integer, String> variants;
    private final Map<String, Integer> reverse;

    public VariantStateFamily(ContentId id, Map<Integer, String> variants) {
        if (id == null || !"minecraft".equals(id.getNamespace())) {
            throw new IllegalArgumentException("变体族只接受原版身份: " + id);
        }
        if (variants == null || variants.isEmpty()) {
            throw new IllegalArgumentException("变体表不能为空: " + id);
        }
        Map<Integer, String> copy = new LinkedHashMap<>();
        Map<String, Integer> inverse = new HashMap<>();
        for (Map.Entry<Integer, String> entry : variants.entrySet()) {
            Integer metadata = entry.getKey();
            String variant = entry.getValue();
            if (metadata == null || metadata.intValue() < 0 || metadata.intValue() > 15) {
                throw new IllegalArgumentException("变体 metadata 必须在 0..15: " + id + ":" + metadata);
            }
            if (variant == null || variant.isEmpty()) {
                throw new IllegalArgumentException("变体名不能为空: " + id + ":" + metadata);
            }
            if (copy.put(metadata, variant) != null) {
                throw new IllegalArgumentException("变体 metadata 重复: " + id + ":" + metadata);
            }
            if (inverse.put(variant, metadata) != null) {
                throw new IllegalArgumentException("变体名重复，无法双向: " + id + ":" + variant);
            }
        }
        this.id = id;
        this.variants = Collections.unmodifiableMap(copy);
        this.reverse = Collections.unmodifiableMap(inverse);
    }

    public static VanillaStateRule ruleFor(ContentId id) { return RULES.get(id); }

    @Override protected club.heiqi.qz_architect.blueprint.model.ConversionResult<BlueprintState> captureState(
        ContentId source, int metadata) {
        if (!id.equals(source)) {
            return club.heiqi.qz_architect.blueprint.model.ConversionResult.unsupported(
                "变体族未声明该身份: " + source);
        }
        String variant = variants.get(Integer.valueOf(metadata));
        if (variant == null) {
            return club.heiqi.qz_architect.blueprint.model.ConversionResult.unsupported(
                "变体 metadata 未在双向表中声明: " + source + ":" + metadata);
        }
        return club.heiqi.qz_architect.blueprint.model.ConversionResult.supported(
            semantic(id, new String[] { "variant" }, new StateValue[] { StateValue.token(variant) }));
    }

    @Override protected int semanticMetadata(BlueprintState state) {
        if (!id.equals(state.getType()) || state.getPropertyCount() != 1) return -1;
        String variant = token(state, "variant");
        Integer metadata = variant == null ? null : reverse.get(variant);
        return metadata == null ? -1 : metadata.intValue();
    }

    @Override protected int map(ContentId source, int metadata, OrthogonalTransform transform) {
        return id.equals(source) && variants.containsKey(Integer.valueOf(metadata)) ? metadata : -1;
    }

    private static Map<ContentId, VanillaStateRule> rules() {
        Map<ContentId, VanillaStateRule> result = new HashMap<>();
        // BlockWood.field_150096_a（metadata 0..5）。
        add(result, "planks", table(0, "oak", 1, "spruce", 2, "birch", 3, "jungle", 4, "acacia", 5, "big_oak"));
        // BlockDirt.field_150009_a = {"default","default","podzol"}。1 是原版仍接受的 legacy 别名，
        // 为保持双向且不丢原始 metadata，单独命名为 default_1；0/2 是正常生成与创造页状态。
        add(result, "dirt", table(0, "default", 1, "default_1", 2, "podzol"));
        // BlockSand.field_149838_a。
        add(result, "sand", table(0, "default", 1, "red"));
        // BlockSandStone.field_150157_a。
        add(result, "sandstone", table(0, "default", 1, "chiseled", 2, "smooth"));
        // BlockStoneBrick.field_150142_a。
        add(result, "stonebrick", table(0, "default", 1, "mossy", 2, "cracked", 3, "chiseled"));
        // BlockColored / BlockStainedGlass / BlockCarpet 的元数据 0..15 都按 ~meta & 15 取 ItemDye.field_150921_b。
        add(result, "wool", colors());
        add(result, "stained_glass", colors());
        add(result, "stained_glass_pane", colors());
        add(result, "stained_hardened_clay", colors());
        add(result, "carpet", colors());
        // BlockFlower.field_149858_b / field_149859_a。
        add(result, "yellow_flower", table(0, "dandelion"));
        add(result, "red_flower", table(
            0, "poppy", 1, "blueOrchid", 2, "allium", 3, "houstonia", 4, "tulipRed",
            5, "tulipOrange", 6, "tulipWhite", 7, "tulipPink", 8, "oxeyeDaisy"));
        // BlockTallGrass.field_149871_a；规格 §4.2 指定这三个语义 token。
        add(result, "tallgrass", table(0, "dead_bush", 1, "grass", 2, "fern"));
        // BlockWall.field_150092_a。
        add(result, "cobblestone_wall", table(0, "normal", 1, "mossy"));
        // BlockSilverfish.field_150198_a。
        add(result, "monster_egg", table(
            0, "stone", 1, "cobble", 2, "brick", 3, "mossybrick", 4, "crackedbrick", 5, "chiseledbrick"));
        // 普通压力板只有未按下/按下两态；加权压力板的 0..15 信号强度由 GrowthStateFamily 独立表达。
        add(result, "stone_pressure_plate", table(0, "unpressed", 1, "pressed"));
        add(result, "wooden_pressure_plate", table(0, "unpressed", 1, "pressed"));
        // BlockCommandBlock 只使用 bit 0 表示受红石触发。
        add(result, "command_block", table(0, "unpowered", 1, "powered"));
        // BlockJukebox 的 0/1 表示是否有唱片。
        add(result, "jukebox", table(0, "empty", 1, "playing"));
        // BlockCauldron 的 0..3 是水位。
        add(result, "cauldron", table(0, "empty", 1, "level_1", 2, "level_2", 3, "level_3"));
        // BlockCake 的 0..6 是已吃口数。
        add(result, "cake", table(0, "bites_0", 1, "bites_1", 2, "bites_2", 3, "bites_3",
            4, "bites_4", 5, "bites_5", 6, "bites_6"));
        // BlockSnow 的 0..7 表示 1..8 层厚度。
        add(result, "snow_layer", table(0, "layers_1", 1, "layers_2", 2, "layers_3", 3, "layers_4",
            4, "layers_5", 5, "layers_6", 6, "layers_7", 7, "layers_8"));
        // BlockFlowerPot.createNewTileEntity 的 switch 只声明 0..13；>0 的具体花木载荷由 TileEntityFlowerPot
        // 的 Item/Data 组件保真，metadata 只表示渲染桶。14/15 不是该方块的原版合法状态。
        add(result, "flower_pot", table(
            0, "empty", 1, "red_flower", 2, "dandelion", 3, "oak_sapling", 4, "spruce_sapling",
            5, "birch_sapling", 6, "jungle_sapling", 7, "red_mushroom", 8, "brown_mushroom",
            9, "cactus", 10, "dead_bush", 11, "fern", 12, "acacia_sapling", 13, "big_oak_sapling"));
        return Collections.unmodifiableMap(result);
    }

    /** metadata 0..15 对应 BlockColored 的 ~meta & 15 颜色索引顺序。 */
    private static Map<Integer, String> colors() {
        String[] names = { "white", "orange", "magenta", "light_blue", "yellow", "lime", "pink", "gray",
            "silver", "cyan", "purple", "blue", "brown", "green", "red", "black" };
        Map<Integer, String> result = new LinkedHashMap<>();
        for (int metadata = 0; metadata < names.length; metadata++) result.put(Integer.valueOf(metadata), names[metadata]);
        return result;
    }

    private static Map<Integer, String> table(Object... pairs) {
        if (pairs.length % 2 != 0) throw new IllegalArgumentException("变体表必须成对");
        Map<Integer, String> result = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            result.put((Integer) pairs[i], (String) pairs[i + 1]);
        }
        return result;
    }

    private static void add(Map<ContentId, VanillaStateRule> result, String name, Map<Integer, String> variants) {
        ContentId id = ContentId.parse("minecraft:" + name);
        VanillaStateRule previous = result.put(id, new VariantStateFamily(id, variants));
        if (previous != null) throw new IllegalStateException("重复变体定义: " + id);
    }
}
