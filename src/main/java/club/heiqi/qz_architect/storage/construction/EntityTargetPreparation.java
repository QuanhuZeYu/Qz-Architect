package club.heiqi.qz_architect.storage.construction;

import java.io.IOException;
import java.util.Collections;
import java.util.Arrays;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.SemanticFields;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.construction.ConstructionData;
import club.heiqi.qz_architect.core.space.EntityPose;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.core.storage.ContentReader;

/** 实体独立身份准备；用来源空间索引有界裁定重复目标，不积累整图UUID或位置集合。 */
public final class EntityTargetPreparation {
    private EntityTargetPreparation() {}
    public static ConstructionData.Target prepare(ContentReader reader, ContentRecord record,
        ConstructionData.Interpreter interpreter, SpatialTransform transform) throws IOException {
        double[] local = EntityPose.position(EntityPose.fromRecord(record.value));
        ConstructionData.Interpretation value = interpreter.interpret(record, transform);
        final ConstructionData.Interpretation expected = value;
        boolean[] duplicate = { false };
        boolean complete = reader.readEntitiesUntil(local[0] - .001, local[1] - .001, local[2] - .001,
            local[0] + .001, local[1] + .001, local[2] + .001, 64, 256, other -> {
                if (other.ref.id >= record.ref.id) return true;
                double[] point = EntityPose.position(EntityPose.fromRecord(other.value));
                if (!Arrays.equals(local, point)) return true;
                ConstructionData.Interpretation previous = interpreter.interpret(other, transform);
                if (previous.identity.equals(expected.identity) && previous.comparisonState().equals(expected.comparisonState())) duplicate[0] = true;
                return true;
            });
        if (duplicate[0] || !complete) {
            String problem = duplicate[0] ? "同一实体目标重复，保留现场且不共享现场满足" : "实体唯一匹配的局部索引超过有界额度";
            value = new ConstructionData.Interpretation(value.identity, value.state, false, value.materials, value.returned,
                value.role, null, false, problem, value.localState, value.localBasis(), value.components, value.relations, false);
        }
        return new ConstructionData.Target((long) Math.floor(local[0]), (long) Math.floor(local[1]), (long) Math.floor(local[2]),
            record.ref, record, Collections.emptyList(), Math.addExact(record.value.memoryBytes(), value.memoryBytes()), value);
    }
}
