package club.heiqi.qz_architect.content;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import club.heiqi.qz_architect.content.gregtech.GregTechContracts;
import club.heiqi.qz_architect.content.malisisdoors.MalisisDoorsContracts;
import club.heiqi.qz_architect.content.malisisdoors.MalisisDoorsContracts.Definition;
import club.heiqi.qz_architect.content.malisisdoors.MalisisDoorsContracts.Family;
import club.heiqi.qz_architect.content.malisisdoors.MalisisDoorsState;
import club.heiqi.qz_architect.content.vanilla.VanillaMaterialSemantics;
import club.heiqi.qz_architect.content.vanilla.VanillaSpatialContracts;
import club.heiqi.qz_architect.content.vanilla.VanillaSpatialState;
import club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation;
import club.heiqi.qz_architect.core.construction.ConstructionData.Material;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.ContentSemantics;
import club.heiqi.qz_architect.core.content.SemanticFields;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.space.SpatialTransform;

/** 内容规则随 Qz 核心加载，原模组的存在性只约束宿主输出能力。 */
public final class BuiltinContentSemantics {

    private BuiltinContentSemantics() {}

    public static void install() {
        club.heiqi.qz_architect.content.vanilla.VanillaPlaceableEntities.install();
        club.heiqi.qz_architect.content.vanilla.VanillaVehicles.install();
        club.heiqi.qz_architect.content.etfuturum.EtFuturumBoats.install();
        ContentSemantics.Capability capability = new ContentSemantics.Capability() {

            @Override
            public club.heiqi.qz_architect.core.construction.ConstructionData.Neighborhood neighborhood(
                Interpretation content) {
                return club.heiqi.qz_architect.content.vanilla.VanillaChestNeighborhood.forContent(content);
            }

            @Override
            public Interpretation interpret(ContentRecord record) throws IOException {
                return resolve(record);
            }

            @Override
            public SemanticValue transform(ContentSemantics context, String identity, SemanticValue state,
                SpatialTransform transform) throws IOException {
                state = defaults(identity, state);
                SemanticValue next = MalisisDoorsContracts.contract(identity) == null
                    ? VanillaSpatialState.transform(state, transform)
                    : MalisisDoorsState.transform(identity, state, transform);
                if (next != null && SemanticFields.get(state, "main_facing") != null) {
                    String facing = VanillaSpatialState.direction(SemanticFields.text(state, "main_facing"), transform);
                    if (facing != null) next = SemanticFields.with(next, "main_facing", SemanticValue.text(facing));
                }
                if (next != null && SemanticFields.get(state, "skull_rotation") != null) {
                    SemanticValue heading = VanillaSpatialState.transform(
                        SemanticValue.properties(
                            SemanticValue.property(
                                "heading_half_degrees",
                                SemanticValue.intValue(SemanticFields.integer(state, "skull_rotation", 0) * 45))),
                        transform);
                    if (heading == null) return null;
                    next = SemanticFields.with(
                        next,
                        "skull_rotation",
                        SemanticValue.intValue(
                            (int) (SemanticFields.get(heading, "heading_half_degrees")
                                .bits() / 45)));
                }
                SemanticValue directions = SemanticFields.get(state, "directions");
                if (next != null && directions != null) {
                    List<SemanticValue> values = new ArrayList<>();
                    for (SemanticValue entry : directions.list()) {
                        String face = VanillaSpatialState.direction(SemanticFields.text(entry, "facing"), transform);
                        if (face == null) throw new IOException("正式方向集合含未知方向");
                        values.add(SemanticFields.with(entry, "facing", SemanticValue.text(face)));
                    }
                    next = SemanticFields.with(next, "directions", SemanticValue.list(values));
                }
                SemanticValue sourceRelations = SemanticFields.get(state, "relations"),
                    main = SemanticFields.get(sourceRelations, "main");
                if (next != null && main != null && SemanticFields.get(main, "state") != null) {
                    SemanticValue targetMain = context.transformState(
                        SemanticFields.text(main, "identity"),
                        SemanticFields.get(main, "state"),
                        transform);
                    if (targetMain == null) return null;
                    next = SemanticFields.with(
                        next,
                        "relations",
                        SemanticFields.with(sourceRelations, "main", SemanticFields.with(main, "state", targetMain)));
                }
                if (next != null && SemanticFields.get(state, "structure") != null) next = SemanticFields.with(
                    next,
                    "structure",
                    club.heiqi.qz_architect.content.malisisdoors.MalisisDoorsStructure
                        .transform(SemanticFields.get(state, "structure"), transform));
                if (next != null) for (Map.Entry<String, SemanticValue> field : state.propertyValues()
                    .entrySet())
                    if (field.getKey()
                        .startsWith("material_")
                        || field.getKey()
                            .startsWith("moving_")) {
                                String nestedIdentity = SemanticFields.text(field.getValue(), "identity");
                                SemanticValue nestedState = SemanticFields.get(field.getValue(), "state");
                                if (nestedIdentity == null || nestedState == null) continue;
                                SemanticValue nested = context.transformState(nestedIdentity, nestedState, transform);
                                if (nested == null) {
                                    List<SemanticValue> basis = new ArrayList<>();
                                    for (int axis : transform.basis()) basis.add(SemanticValue.intValue(axis));
                                    nested = SemanticFields.with(nestedState, "local_basis", SemanticValue.list(basis));
                                }
                                next = SemanticFields
                                    .with(next, field.getKey(), SemanticFields.with(field.getValue(), "state", nested));
                            }
                return next;
            }
        };
        for (String identity : VanillaSpatialContracts.identities()
            .keySet()) ContentSemantics.register(identity, "qz:vanilla", null, capability);
        for (Definition definition : MalisisDoorsContracts.definitions())
            if (!definition.contract.startsWith("minecraft:"))
                ContentSemantics.register(definition.contract, "qz:malisisdoors", null, capability);
        ContentSemantics.register(GregTechContracts.BASIC_MACHINE, "qz:gregtech", null, capability);
    }

