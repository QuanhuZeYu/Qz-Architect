package club.heiqi.qz_architect.content.vanilla;

import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.ContentSemantics;
import club.heiqi.qz_architect.core.content.SemanticFields;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.construction.ConstructionData;
import club.heiqi.qz_architect.core.space.EntityPose;
import club.heiqi.qz_architect.core.space.SpatialTransform;

/** 生存车辆的静止装配语义；速度、燃料推力、引信及冷却由目标世界运行，不从来源恢复。 */
public final class VanillaVehicles implements ContentSemantics.Capability {
    public static final String BOAT = "minecraft:boat", RIDEABLE = "minecraft:minecart", CHEST = "minecraft:chest_minecart",
        FURNACE = "minecraft:furnace_minecart", TNT = "minecraft:tnt_minecart", HOPPER = "minecraft:hopper_minecart";
    public static final List<String> IDENTITIES = Collections.unmodifiableList(Arrays.asList(BOAT, RIDEABLE, CHEST, FURNACE, TNT, HOPPER));

    public static void install() {
        VanillaVehicles capability = new VanillaVehicles();
        for (String identity : IDENTITIES) ContentSemantics.register(identity, "qz:vanilla_vehicle", null, capability);
    }

    public static int slots(String identity) { return CHEST.equals(identity) ? 27 : HOPPER.equals(identity) ? 5 : 0; }

    @Override public ConstructionData.Interpretation interpret(ContentRecord record) throws IOException {
        SemanticValue state = SemanticFields.get(record.value, "data");
        if (state == null) state = record.value;
        state = SemanticFields.with(SemanticFields.without(state, "source"), "pose", EntityPose.fromRecord(record.value));
        String problem = SemanticFields.text(state, "semantic_gap");
        for (String field : state.propertyValues().keySet())
            if (!Arrays.asList("pose", "name", "inventory", "semantic_gap").contains(field)) problem = "车辆存在尚未解释的正式字段：" + field;
        if (SemanticFields.get(state, "name") != null && (BOAT.equals(record.contract) || SemanticFields.text(state, "name") == null))
            problem = "车辆命名状态无法通过生存物品安装";
        if ("".equals(SemanticFields.text(state, "name"))) state = SemanticFields.without(state, "name");
        SemanticValue inventory = SemanticFields.get(state, "inventory");
        if (slots(record.contract) != 0 && (inventory == null || SemanticFields.integer(inventory, "slots", -1) != slots(record.contract)))
            problem = "车辆目标库存槽数不完整";
        if (slots(record.contract) == 0 && inventory != null) problem = "该车辆没有装载库存";
        return new ConstructionData.Interpretation(record.contract, state, false,
            Collections.singletonList(new ConstructionData.Material(record.contract, 0, 1)), Collections.emptyList(), "", null,
            false, problem, state, new int[] { 1, 2, 3 }, Collections.emptyList(), SemanticValue.properties(), problem == null);
    }

    /** 输入轴需要精确可编码，避免identity变换吞掉微小roll或pitch。 */
    public static float heading(SemanticValue pose) throws IOException {
        float[] angles = EntityPose.yawPitch(pose);
        if (angles == null || angles[1] != 0 || !VanillaPlaceableEntities.sameOrientation(pose, EntityPose.from(0, 0, 0, angles[0], 0)))
            throw new IOException("车辆仅支持可精确表达的水平静止姿态");
        return angles[0];
    }

    @Override public SemanticValue transform(ContentSemantics context, String identity, SemanticValue state, SpatialTransform transform) throws IOException {
        SemanticValue pose = SemanticFields.get(state, "pose");
        try { heading(pose); } catch (IOException unsupported) { return null; }
        double[] up = transform.direction(0, 1, 0);
        if (up[0] != 0 || up[1] != 1 || up[2] != 0) return null;
        double[] point = EntityPose.position(pose), forward = EntityPose.forward(pose);
        point = transform.point(point[0], point[1], point[2]);
        forward = transform.direction(forward[0], forward[1], forward[2]);
        float yaw = (float) Math.toDegrees(Math.atan2(-forward[0], forward[2]));
        return SemanticFields.with(state, "pose", EntityPose.from(point[0], point[1], point[2], yaw, 0));
    }
}
