package club.heiqi.qz_architect.client.interaction;

import java.util.ArrayList;
import java.util.List;

import club.heiqi.qz_architect.blueprint.interaction.ProjectionEntity;
import club.heiqi.qz_architect.blueprint.interaction.ProjectionEntitySpace;
import club.heiqi.qz_architect.blueprint.placement.RegionBounds;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProjectionBox;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProjectionReadout;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.View;

/** 客户端同步边界：只消费已经过状态层水位屏障的有效清单，不参与原始消息新旧裁决。 */
public final class ClientProjectionEntities {
    private final ProjectionEntitySpace space = new ProjectionEntitySpace();
    private Object world;
    private View acceptedView;

    /** 世界身份与清单对象共同失效；相同快照让绘制及交互跳过实体翻译和集合分配。 */
    public void sync(Object nextWorld, View nextView) {
        if (nextWorld == null || nextView == null) {
            clear();
            return;
        }
        if (world == nextWorld && acceptedView == nextView) return;
        List<ProjectionEntity> entities = new ArrayList<>();
        for (ProjectionReadout row : nextView.getProjections()) {
            ProjectionBox box = row.getBox();
            if (box == null) continue;
            RegionBounds bounds = RegionBounds.at(box.getMinX(), box.getMinY(), box.getMinZ(),
                (long) box.getMaxX() - box.getMinX() + 1L,
                (long) box.getMaxY() - box.getMinY() + 1L,
                (long) box.getMaxZ() - box.getMinZ() + 1L);
            entities.add(new ProjectionEntity(row.getId(), row.getDimension(),
                row.getOriginX(), row.getOriginY(), row.getOriginZ(), bounds, row.getTransform(), row.getState()));
        }
        space.replace(entities);
        world = nextWorld;
        acceptedView = nextView;
    }

    public ProjectionEntitySpace space() { return space; }

    public void clear() {
        space.clear();
        world = null;
        acceptedView = null;
    }
}
