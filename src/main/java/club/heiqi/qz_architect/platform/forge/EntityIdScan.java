package club.heiqi.qz_architect.platform.forge;

import java.util.function.IntUnaryOperator;

/**
 * 实体分层的有界 ID 候选段；跨 tick 保存整数，宿主按 ID 重查活跃实体。
 * 原版集合尾部追加、删除前移；冻结起始长度并逆序访问，可覆盖仍在层内的起始成员。
 * 删除可能重复遇到已访问 ID，由来源 UUID 入口持久去重。
 * 访问顺序取自集合下标，ID 的全部 int 值（含负数）均有效；固定缓冲受捕获会话许可约束。
 */
public final class EntityIdScan {

    private static final int SEGMENT_SIZE = 256;
    private int[] candidates;
    private int remaining, count, cursor;
    private boolean started, ready;

    public boolean scan(int size, IntUnaryOperator ids, long deadline) {
        if (ready) return true;
        if (!started) {
            remaining = size;
            started = true;
        }
        // 下标递减；尾项删除缩短范围，前部删除将未访问成员移向更低下标。
        remaining = Math.min(remaining, size);
        while (remaining > 0 && count < SEGMENT_SIZE) {
            if (System.nanoTime() >= deadline) return false;
            if (candidates == null) candidates = new int[SEGMENT_SIZE];
            candidates[count++] = ids.applyAsInt(--remaining);
        }
        ready = true;
        return true;
    }

    public boolean hasCandidate() {
        return ready && cursor < count;
    }

    public int candidate() {
        if (!hasCandidate()) throw new IllegalStateException("实体候选尚未就绪");
        return candidates[cursor];
    }

    /** 成功快照或明确跳过后推进；余量不足时保留当前候选。 */
    public void advance() {
        candidate();
        cursor++;
        if (cursor == count) {
            cursor = 0;
            count = 0;
            ready = false;
        }
    }

    public void sectionDone() {
        candidates = null;
        remaining = 0;
        count = 0;
        cursor = 0;
        started = false;
        ready = false;
    }
}
