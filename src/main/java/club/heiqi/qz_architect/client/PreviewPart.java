package club.heiqi.qz_architect.client;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import club.heiqi.qz_architect.core.content.ContentRecord;

/** 按渲染分区组织的局部只读资料；halo 供边界面判断，输出归当前分区。 */
public final class PreviewPart {

    public static final int EDGE = 16;
    static final int CELL_FACES = 6, ENTITY_FACES = 12;
    /** 当前渲染请求的边长；坐标 Key 继续只表达三维坐标，存储分区独立划分。 */
    public final int edge;
    public final Key key;
    public final List<Cell> cells;
    public final Map<Key, ContentRecord> neighbors;
    /** 共享缓存保存模型所需的小型外观字段，完整 TileEntity NBT 归来源读取层。 */
    public final Map<Key, club.heiqi.qz_architect.core.content.SemanticValue> appearanceData;
    public final Map<Key, String> appearanceProblems;
    public final club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent blockContent;
    public final club.heiqi.qz_architect.core.content.ContentSemantics semantics;
    public final Map<Key, club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation> contentStates;
    public final Map<Key, Garage> garages;
    public static final int ENTITY_EDGE = 4, MAX_ENTITIES = 64;
    public final List<EntityMark> entities;
    public final String entityReason;

    PreviewPart(Key key, List<Cell> cells, Map<Key, ContentRecord> neighbors, List<EntityMark> entities,
        String reason) {
        this(key, cells, neighbors, entities, reason, Collections.emptyMap(), Collections.emptyMap());
    }

    PreviewPart(Key key, List<Cell> cells, Map<Key, ContentRecord> neighbors, List<EntityMark> entities, String reason,
        Map<Key, club.heiqi.qz_architect.core.content.SemanticValue> appearanceData,
        Map<Key, String> appearanceProblems) {
        this(
            key,
            cells,
            neighbors,
            entities,
            reason,
            appearanceData,
            appearanceProblems,
            club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent.snapshot(),
            Collections.emptyMap());
    }

    PreviewPart(Key key, List<Cell> cells, Map<Key, ContentRecord> neighbors, List<EntityMark> entities, String reason,
        Map<Key, club.heiqi.qz_architect.core.content.SemanticValue> appearanceData,
        Map<Key, String> appearanceProblems,
        club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent blockContent,
        Map<Key, club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation> contentStates) {
        this(
            key,
            cells,
            neighbors,
            entities,
            reason,
            appearanceData,
            appearanceProblems,
            blockContent,
            blockContent.semantics(),
            contentStates);
    }

    PreviewPart(Key key, List<Cell> cells, Map<Key, ContentRecord> neighbors, List<EntityMark> entities, String reason,
        Map<Key, club.heiqi.qz_architect.core.content.SemanticValue> appearanceData,
        Map<Key, String> appearanceProblems,
        club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent blockContent,
        club.heiqi.qz_architect.core.content.ContentSemantics semantics,
        Map<Key, club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation> contentStates) {
        this(
            key,
            cells,
            neighbors,
            entities,
            reason,
            appearanceData,
            appearanceProblems,
            blockContent,
            semantics,
            contentStates,
            Collections.emptyMap());
    }

    PreviewPart(Key key, List<Cell> cells, Map<Key, ContentRecord> neighbors, List<EntityMark> entities, String reason,
        Map<Key, club.heiqi.qz_architect.core.content.SemanticValue> appearanceData,
        Map<Key, String> appearanceProblems,
        club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent blockContent,
        club.heiqi.qz_architect.core.content.ContentSemantics semantics,
        Map<Key, club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation> contentStates,
        Map<Key, Garage> garages) {
        this(key, EDGE, cells, neighbors, entities, reason, appearanceData, appearanceProblems, blockContent, semantics,
            contentStates, garages);
    }