    /** 旧正式记录允许省略缺省字段；解释时显式化，保证目标与宿主观察共享比较语义。 */
    private static SemanticValue defaults(String identity, SemanticValue state) {
        state = club.heiqi.qz_architect.content.vanilla.VanillaChestNames.normalize(identity, state);
        VanillaSpatialContracts.Kind kind = VanillaSpatialContracts.kind(identity);
        if (kind == null || state == null || state.type != SemanticValue.Type.PROPERTIES) return state;
        boolean isotropic = kind == VanillaSpatialContracts.Kind.ISOTROPIC;
        boolean upright = kind == VanillaSpatialContracts.Kind.UPRIGHT || kind == VanillaSpatialContracts.Kind.CONNECTED
            || kind == VanillaSpatialContracts.Kind.FIXED;
        if ((isotropic || upright) && SemanticFields.get(state, "variant") == null)
            state = SemanticFields.with(state, "variant", SemanticValue.intValue(0));
        if ((upright || (identity.equals("minecraft:dirt") && SemanticFields.integer(state, "variant", 0) == 2))
            && SemanticFields.get(state, "up") == null)
            state = SemanticFields.with(state, "up", SemanticValue.text("up"));
        if (identity.equals("minecraft:beacon"))
            state = club.heiqi.qz_architect.content.vanilla.VanillaBeaconEffects.defaults(state);
        if (club.heiqi.qz_architect.content.vanilla.VanillaSignText.sign(identity))
            state = club.heiqi.qz_architect.content.vanilla.VanillaSignText.normalize(state);
        if (SemanticFields.get(state, "block_entity") == null)
            state = SemanticFields.with(state, "block_entity", SemanticValue.bool(VanillaSpatialContracts.blockEntity(identity)));
        return state;
    }

    private static Interpretation resolve(ContentRecord record) throws IOException {
        SemanticValue state = defaults(record.contract, record.value);
        Definition definition = MalisisDoorsContracts.contract(record.contract);
        List<Material> materials = new ArrayList<>(), returned = new ArrayList<>();
        boolean dependent = false;
        String problem = "";
        int[] companion;
        if (definition != null) {
            companion = MalisisDoorsState.companionOffset(record.contract, state);
            if (!"upper".equals(SemanticFields.text(state, "role"))) {
                String identity = definition.family == Family.DOOR
                    ? (definition.identity.startsWith("minecraft:") ? definition.identity
                        : "malisisdoors:item." + definition.identity.substring("malisisdoors:".length()))
                    : definition.identity;
                materials.add(new Material(identity, 0, 1));
            }
            dependent = definition.family == Family.COLLISION;
            if (definition.family == Family.CUSTOM_DOOR || definition.family == Family.BIG_DOOR
                || definition.family == Family.GARAGE
                || definition.family == Family.MIXED
                || definition.family == Family.VANISHING
                || definition.family == Family.FORCEFIELD) problem = "该组成的生存安装需要专用能力";
        } else if (record.contract.equals(GregTechContracts.BASIC_MACHINE)) {
            companion = null;
            String machine = SemanticFields.text(state, "machine");
            if (machine != null) materials.add(new Material("gregtech:machine/" + machine, 0, 1));
            problem = club.heiqi.qz_architect.content.gregtech.GregTechMachines.problem(state);
        } else {
            companion = VanillaSpatialState.companionOffset(record.contract, state);
            VanillaMaterialSemantics.Requirements requirements = VanillaMaterialSemantics
                .resolve(record.contract, state);
            materials.addAll(requirements.materials);
            returned.addAll(requirements.returned);
            dependent = requirements.dependent;
            problem = requirements.problem;
        }
        String gap = SemanticFields.text(state, "semantic_gap");
        boolean complete = gap == null;
        if (gap != null) problem = gap;
        SemanticValue relations = SemanticFields.get(state, "relations");
        if (relations == null) relations = SemanticValue.properties();
        boolean tile = SemanticFields.get(state, "block_entity") != null ? SemanticFields.flag(state, "block_entity")
            : VanillaSpatialContracts.blockEntity(record.contract);
        return new Interpretation(
            record.contract,
            state,
            tile,
            materials,
            returned,
            SemanticFields.text(state, "role"),
            companion,
            dependent,
            problem,
            state,
            new int[] { 1, 2, 3 },
            ContentSemantics.components(record),
            relations,
            complete);
    }
}
