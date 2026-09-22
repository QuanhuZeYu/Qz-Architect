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
     * @param cellsPerShard     每片 cell 上限（运行态可调；配置变化只作用于新会话）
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
        ShardPlan plan = ShardPlan.of(ranges.cellCount(), cellsPerShard);
        for (int shard = 0; shard < plan.shardCount(); shard++) {
            QzbpCellRanges.Range range = ranges.rangeOf(plan.fromCell(shard), plan.toCell(shard));
            if (range.length() > channelShardBytes) {
                throw new IllegalArgumentException("Shard " + shard + " exceeds the channel capacity: "
                    + range.length() + " > " + channelShardBytes);
            }
        }
        return new UploadShards(archive, ranges, plan);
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
