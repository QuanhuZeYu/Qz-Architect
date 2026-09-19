package club.heiqi.qz_architect.blueprint.library;

import java.util.Objects;

/**
 * 一份蓝图的元数据（服务端权威；用户 2026-09-19 裁定 ①）。
 *
 * <p><b>为什么单独成型</b>：蓝图从「一次事务的响应」提升为「服务端持久实体」之后，元数据必须与内容一起
 * 落盘并能重建索引——「谁创建、什么时候创建、是否公开」是列表与权限的全部依据，不能只活在内存里。</p>
 *
 * <p>本类只承载语义，不承载存储细节（meta 文件的键值格式见 {@link BlueprintLibrary}）。</p>
 */
public final class BlueprintMetadata {

    /** 蓝图的世界包围盒、维度与原点（捕获请求里的几何信息；放置时按原点对齐）。 */
    public static final class Bounds {

        private final int dimension;
        private final long minX;
        private final long minY;
        private final long minZ;
        private final long maxX;
        private final long maxY;
        private final long maxZ;
        private final long originX;
        private final long originY;
        private final long originZ;

        public Bounds(int dimension, long minX, long minY, long minZ, long maxX, long maxY, long maxZ,
                      long originX, long originY, long originZ) {
            this.dimension = dimension;
            this.minX = minX;
            this.minY = minY;
            this.minZ = minZ;
            this.maxX = maxX;
            this.maxY = maxY;
            this.maxZ = maxZ;
            this.originX = originX;
            this.originY = originY;
            this.originZ = originZ;
        }

        public int dimension() {
            return dimension;
        }

        public long minX() {
            return minX;
        }

        public long minY() {
            return minY;
        }

        public long minZ() {
            return minZ;
        }

        public long maxX() {
            return maxX;
        }

        public long maxY() {
            return maxY;
        }

        public long maxZ() {
            return maxZ;
        }

        public long originX() {
            return originX;
        }

        public long originY() {
            return originY;
        }

        public long originZ() {
            return originZ;
        }
    }

    private final String id;
    private final String name;
    private final String ownerId;
    private final String ownerName;
    private final long createdAt;
    private final Visibility visibility;
    private final Bounds bounds;

    public BlueprintMetadata(String id, String name, String ownerId, String ownerName,
                             long createdAt, Visibility visibility, Bounds bounds) {
        this.id = Objects.requireNonNull(id, "id");
        this.name = Objects.requireNonNull(name, "name");
        this.ownerId = Objects.requireNonNull(ownerId, "ownerId");
        this.ownerName = Objects.requireNonNull(ownerName, "ownerName");
        this.createdAt = createdAt;
        this.visibility = Objects.requireNonNull(visibility, "visibility");
        this.bounds = Objects.requireNonNull(bounds, "bounds");
    }

    /** @return 稳定标识（服务端生成；下载与续传都以它为会话身份） */
    public String id() {
        return id;
    }

    public String name() {
        return name;
    }

    /** @return 创建者 UUID 字符串（权限判定基准） */
    public String ownerId() {
        return ownerId;
    }

    /** @return 创建者显示名（列表展示；不作为判定依据） */
    public String ownerName() {
        return ownerName;
    }

    /** @return 创建时间（服务端时钟，epoch 毫秒） */
    public long createdAt() {
        return createdAt;
    }

    public Visibility visibility() {
        return visibility;
    }

    public Bounds bounds() {
        return bounds;
    }

    /** @return 只改可见性的副本（其余字段不变） */
    public BlueprintMetadata withVisibility(Visibility updated) {
        return new BlueprintMetadata(id, name, ownerId, ownerName, createdAt, updated, bounds);
    }
}
