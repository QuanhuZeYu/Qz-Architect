package club.heiqi.qz_architect.content.etfuturum;

import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;

import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.ContentSemantics;
import club.heiqi.qz_architect.core.content.SemanticFields;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.construction.ConstructionData;
import club.heiqi.qz_architect.core.space.EntityPose;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.content.vanilla.VanillaVehicles;

/** 空双座船是一个内容目标；派生座位属于宿主实现，任意乘员关系不在本合同内。 */
public final class EtFuturumBoats implements ContentSemantics.Capability {
    public static final String BOAT = "etfuturum:boat";

    public static void install() { ContentSemantics.register(BOAT, "qz:etfuturum_boat", null, new EtFuturumBoats()); }

    @Override public ConstructionData.Interpretation interpret(ContentRecord record) throws IOException {
        SemanticValue state = SemanticFields.get(record.value, "data");
        if (state == null) state = record.value;
        state = SemanticFields.with(SemanticFields.without(state, "source"), "pose", EntityPose.fromRecord(record.value));
        String problem = SemanticFields.text(state, "semantic_gap");
        for (String key : state.propertyValues().keySet())
            if (!Arrays.asList("pose", "wood_domain", "wood_type", "passenger_seat", "semantic_gap").contains(key))
                problem = "双座船存在未解释的正式字段：" + key;
        if (!"minecraft".equals(SemanticFields.text(state, "wood_domain")) || !"oak".equals(SemanticFields.text(state, "wood_type"))
            || !SemanticValue.bool(true).equals(SemanticFields.get(state, "passenger_seat"))) problem = "双座船构型尚未声明生存安装能力";
        try { VanillaVehicles.heading(SemanticFields.get(state, "pose")); }
        catch (IOException unsupported) { problem = unsupported.getMessage(); }
        return new ConstructionData.Interpretation(BOAT, state, false,
            Collections.singletonList(new ConstructionData.Material("minecraft:boat", 0, 1)), Collections.emptyList(), "", null,
            false, problem, state, new int[] { 1, 2, 3 }, Collections.emptyList(), SemanticValue.properties(), problem == null);
    }

    @Override public SemanticValue transform(ContentSemantics context, String identity, SemanticValue state, SpatialTransform transform) throws IOException {
        return new VanillaVehicles().transform(context, identity, state, transform);
    }
}
