package club.heiqi.qz_architect.core.capture;

/** 活跃世界对象由平台持有，批次向核心提供占用统计与释放入口。 */
public interface SnapshotBatch {

    long occupiedBytes();

    /** 本批次成功解释后的连续单元前沿；无单元信息的批次返回零。 */
    default long completedUnits() {
        return 0;
    }

    void release();
}
