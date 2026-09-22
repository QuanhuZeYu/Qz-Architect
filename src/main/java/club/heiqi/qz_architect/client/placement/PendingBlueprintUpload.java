package club.heiqi.qz_architect.client.placement;

import java.io.IOException;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.io.BlueprintDecodePolicy;
import club.heiqi.qz_architect.blueprint.transfer.UploadShards;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.CreateIntent;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ShardFrame;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.UploadStatus;

/**
 * 一次进行中的蓝图上传。
 *
 * <p>{@code sent} 是"客户端认为已经交出去的片"：本地标记只用于避免同一片重复发，服务端位图到达时
 * 整份覆写它——因此"发过但没到"的片最终仍会被补发，断点续传真正依赖的是"服务端还缺什么"。</p>
 *
 * <p><b>拿到服务端答复之前不发片</b>（{@link #shardsToSend} 内部保证，调用方无法绕过）：提交的是
 * 意图——放置参数加内容摘要——服务端据此回答它有没有这份字节，命中缓存时一个字节都不用传。
 * 客户端若在答复到达前就开闸，首批分片必然白跑一趟：2026-09-20 实机命中缓存后仍白传 8 片
 * （8 × 512 KiB = 4 MiB，日志里对应 8 条 "Discarding a blueprint shard ... no upload is in flight"），
 * 服务端一片不落地全丢。</p>
 *
 * <p><b>但协商不能无限等</b>：答复丢了或链路很慢时，等待窗口过后降级为盲发——服务端本来就容忍
 * 乱序、重复与无会话的片，多传几片远比卡死便宜。</p>
 */
public final class PendingBlueprintUpload {

    private final CreateIntent intent;
    /** 统一 cell 分片（§8.1）：可信 QZBP 解析提供完整 cell 边界，按需产完整片帧。 */
    private final UploadShards shards;
    private final BitSet sent;
    private final long createdAt;
    private long lastActivity;
    private boolean negotiated;
    private boolean done;

    /**
     * @param intent 创建意图（含内容摘要与统一 cell 计划）
     * @param qzbp   待上传的完整字节
     * @param now    提交时刻（毫秒，调用方同源的时钟）
     * @throws IOException qzbp 不能通过可信 QZBP 解析（解析即验证），或单 cell / 片超出通道容量
     */
    public PendingBlueprintUpload(CreateIntent intent, byte[] qzbp, long now) throws IOException {
        this.intent = Objects.requireNonNull(intent, "intent");
        // 构造时可信解析（验证强度不因分片降低）：片边界落在完整 cell 边界，单 cell 超通道容量
        // 在这里明确拒绝，不拆坏 cell、不扩大缓冲（§8.2）；整体摘要即整档 SHA-256。
        this.shards = UploadShards.of(
            Objects.requireNonNull(qzbp, "qzbp"),
            BlueprintDecodePolicy.defaultPolicy(),
            intent.plan().cellsPerShard(),
            BlueprintPlacementProtocol.MAX_UPLOAD_SHARD_BYTES);
        this.sent = new BitSet(shards.shardCount());
        this.createdAt = now;
        this.lastActivity = now;
    }

    /** @return 本次提交的意图 */
    public CreateIntent intent() {
        return intent;
    }

    /** @return 服务端是否已答复"这份字节它有了" */
    public boolean isDone() {
        return done;
    }

    /** @return 是否已超过本次上传的总时限 */
    public boolean isExpired(long now, long totalTimeoutMillis) {
        return now - createdAt > totalTimeoutMillis;
    }

    /** @return 是否该重发一次意图（心跳），让服务端用位图回答它到底收到了什么 */
    public boolean isPingDue(long now, long pingIntervalMillis) {
        return now - lastActivity > pingIntervalMillis;
    }

    /** 记下已经发过心跳：{@code lastActivity} 是"最近一次有动静"，不是"最近一次发片"。 */
    public void markPing(long now) {
        lastActivity = now;
    }

    /**
     * 服务端答复到达。
     *
     * <p>位图<b>整份覆写</b>而不是取并集：服务端才是"它收到了什么"的权威，取并集会让"发过但没到"
     * 的片永远不被补发——那正是丢包时上传卡死的原因。</p>
     *
     * @param status 上传答复
     * @param now    到达时刻
     */
    public void onStatus(UploadStatus status, long now) {
        Objects.requireNonNull(status, "status");
        negotiated = true;
        lastActivity = now;
        if (status.getState() == UploadStatus.STATE_DONE) {
            done = true;
            return;
        }
        sent.clear();
        sent.or(status.received());
    }

    /**
     * 本 tick 可以发的分片。
     *
     * <p>协商未完成且未超时降级时返回空列表——这是"缓存命中就零字节"的唯一保证点，
     * 与"要发什么"放在同一个方法里，调用方没有先用位图再用错顺序的余地。</p>
     *
     * @param now                      当前时刻
     * @param limit                    本 tick 最多几条
     * @param negotiationTimeoutMillis 等待首个答复的上限；超过即降级为盲发
     * @return 待发送的分片；无则空列表
     */
    public List<ShardFrame> shardsToSend(long now, int limit, long negotiationTimeoutMillis) {
        if (done || limit <= 0 || !maySend(now, negotiationTimeoutMillis)) {
            return Collections.emptyList();
        }
        List<ShardFrame> frames = new ArrayList<ShardFrame>(limit);
        for (int index = 0; index < shards.shardCount() && frames.size() < limit; index++) {
            if (sent.get(index)) {
                continue;
            }
            // 完整片帧（ShardHeader 帧：片头＋完整 cell 边界载荷），按需读取（frame(i)）
            frames.add(new ShardFrame(intent.getDigest(), index, shards.frame(index)));
        }
        return frames;
    }

    /**
     * 记下"这一片交出去了"。
     *
     * <p>只在真的送进通道之后调用：发送抛异常时标记它，本 tick 剩下的补发会白白跳过这一片——
     * 心跳最终会用服务端位图纠正，但那要多等一个心跳周期。</p>
     *
     * @param shardIndex 片号
     * @param now        发送时刻
     */
    public void markSent(int shardIndex, long now) {
        sent.set(shardIndex);
        lastActivity = now;
    }

    private boolean maySend(long now, long negotiationTimeoutMillis) {
        if (negotiated) {
            return true;
        }
        long waited = now - createdAt;
        // 时钟回拨（手动改表、NTP 硬校正、VM 恢复）会让"已经等了多久"变成负数，而窗口判据在负值上
        // 永远成立：于是不发片、不心跳、也不超时，客户端停在"提交中"且没有任何本地兜底。
        // 负的等待一律当作"窗口已过"——降级盲发是安全侧，多传几片远比卡死便宜。
        if (waited >= 0L && waited < negotiationTimeoutMillis) {
            return false;
        }
        negotiated = true;
        return true;
    }
}
