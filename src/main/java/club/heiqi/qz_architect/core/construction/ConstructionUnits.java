package club.heiqi.qz_architect.core.construction;

import club.heiqi.qz_architect.core.instance.InstanceFacts;

/** 按世界 16 对齐逐个生成建造单元，以当前索引推进蓝图遍历。 */
public final class ConstructionUnits {

    private final long[] min = new long[3];
    private final long[] max = new long[3];
    private final long[] unitMin = new long[3];
    private final long[] unitMax = new long[3];
    private final long[] cursor = new long[3];
    private final int[] unitAxes;
    private final int[] pointAxes;
    private final int reverseAxis;
    private boolean ended;

    public ConstructionUnits(InstanceFacts facts) {
        int primary = facts.construction.axis.ordinal();
        reverseAxis = facts.construction.reverse ? primary : -1;
        pointAxes = new int[] { primary, (primary + 1) % 3, (primary + 2) % 3 };
        // 区块模式先走完柱内 Y；X/Z 反向只改变列主轴，Y 反向只改变柱内层序。
        unitAxes = facts.construction.chunkSlices ? (primary == 2 ? new int[] { 2, 0, 1 } : new int[] { 0, 2, 1 })
            : pointAxes;
        // 带符号轴置换仍将盒映为盒，两端足以求世界包围盒。
        long[] a = facts.transform.cell(0, 0, 0);
        long[] b = facts.transform.cell(facts.sizeX - 1, facts.sizeY - 1, facts.sizeZ - 1);
        for (int axis = 0; axis < 3; axis++) {
            min[axis] = Math.min(a[axis], b[axis]);
            max[axis] = Math.max(a[axis], b[axis]);
            unitMin[axis] = Math.floorDiv(min[axis], 16);
            unitMax[axis] = Math.floorDiv(max[axis], 16);
            cursor[axis] = axis == reverseAxis ? unitMax[axis] : unitMin[axis];
        }
    }

    /** 分组目录采用坐标编号，与用户选择的遍历轴和正反方向独立。 */
    public long count() {
        return Math.multiplyExact(
            Math.multiplyExact(unitMax[0] - unitMin[0] + 1, unitMax[1] - unitMin[1] + 1),
            unitMax[2] - unitMin[2] + 1);
    }

    public long index(long x, long y, long z) {
        long ux = Math.floorDiv(x, 16) - unitMin[0], uy = Math.floorDiv(y, 16) - unitMin[1],
            uz = Math.floorDiv(z, 16) - unitMin[2];
        long nx = unitMax[0] - unitMin[0] + 1, ny = unitMax[1] - unitMin[1] + 1, nz = unitMax[2] - unitMin[2] + 1;
        if (ux < 0 || ux >= nx || uy < 0 || uy >= ny || uz < 0 || uz >= nz)
            throw new IllegalArgumentException("建造单元坐标越界");
        return Math.addExact(Math.multiplyExact(Math.addExact(Math.multiplyExact(ux, ny), uy), nz), uz);
    }

    /** 返回与蓝图世界包围盒相交的独立单元；结束后持续返回 null。 */
    public Unit next() {
        if (ended) return null;
        long[] low = new long[3];
        long[] high = new long[3];
        for (int axis = 0; axis < 3; axis++) {
            long origin = Math.multiplyExact(cursor[axis], 16);
            low[axis] = Math.max(min[axis], origin);
            high[axis] = Math.min(max[axis], Math.addExact(origin, 15));
        }
        ended = !advance(cursor, unitMin, unitMax, unitAxes, reverseAxis);
        return new Unit(low, high, pointAxes, reverseAxis);
    }

    // 轴序由外到内；比较边界后推进，末端直接回绕。
    private static boolean advance(long[] cursor, long[] low, long[] high, int[] axes, int reverseAxis) {
        for (int index = 2; index >= 0; index--) {
            int axis = axes[index];
            if (axis == reverseAxis) {
                if (cursor[axis] > low[axis]) {
                    cursor[axis]--;
                    return true;
                }
                cursor[axis] = high[axis];
            } else {
                if (cursor[axis] < high[axis]) {
                    cursor[axis]++;
                    return true;
                }
                cursor[axis] = low[axis];
            }
        }
        return false;
    }

    /** 裁剪后的世界闭区间；low/high 由调用方只读，格位按施工主轴逐层推进。 */
    public static final class Unit {

        public final long[] low;
        public final long[] high;
        private final long[] cursor;
        private final int[] axes;
        private final int reverseAxis;
        private boolean ended;

        private Unit(long[] low, long[] high, int[] axes, int reverseAxis) {
            this.low = low;
            this.high = high;
            this.axes = axes;
            this.reverseAxis = reverseAxis;
            cursor = low.clone();
            if (reverseAxis >= 0) cursor[reverseAxis] = high[reverseAxis];
        }

        /** 返回独立的世界格位数组；结束后持续返回 null。 */
        public long[] next() {
            if (ended) return null;
            long[] point = cursor.clone();
            ended = !advance(cursor, low, high, axes, reverseAxis);
            return point;
        }
    }
}
