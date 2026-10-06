package club.heiqi.qz_architect.platform.forge;

import java.util.function.IntUnaryOperator;

/** 当前实体分层的有界元数据扫描；跨 tick 只保留标量，不保留列表或活跃实体。
 * 原版集合追加新成员、删除使下标前移，扫描锚点变动时从头扫描ID，不重采已处理NBT。
 * 第一轮扫描冻结有限范围的最大ID；之后新增更大ID留给下一次捕获，保证本层可收尾。
 * int ID可负，排序使用long与显式存在位，不拿某个合法int作为哨兵。 */
public final class EntityIdScan {
    private int index,anchor;
    private long last,maximum,observedMaximum,candidate;
    private boolean hasLast,frozen,scanning,ready,hasCandidate;
    public boolean scan(int size,IntUnaryOperator ids,long deadline) {
        if (ready) return true;
        if (!scanning || (index>0 && (index>size || ids.applyAsInt(index-1)!=anchor))) {
            index=0;scanning=true;hasCandidate=false;observedMaximum=Long.MIN_VALUE;
        }
        while (index<size) {
            if (System.nanoTime()>=deadline) return false;
            int id=ids.applyAsInt(index++);anchor=id;
            observedMaximum=Math.max(observedMaximum,(long)id);
            if ((!hasLast || id>last) && (!frozen || id<=maximum) && (!hasCandidate || id<candidate)) {
                candidate=id;hasCandidate=true;
            }
        }
        if (!frozen) { maximum=observedMaximum;frozen=true; }
        ready=true;return true;
    }
    public boolean hasCandidate() { return ready && hasCandidate; }
    public int candidate() { if (!hasCandidate()) throw new IllegalStateException("实体候选尚未就绪");return (int)candidate; }
    /** 仅成功快照或明确跳过才推进，余量不足时候选保持不动。 */
    public void advance() { last=candidate();hasLast=true;ready=false;scanning=false; }
    public void sectionDone() { hasLast=false;frozen=false;scanning=false;ready=false;hasCandidate=false;index=0; }
}
