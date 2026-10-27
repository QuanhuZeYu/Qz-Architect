package club.heiqi.qz_architect.platform.forge;

import java.util.function.IntUnaryOperator;

/** 当前实体分层的有界 ID 段；跨 tick 只持有整数，不保留列表或活跃实体。
 * 原版集合只在尾部追加、删除后前移。冻结起始长度并从尾到头访问，删除不会漏掉尚在层内的旧成员，
 * 新增不延长本层；删除可能重复遇到已访问 ID，持久去重仍交给既有来源 UUID 入口。
 * 不按 ID 排序，负数及全部 int 值均有效；固定元数据缓冲由既有捕获会话许可约束。 */
public final class EntityIdScan {
    private static final int SEGMENT_SIZE = 256;
    private int[] candidates;
    private int remaining, count, cursor;
    private boolean started, ready;

    public boolean scan(int size, IntUnaryOperator ids, long deadline) {
        if (ready) return true;
        if (!started) { remaining = size; started = true; }
        // 下标只递减；尾项删除可直接缩短范围，前部删除只会把未访问成员移向更低下标。
        remaining = Math.min(remaining, size);
        while (remaining > 0 && count < SEGMENT_SIZE) {
            if (System.nanoTime() >= deadline) return false;
            if (candidates == null) candidates = new int[SEGMENT_SIZE];
            candidates[count++] = ids.applyAsInt(--remaining);
        }
        ready = true;
        return true;
    }

    public boolean hasCandidate() { return ready && cursor < count; }
    public int candidate() {
        if (!hasCandidate()) throw new IllegalStateException("实体候选尚未就绪");
        return candidates[cursor];
    }
    /** 仅成功快照或明确跳过才推进，余量不足时候选保持不动。 */
    public void advance() {
        candidate();
        cursor++;
        if (cursor == count) { cursor = 0; count = 0; ready = false; }
    }
    public void sectionDone() {
        candidates = null;
        remaining = 0; count = 0; cursor = 0; started = false; ready = false;
    }
}
