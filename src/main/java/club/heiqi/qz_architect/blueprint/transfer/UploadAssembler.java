package club.heiqi.qz_architect.blueprint.transfer;

import java.util.BitSet;

/**
 * 上传分片的接收侧重组：按 {@link UploadPlan} 收齐所有片，拼回完整字节。
 *
 * <p><b>为什么是「按片号落位」而不是「按到达顺序追加」</b>：UILib 的通道允许乱序与重复，而断点续传要求
 * 客户端只补发缺片——两者都要求接收侧能按片号定位。抵达顺序追加会让一片重复就整体错位。</p>
 *
 * <p><b>为什么按片分配、收齐才拼，而不是声明即分配整块</b>：begin 帧声明的字节数是对端说的，还没被任何
 * 一个字节证实。声明即分配等于「发一个 begin 帧加一个合法片」就能让服务端占住 2 GiB——放大四千倍，
 * 而且分配失败是 {@code OutOfMemoryError}，它既不是 {@code RuntimeException} 也不是
 * {@code IOException}，会直接穿过网络层的兜底把服务端主循环带走。按片分配之后，占多少内存严格等于
 * 「对端真的送来了多少字节」，声明值不再换取任何分配。</p>
 *
 * <p>代价是收齐时多一次拼接的瞬时双份内存。这是刻意的：本仓的取舍顺序是
 * 「框架正确 &gt; 动态化 &gt; 运行效率 &gt; 内存占用」，用一个可预期的瞬时峰值换掉一个不可预期的分配攻击面。</p>
 *
 * <p>重复片不报错但被忽略（重试会重发）；<b>长度不符或片号越界一律 fail-fast</b>——那是协议错，不是
 * 网络抖动，静默接受只会让错误数据混进蓝图。</p>
 */
public final class UploadAssembler {

    private final UploadPlan plan;
    private final BitSet received;
    /** 片号 → 片字节。未到的槽位是 null，因此占用与真实收到的字节严格成正比。 */
    private final byte[][] shards;
    private int receivedCount;
    private boolean assembled;

    private UploadAssembler(UploadPlan plan) {
        this.plan = plan;
        this.received = new BitSet(plan.shardCount());
        this.shards = new byte[plan.shardCount()][];
    }

    /**
     * @param plan 分片规划
     * @return 一块按该规划重组的分片容器
     */
    public static UploadAssembler forPlan(UploadPlan plan) {
        if (plan == null) {
            throw new IllegalArgumentException("Upload plan must not be null");
        }
        // 拼接结果只能是单块连续内存，只能寻址到 int：这里 fail-fast，
        // 不让超出的声明值在拼接时的 (int) 转换里静默截断成负数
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
        shards[shardIndex] = payload.clone();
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
     * 拼出完整字节；本实例此后只能读计数，不能再拼第二次。
     *
     * <p>只允许拼一次是刻意的：调用方要的就是这一整份字节，拼完就交给它，多留一份引用只会让峰值内存
     * 白翻一倍。</p>
     *
     * @return 拼好的完整字节
     * @throws IllegalStateException 未收齐，或已经拼过一次
     */
    public byte[] assemble() {
        if (!isComplete()) {
            throw new IllegalStateException("Upload incomplete: " + receivedCount + "/" + plan.shardCount());
        }
        if (assembled) {
            throw new IllegalStateException("Upload buffer was already handed out");
        }
        assembled = true;
        // 单片上传没有可拼的：直接把那片交出去，省掉一整份复制
        if (shards.length == 1) {
            byte[] only = shards[0];
            shards[0] = null;
            return only;
        }
        byte[] buffer = new byte[(int) plan.totalBytes()];
        for (int index = 0; index < shards.length; index++) {
            System.arraycopy(shards[index], 0, buffer, plan.offsetOf(index), shards[index].length);
            shards[index] = null;
        }
        return buffer;
    }
}
