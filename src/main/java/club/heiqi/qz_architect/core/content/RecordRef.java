package club.heiqi.qz_architect.core.content;

import java.util.Objects;

/** 标识与字节位置分离；分区身份保留未知扩展。 */
public final class RecordRef {

    public final String partition;
    public final long id;

    public RecordRef(String partition, long id) {
        if (!partition.contains(":") || id < 0) throw new IllegalArgumentException("非法记录引用");
        this.partition = partition;
        this.id = id;
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof RecordRef)) return false;
        RecordRef ref = (RecordRef) other;
        return id == ref.id && partition.equals(ref.partition);
    }

    @Override
    public int hashCode() {
        return Objects.hash(partition, id);
    }

    @Override
    public String toString() {
        return partition + "#" + id;
    }
}
