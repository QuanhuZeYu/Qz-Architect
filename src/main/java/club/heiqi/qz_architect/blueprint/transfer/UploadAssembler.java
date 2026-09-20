package club.heiqi.qz_architect.blueprint.transfer;

import java.util.BitSet;

/**
 * 上传分片的接收侧重组：按 {@link UploadPlan} 收齐所有片，拼回完整字节。
 *
 * <p><b>为什么是「按片号落位」而不是「按到达顺序追加」</b>：UILib 的通道允许乱序与重复，而断点续传要求
 * 客户端只补发缺片——两者都要求接收侧能按片号定位。抵达顺序追加会让一片重复就整体错位。</p>
 *
 * <p><b>为什么提前分配整块</b>：这是上传通道，总长度由 begin 帧声明且已过限额校验；分块累积反而要
 * 维护碎片列表与最终拼接的峰值双份内存。声明值即分配值，代价可预期。</p>
 *
 * <p>重复片不报错但被忽略（重试会重发）；<b>长度不符或片号越界一律 fail-fast</b>——那是协议错，不是
 * 网络抖动，静默接受只会让错误数据混进蓝图。</p>
 */
public final class UploadAssembler {

    private final UploadPlan plan;
    private final byte[] buffer;
    private final BitSet received;
    private int receivedCount;

    private UploadAssembler(UploadPlan plan) {
        this.plan = plan;
        this.buffer = new byte[(int) plan.totalBytes()];
        this.received = new BitSet(plan.shardCount());
    }

    /**
     * @param plan 分片规划
     * @return 一块按该规划预分配的重组缓冲
     */
    public static UploadAssembler forPlan(UploadPlan plan) {
        if (plan == null) {
            throw new IllegalArgumentException("Upload plan must not be null");
        }
        return new UploadAssembler(plan);
    }

    /**
     * 收下一片。
     *
     * @param shardIndex 片号
     * @param payload    片字节；长度必须等于 {@link UploadPlan#lengthOf(int)}
     */
    public void accept(int shardIndex, byte[] payload) {
        int expected = plan.lengthOf(shardIndex);
        if (payload == null || payload.length != expected) {
            throw new IllegalArgumentException("Shard " + shardIndex + " must be " + expected
                + " bytes, got " + (payload == null ? "null" : Integer.valueOf(payload.length)));
        }
        if (received.get(shardIndex)) {
            return;
        }
        System.arraycopy(payload, 0, buffer, plan.offsetOf(shardIndex), expected);
        received.set(shardIndex);
        receivedCount++;
    }

    /** @return 是否已收齐；未收齐时 {@link #assemble()} 会抛 */
    public boolean isComplete() {
        return receivedCount == plan.shardCount();
    }

    /** @return 已收片数 */
    public int receivedShards() {
        return receivedCount;
    }

    /** @return 总片数 */
    public int shardCount() {
        return plan.shardCount();
    }

    /**
     * @return 已收片号的副本——断点续传时下发给客户端，客户端只补发其中为 0 的位
     */
    public BitSet receivedBitmap() {
        return (BitSet) received.clone();
    }

    /**
     * @return 拼好的完整字节（副本；调用方拿到即可独立持有）
     */
    public byte[] assemble() {
        if (!isComplete()) {
            throw new IllegalStateException("Upload incomplete: " + receivedCount + "/" + plan.shardCount());
        }
        return buffer.clone();
    }
}
