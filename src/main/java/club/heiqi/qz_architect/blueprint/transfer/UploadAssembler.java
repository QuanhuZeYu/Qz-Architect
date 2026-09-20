package club.heiqi.qz_architect.blueprint.transfer;

import java.util.BitSet;

/**
 * 上传分片的接收侧重组：按 {@link UploadPlan} 收齐所有片，拼回完整字节。
 *
 * <p><b>为什么是「按片号落位」而不是「按到达顺序追加」</b>：UILib 的通道允许乱序与重复，而断点续传要求
 * 客户端只补发缺片——两者都要求接收侧能按片号定位。抵达顺序追加会让一片重复就整体错位。</p>
 *
 * <p><b>为什么缓冲延迟到第一片才分配</b>：begin 帧声明的字节数是对端说的，还没被任何一个字节证实。
 * 声明即分配等于让"发一个 begin 帧"就能让服务端占住任意大的内存——而收齐后才需要这份连续内存，
 * 那时它的大小已经由真实数据确定。声明值仍会先与业务限额比一次，但比较不该付出分配。</p>
 *
 * <p>重复片不报错但被忽略（重试会重发）；<b>长度不符或片号越界一律 fail-fast</b>——那是协议错，不是
 * 网络抖动，静默接受只会让错误数据混进蓝图。</p>
 */
public final class UploadAssembler {

    private final UploadPlan plan;
    private final BitSet received;
    private byte[] buffer;
    private int receivedCount;
    private boolean assembled;

    private UploadAssembler(UploadPlan plan) {
        this.plan = plan;
        this.received = new BitSet(plan.shardCount());
    }

    /**
     * @param plan 分片规划
     * @return 一块按该规划重组的分片容器
     */
    public static UploadAssembler forPlan(UploadPlan plan) {
        if (plan == null) {
            throw new IllegalArgumentException("Upload plan must not be null");
        }
        // 连续缓冲只能寻址到 int：这里 fail-fast，不让超出的声明值在上面的 (int) 转换里静默截断成负数
        if (plan.totalBytes() > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(
                "Upload is too large to reassemble in one buffer: " + plan.totalBytes());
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
        if (buffer == null) {
            buffer = new byte[(int) plan.totalBytes()];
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
     * 把缓冲<b>交出去</b>：返回的就是内部那块连续内存，本实例此后不再持有它。
     *
     * <p>收齐之后调用方要的正是这一整份字节，多拷贝一次只是让峰值内存凭空翻倍。代价是本方法只能成功
     * 调用一次——想再要一份就去用返回值自己复制。</p>
     *
     * @return 拼好的完整字节
     * @throws IllegalStateException 未收齐，或缓冲已经交出去过
     */
    public byte[] assemble() {
        if (!isComplete()) {
            throw new IllegalStateException("Upload incomplete: " + receivedCount + "/" + plan.shardCount());
        }
        if (assembled || buffer == null) {
            throw new IllegalStateException("Upload buffer was already handed out");
        }
        assembled = true;
        byte[] result = buffer;
        buffer = null;
        return result;
    }
}
