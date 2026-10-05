package club.heiqi.qz_architect.core.capture;

/** 平台批次只向核心交出占用与释放关系，不交出活跃世界对象。 */
public interface SnapshotBatch {
    long occupiedBytes();
    void release();
}
