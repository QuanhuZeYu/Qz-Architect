package club.heiqi.qz_architect.blueprint.transfer;

import java.io.IOException;
import java.util.Arrays;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.io.BlueprintDecodePolicy;
import club.heiqi.qz_architect.blueprint.io.QzbpCellRanges;

/**
 * 上传发送侧的统一 cell 分片（§8.1）：由可信 QZBP 解析提供完整 cell 边界区间，按 {@link ShardPlan}
 * 产片帧——片边界落在完整 cell 边界，计划同时遵守可信字节限额与通道容量；单个 cell 不能容纳
 * 时明确拒绝，不拆坏 cell、不扩大缓冲（§8.2）。发送方按需读取已编码片（{@link #frame(int)}）。
 * 不保留字节切片作为另一套长期上传规则。
 *
 * <p><b>合片超限时收缩计划，而不是让整份蓝图失败</b>：{@code cellsPerShard} 只是上界——多个各自
 * 合法的 cell 合到一片后仍可能超通道容量，那不该由玩家承担提交失败。此时按容量收缩每片 cell 数
 * （片边界仍落在完整 cell 边界），收缩后的计划随意图声明，两端按同一计划收/发。只有单个 cell
 * 本身超容量才是真拒绝。</p>
 */
public final class UploadShards {

    private final byte[] archive;
    private final QzbpCellRanges ranges;
    private final ShardPlan plan;

    private UploadShards(byte[] archive, QzbpCellRanges ranges, ShardPlan plan) {
        this.archive = archive;
        this.ranges = ranges;
        this.plan = plan;
    }

    /**
     * @param archive           完整 QZBP 字节（可信解析的输入）
     * @param policy            解码策略（验证强度不因异步/分片降低）
     * @param cellsPerShard     每片 cell 上界（运行态可调；配置变化只作用于新会话）
     * @param channelShardBytes 单片通道容量（片与单 cell 都不得超过）
     */
    public static UploadShards of(byte[] archive, BlueprintDecodePolicy policy, int cellsPerShard,
        int channelShardBytes) throws IOException {
        Objects.requireNonNull(archive, "archive");
        if (channelShardBytes < 1) {
            throw new IllegalArgumentException("Channel shard capacity must be positive: " + channelShardBytes);
        }
        QzbpCellRanges ranges = QzbpCellRanges.scan(archive, Objects.requireNonNull(policy, "policy"));
        for (int cell = 0; cell < ranges.cellCount(); cell++) {
            if (ranges.lengthOf(cell) > channelShardBytes) {
                throw new IllegalArgumentException("Cell " + cell + " cannot fit the channel capacity: "
                    + ranges.lengthOf(cell) + " > " + channelShardBytes);
            }
        }
        // 计划向通道容量收缩（而不是对合法的 cell 组合抛异常）：cellsPerShard 只是上界，实际取"任意
        // 连续 k 个完整 cell 都装得下"的最大 k；片边界仍落在完整 cell 边界，两端按同一计划收/发。
        int affordable = affordableCellsPerShard(ranges, channelShardBytes);
        return new UploadShards(
            archive, ranges, ShardPlan.of(ranges.cellCount(), Math.min(cellsPerShard, affordable)));
    }

    /**
     * 每片 cell 数 k 的上界，使任意连续 k 个完整 cell 的编码字节都 ≤ 通道容量（k ≥ 1）。
     *
     * <p>片是等分计划，约束是"任意连续 k 个 cell 都装得下"，而不是"平均装得下"——两个各自可传的大
     * cell 相邻时合不拢。滑动窗口求<b>最短超限窗口</b> w（以 cell 数计）：任何 k &lt; w 都不可能超限，
     * k = w 必有一个窗口超限，因此 k = w - 1 正是该判据下的上界；代价 O(cell 数)、O(1) 额外内存。
     * 上游已逐 cell 确认单 cell 可传，所以 w ≥ 2、k ≥ 1（空计划返回 1，由 ShardPlan 给出 0 片）。</p>
     *
     * <p>它可能比"等分计划下真正可行的最大 k"略小（例如窗口只在错位时超限），代价只是多切几片，
     * 绝不产出装不下的片——收缩计划的目的正是让提交不失败。</p>
     */
    private static int affordableCellsPerShard(QzbpCellRanges ranges, int channelShardBytes) {
        int cellCount = (int) ranges.cellCount();
        if (cellCount == 0) {
            return 1;
        }
        int left = 0;
        long windowBytes = 0L;
        int shortestOverflow = Integer.MAX_VALUE;
        for (int right = 0; right < cellCount; right++) {
            windowBytes += ranges.lengthOf(right);
            // 单 cell 已确认可传，所以循环至少为 right==left 收敛，窗口 [left, right] 是右端对齐的最长可装窗口
            while (windowBytes > channelShardBytes) {
                windowBytes -= ranges.lengthOf(left);
                left++;
            }
            if (left > 0) {
                // 左边被挤掉一格才装下 ⇒ [left-1, right] 是超限窗口（长度 right-left+2）
                shortestOverflow = Math.min(shortestOverflow, right - left + 2);
            }
        }
        int maxUniform = shortestOverflow == Integer.MAX_VALUE ? cellCount : shortestOverflow - 1;
        return Math.max(1, maxUniform);
    }

    public ShardPlan plan() {
        return plan;
    }

    public int shardCount() {
        return plan.shardCount();
    }

    /** @return 头部字节（会话元数据帧；整体摘要把它纳入同一口径） */
    public byte[] headerBytes() {
        return Arrays.copyOfRange(archive, 0, ranges.headerBytes());
    }

    /** @return 该片的完整片帧（片头＋完整 cell 边界载荷），按需读取 */
    public byte[] frame(int shardIndex) {
        QzbpCellRanges.Range range = ranges.rangeOf(plan.fromCell(shardIndex), plan.toCell(shardIndex));
        byte[] payload = Arrays.copyOfRange(archive, (int) range.offset(), (int) range.offset() + range.length());
        ShardHeader header = ShardHeader.of(shardIndex, plan.shardCount(), plan.fromCell(shardIndex),
            plan.toCell(shardIndex), payload.length, ShardHeader.crc32(payload));
        return header.frame(payload);
    }

    /** @return 整体摘要（header 纳入双方相同口径：整份档案的 SHA-256） */
    public byte[] overallDigest() {
        return BlueprintDigest.sha256(archive);
    }
}
