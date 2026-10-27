package club.heiqi.qz_architect.core.construction;

import club.heiqi.qz_architect.core.instance.InstanceFacts;

/**
 * 将既有建造分段按原顺序展开为世界格位，层内次序不作保证。
 * ConstructionOrder 负责世界轴、正反方向与先列后层的顺序，保持与 ConstructionSliceOrder 相同的层序。
 * 只保留当前分段和格位，初始化及每次推进均不预扫描蓝图；存活状态占用常量内存。
 */
public final class ConstructionCursor {
    private final InstanceFacts facts;
    private final long[] low = new long[3];
    private final long[] high = new long[3];
    private final long[] cursor = new long[3];
    private ConstructionOrder order;
    private boolean active;
    private boolean ended;

    public ConstructionCursor(InstanceFacts facts) {
        this.facts = facts;
        rewind();
    }

    /** 返回独立的世界坐标数组；遍历结束后持续返回 null，直到 rewind。 */
    public long[] next() {
        if (ended) return null;
        if (!active && !openNextBox()) {
            ended = true;
            return null;
        }
        long[] result = cursor.clone();
        advance();
        return result;
    }

    /** 从构造时的不可变实例事实重新开始，不保留之前的遍历进度。 */
    public void rewind() {
        order = new ConstructionOrder(facts);
        active = false;
        ended = false;
    }

    private boolean openNextBox() {
        ConstructionOrder.Box box = order.next();
        if (box == null) return false;
        // Order 输出局部盒；带符号轴置换将盒映为盒，两端足以恢复世界范围。
        // 每段在施工主轴上只有一格厚，因此在段内展开不会跨越层序。
        long[] a = facts.transform.cell(box.low[0], box.low[1], box.low[2]);
        long[] b = facts.transform.cell(box.high[0], box.high[1], box.high[2]);
        for (int axis = 0; axis < 3; axis++) {
            low[axis] = Math.min(a[axis], b[axis]);
            high[axis] = Math.max(a[axis], b[axis]);
            cursor[axis] = low[axis];
        }
        active = true;
        return true;
    }

    private void advance() {
        for (int axis = 2; axis >= 0; axis--) {
            // 先比较再递增，格位恰好位于 long 上界时也不产生额外溢出。
            if (cursor[axis] < high[axis]) {
                cursor[axis]++;
                return;
            }
            cursor[axis] = low[axis];
        }
        active = false;
    }
}
