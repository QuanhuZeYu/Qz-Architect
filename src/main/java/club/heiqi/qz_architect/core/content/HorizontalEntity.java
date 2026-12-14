package club.heiqi.qz_architect.core.content;

import java.io.IOException;

import club.heiqi.qz_architect.core.space.EntityPose;
import club.heiqi.qz_architect.core.space.SpatialState;
import club.heiqi.qz_architect.core.space.SpatialTransform;

/** 只声明水平航向的实体：位置遵循连续点变换，姿态由前向重建，不接受有倾角的来源。 */
public interface HorizontalEntity extends ContentSemantics.Capability {

    @Override
    default SemanticValue transform(ContentSemantics context, String identity, SemanticValue state,
        SpatialTransform transform) throws IOException {
        if (!"up".equals(SpatialState.direction("up", transform))) return null;
        return projectPose(state, transform);
    }

    @Override
    default SemanticValue fitOrientation(ContentSemantics context, String identity, SemanticValue source,
        SpatialTransform transform, SemanticValue exact) throws IOException {
        return exact == null ? projectPose(source, transform) : null;
    }

    static SemanticValue projectPose(SemanticValue source, SpatialTransform transform) throws IOException {
        SemanticValue target = placedPose(SemanticFields.get(source, "pose"), transform);
        return target == null ? null : SemanticFields.with(source, "pose", target);
    }

    static SemanticValue placedPose(SemanticValue pose, SpatialTransform transform) throws IOException {
        try {
            EntityPose.horizontalHeading(pose);
        } catch (IOException invalidSource) {
            return null;
        }
        double[] point = EntityPose.position(pose);
        double[] forward = EntityPose.forward(pose);
        point = transform.point(point[0], point[1], point[2]);
        forward = transform.uprightOrientation().direction(forward[0], forward[1], forward[2]);
        float yaw = (float) Math.toDegrees(Math.atan2(-forward[0], forward[2]));
        return EntityPose.from(point[0], point[1], point[2], yaw, 0);
    }
}
