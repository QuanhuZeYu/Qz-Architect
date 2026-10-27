package club.heiqi.qz_architect.core.capture;

/** 平台批次只向核心交出占用与释放关系，不交出活跃世界对象。 */
public interface SnapshotBatch {
    long occupiedBytes();
    /** 本批次成功解释后已完成的连续单元数；不携带单元的批次保持零。 */
    default long completedUnits() { return 0; }
    void release();
}