    PreviewPart(Key key, int edge, List<Cell> cells, Map<Key, ContentRecord> neighbors, List<EntityMark> entities, String reason,
        Map<Key, club.heiqi.qz_architect.core.content.SemanticValue> appearanceData, Map<Key, String> appearanceProblems,
        club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent blockContent,
        club.heiqi.qz_architect.core.content.ContentSemantics semantics,
        Map<Key, club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation> contentStates, Map<Key, Garage> garages) {
        this.edge = edge;
        this.blockContent = blockContent;
        this.semantics = semantics;
        this.contentStates = Collections.unmodifiableMap(contentStates);
        this.garages = Collections.unmodifiableMap(garages);
        this.key = key;
        this.cells = Collections.unmodifiableList(cells);
        this.neighbors = Collections.unmodifiableMap(neighbors);
        this.appearanceData = Collections.unmodifiableMap(appearanceData);
        this.appearanceProblems = Collections.unmodifiableMap(appearanceProblems);
        this.entities = Collections.unmodifiableList(new java.util.ArrayList<>(entities));
        this.entityReason = reason;
    }

    PreviewPart withGarages(Map<Key, Garage> garages) {
        return new PreviewPart(
            key,
            edge,
            cells,
            neighbors,
            entities,
            entityReason,
            appearanceData,
            appearanceProblems,
            blockContent,
            semantics,
            contentStates,
            garages);
    }

    public static final class Garage {

        public final Key bottom, top;
        public final club.heiqi.qz_architect.core.content.SemanticValue data;
        public final club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation topState;
        public final String problem;

        Garage(Key bottom, Key top, club.heiqi.qz_architect.core.content.SemanticValue data,
            club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation topState, String problem) {
            this.bottom = bottom;
            this.top = top;
            this.data = data;
            this.topState = topState;
            this.problem = problem;
        }
    }

    /**
     * 标记保存独立数值及最多 256 字符的物品身份，完整实体记录归读取层。
     * 实体查询与共享局部缓存各有容量边界。
     */
    public static final class EntityMark {

        public final long id;
        public final double x, y, z;
        public final float yaw, pitch;
        public final String item;
        public final boolean droppedItem;
        public final club.heiqi.qz_architect.core.content.SemanticValue pose;
        public final String problem;

        public EntityMark(long id, double x, double y, double z, float yaw, float pitch, boolean droppedItem,
            String item) {
            this.id = id;
            this.x = x;
            this.y = y;
            this.z = z;
            this.yaw = yaw;
            this.pitch = pitch;
            this.droppedItem = droppedItem;
            this.item = item;
            pose = club.heiqi.qz_architect.core.space.EntityPose.from(x, y, z, yaw, pitch);
            problem = null;
            if (!Double.isFinite(x) || !Double.isFinite(y)
                || !Double.isFinite(z)
                || !Float.isFinite(yaw)
                || !Float.isFinite(pitch)) throw new IllegalArgumentException("实体外观数值不有限");
            if (item != null && item.length() > 256) throw new IllegalArgumentException("物品外观身份过长");
        }

        EntityMark(long id, club.heiqi.qz_architect.core.content.SemanticValue pose, boolean droppedItem, String item,
            String problem) throws java.io.IOException {
            this.id = id;
            this.pose = pose;
            this.problem = problem;
            this.droppedItem = droppedItem;
            this.item = item;
            double[] position = club.heiqi.qz_architect.core.space.EntityPose.position(pose);
            x = position[0];
            y = position[1];
            z = position[2];
            float[] angles = club.heiqi.qz_architect.core.space.EntityPose.yawPitch(pose);
            yaw = angles == null ? 0 : angles[0];
            pitch = angles == null ? 0 : angles[1];
            if (item != null && item.length() > 256) throw new IllegalArgumentException("物品外观身份过长");
        }
    }

    public static final class Cell {

        public final long x, y, z;
        public final ContentRecord record;

        Cell(long x, long y, long z, ContentRecord record) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.record = record;
        }
    }

    public static final class Key {

        public final long x, y, z;

        public Key(long x, long y, long z) {
            this.x = x;
            this.y = y;
            this.z = z;
        }

        @Override
        public boolean equals(Object o) {
            if (!(o instanceof Key)) return false;
            Key k = (Key) o;
            return x == k.x && y == k.y && z == k.z;
        }

        @Override
        public int hashCode() {
            return Objects.hash(x, y, z);
        }

        @Override
        public String toString() {
            return x + "," + y + "," + z;
        }
    }
}
