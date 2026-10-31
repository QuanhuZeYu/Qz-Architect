package club.heiqi.qz_architect.client;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;

import club.heiqi.qz_architect.client.appearance.AppearanceTransforms;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.ContentRegistry;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.space.SpatialTransform;

/** 来源缓存保持不变；每次姿态准备在目标坐标中解释状态与邻接，输出仍归来源分区管理。 */
final class PreviewOrientation {

    final PreviewPart source, target;
    private final SpatialTransform orientation;
    private final int[] basis;
    final boolean reflected;

    PreviewOrientation(PreviewPart source, SpatialTransform transform) {
        this.source = source;
        basis = transform.basis();
        orientation = SpatialTransform.restore(1, 1, 1, 0, 0, 0, basis);
        int parity = 1;
        for (int i = 0; i < 3; i++) {
            if (basis[i] < 0) parity = -parity;
            for (int j = i + 1; j < 3; j++) if (Math.abs(basis[i]) > Math.abs(basis[j])) parity = -parity;
        }
        reflected = parity < 0;
        ContentRegistry<AppearanceTransforms.Capability> transforms = AppearanceTransforms.snapshot();
        Map<PreviewPart.Key, ContentRecord> neighbors = new HashMap<>();
        Map<PreviewPart.Key, SemanticValue> data = new HashMap<>();
        Map<PreviewPart.Key, String> problems = new HashMap<>();
        Map<PreviewPart.Key, club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation> contentStates = new HashMap<>();
        for (Map.Entry<PreviewPart.Key, ContentRecord> entry : source.neighbors.entrySet()) {
            PreviewPart.Key key = entry.getKey(), next = key(key.x, key.y, key.z);
            AppearanceTransforms.Result result = AppearanceTransforms
                .transform(transforms, source, key, entry.getValue(), orientation);
            neighbors.put(next, result.record);
            if (result.content != null) contentStates.put(next, result.content);
            if (result.data != null) data.put(next, result.data);
            String problem = source.appearanceProblems.get(key);
            if (problem == null) problem = result.problem;
            if (problem != null) problems.put(next, problem);
        }
        Map<PreviewPart.Key, PreviewPart.Garage> garages = new HashMap<>();
        for (Map.Entry<PreviewPart.Key, PreviewPart.Garage> entry : source.garages.entrySet()) {
            PreviewPart.Key sourceKey = entry.getKey(), next = key(sourceKey.x, sourceKey.y, sourceKey.z);
            PreviewPart.Garage garage = entry.getValue();
            club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation top;
            try {
                top = garage.topState == null ? null : source.semantics.transform(garage.topState, orientation);
            } catch (java.io.IOException error) {
                throw new IllegalArgumentException("车库门共同姿态解释失败 cell=" + sourceKey, error);
            }
            SemanticValue topData = garage.data;
            String problem = garage.problem;
            if (top != null && problem == null) try {
                topData = club.heiqi.qz_architect.client.appearance.AppearanceSnapshots.project(
                    club.heiqi.qz_architect.client.appearance.AppearanceSnapshots.snapshot(),
                    new ContentRecord(
                        new club.heiqi.qz_architect.core.content.RecordRef(ContentRecord.ENTRY, 0),
                        top.identity,
                        top.state),
                    source.blockContent,
                    top,
                    orientation,
                    garage.top.x,
                    garage.top.y,
                    garage.top.z);
            } catch (club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent.HostEncodingGap unavailable) {
                problem = "当前宿主无法提供车库门顶部外观：" + unavailable.getMessage();
                topData = null;
            } catch (java.io.IOException error) {
                throw new IllegalArgumentException("车库门顶部外观读取失败 cell=" + sourceKey, error);
            }
            garages.put(
                next,
                new PreviewPart.Garage(
                    key(garage.bottom.x, garage.bottom.y, garage.bottom.z),
                    key(garage.top.x, garage.top.y, garage.top.z),
                    topData,
                    top,
                    problem));
            if (problem != null) problems.put(next, problem);
        }
        ArrayList<PreviewPart.EntityMark> entities = new ArrayList<>();
        for (PreviewPart.EntityMark entity : source.entities) try {
            entities.add(
                new PreviewPart.EntityMark(
                    entity.id,
                    club.heiqi.qz_architect.core.space.EntityPose.transform(entity.pose, orientation),
                    entity.droppedItem,
                    entity.item,
                    entity.problem));
        } catch (java.io.IOException error) {
            throw new IllegalArgumentException("实体共同姿态解释失败 entity=" + entity.id, error);
        }
        target = new PreviewPart(
            source.key,
            source.edge,
            new ArrayList<>(),
            neighbors,
            entities,
            source.entityReason,
            data,
            problems,
            source.blockContent,
            source.semantics,
            contentStates,
            garages);
    }

    PreviewPart.Key key(long x, long y, long z) {
        long[] point = orientation.cell(x, y, z);
        return new PreviewPart.Key(point[0], point[1], point[2]);
    }

    PreviewPart.Cell cell(PreviewPart.Cell source) {
        PreviewPart.Key key = key(source.x, source.y, source.z);
        return new PreviewPart.Cell(key.x, key.y, key.z, target.neighbors.get(key));
    }

    /**
     * glyph 已使用目标共同 pose；这里只逆映射到来源分区存储，绘制矩阵抵消该存储映射，
     * 不再施加第二次业务姿态；实例平移仍只更新绘制矩阵。
     */
    void sourceEntityVertex(double[] vertices) {
        for (int corner = 0; corner < 4; corner++) {
            double[] local = { 0, 0, 0 };
            for (int row = 0; row < 3; row++)
                local[Math.abs(basis[row]) - 1] = (basis[row] < 0 ? -1 : 1) * vertices[corner * 3 + row];
            for (int axis = 0; axis < 3; axis++) vertices[corner * 3 + axis] = local[axis];
        }
    }

    /** 目标模型逆映射回来源分区，经绘制矩阵正向映射后呈现目标姿态。 */
    void sourceVertex(double[] vertices, int corner, long x, long y, long z, double vx, double vy, double vz) {
        double[] target = { vx - .5, vy - .5, vz - .5 }, local = { 0, 0, 0 };
        for (int row = 0; row < 3; row++)
            local[Math.abs(basis[row]) - 1] = (basis[row] < 0 ? -1 : 1) * target[row] + .5;
        vertices[corner * 3] = x + local[0];
        vertices[corner * 3 + 1] = y + local[1];
        vertices[corner * 3 + 2] = z + local[2];
    }
}
