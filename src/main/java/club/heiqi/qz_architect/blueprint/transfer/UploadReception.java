package club.heiqi.qz_architect.blueprint.transfer;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Path;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.io.BlueprintFormatException;
import club.heiqi.qz_architect.blueprint.io.TemporaryFileLease;

/**
 * 上传接收侧的有界接收会话（§8.1/§8.2）：按统一 cell 计划收片帧——片头解析＋逐片 CRC 帧校验、
 * 重复与乱序可校验接收、同片号冲突载荷<b>拒绝且不静默覆盖</b>（会话随即失败，不产出半成品）；
 * 逐片落临时存储，不以拼成整包内存数组作为完成条件。收齐且整体摘要（header 纳入双方相同口径）
 * 通过才产出可消费来源；校验失败不产出半成品蓝图。
 *
 * <p>取消只清理本会话拥有的资源（临时片存储），不删除库中蓝图，不自动取消已独立建立的放置作业。
 * 片大小配置变化作用于新会话；在途会话的计划不可变。</p>
 */
public final class UploadReception implements AutoCloseable {

    private final ShardPlan plan;
    private final byte[] headerBytes;
    private final byte[] expectedDigest;
    private final TemporaryFileLease store;
    private final RandomAccessFile sink;
    private final ShardBitmap received;
    private final long[] fileOffsets;
    private final int[] payloadBytes;
    private final long[] checksums;
    private long written;
    private String failure;
    private boolean produced;
    private boolean closed;

    public UploadReception(Path directory, ShardPlan plan, byte[] headerBytes, byte[] expectedDigest)
        throws IOException {
        this.plan = Objects.requireNonNull(plan, "plan");
        this.headerBytes = Objects.requireNonNull(headerBytes, "headerBytes").clone();
        this.expectedDigest = Objects.requireNonNull(expectedDigest, "expectedDigest").clone();
        this.received = ShardBitmap.of(plan.shardCount());
        this.fileOffsets = new long[plan.shardCount()];
        this.payloadBytes = new int[plan.shardCount()];
        this.checksums = new long[plan.shardCount()];
        this.store = TemporaryFileLease.create(directory);
        this.sink = new RandomAccessFile(store.path().toFile(), "rw");
    }

    /**
     * 收一片帧。
     *
     * @return true 吸收（新片或同载荷重复片）；false 冲突或畸形（会话随即失败，只能查询与关闭）
     */
    public boolean accept(byte[] frame) throws IOException {
        requireOpen();
        if (failure != null) throw new IllegalStateException("Upload reception already failed: " + failure);
        ShardHeader header = ShardHeader.decode(frame);
        byte[] payload = ShardHeader.payloadOf(frame);
        String problem = validate(header, payload);
        if (problem == null && received.isReceived(header.shardIndex())) {
            if (checksums[header.shardIndex()] == header.checksum()
                && payloadBytes[header.shardIndex()] == payload.length) {
                return true; // 重复片可校验接收（重传会重发）：忽略，不重复落盘
            }
            problem = "conflicting payload for shard " + header.shardIndex();
        }
        if (problem != null) {
            failure = problem;
            return false;
        }
        int shard = header.shardIndex();
        fileOffsets[shard] = written;
        payloadBytes[shard] = payload.length;
        checksums[shard] = header.checksum();
        sink.write(payload);
        written += payload.length;
        received.markReceived(shard);
        return true;
    }

    /** 帧校验（片级）：计划身份、cell 区间、长度与逐片 CRC 全部一致才收。 */
    private String validate(ShardHeader header, byte[] payload) {
        if (header.shardCount() != plan.shardCount()) {
            return "shard count does not match the session plan";
        }
        int shard = header.shardIndex();
        if (shard < 0 || shard >= plan.shardCount()) {
            return "shard index is outside the session plan";
        }
        if (header.fromCell() != plan.fromCell(shard) || header.toCell() != plan.toCell(shard)) {
            return "shard cell range does not match the session plan";
        }
        if (header.payloadBytes() != payload.length) {
            return "shard payload length does not match its header";
        }
        if (ShardHeader.crc32(payload) != header.checksum()) {
            return "shard payload checksum mismatch";
        }
        return null;
    }

    public boolean isComplete() {
        return received.isComplete();
    }

    /** @return 缺片号（断点续传时只补发这些片） */
    public int[] missingShards() {
        return received.missingShards();
    }

    /** @return 会话失败原因（冲突/畸形）；未失败为 null */
    public String failure() {
        return failure;
    }

    /**
     * 收齐且整体摘要通过后产出完整 QZBP 字节；只产出一次，校验失败抛出且不留半成品。
     * 完整来源的开放（已校验租约）由调用方在拿到字节后按既有验证屏障建立。
     */
    public byte[] assemble() throws IOException {
        requireOpen();
        if (failure != null) throw new IllegalStateException("Upload reception already failed: " + failure);
        if (!isComplete()) {
            throw new IllegalStateException("Upload incomplete: "
                + received.receivedCount() + "/" + plan.shardCount());
        }
        if (produced) {
            throw new IllegalStateException("Upload archive was already handed out");
        }
        // written 是 long 累计，上界可达 2^31（4096 片 × 512 KiB）超出 int 域：(int) 先截断成负数
        // 会让 addExact 的防线失效、退化成 NegativeArraySizeException。toIntExact 在分配前响亮拒绝。
        byte[] archive = new byte[Math.addExact(headerBytes.length, Math.toIntExact(written))];
        int cursor = headerBytes.length;
        System.arraycopy(headerBytes, 0, archive, 0, headerBytes.length);
        for (int shard = 0; shard < plan.shardCount(); shard++) {
            sink.seek(fileOffsets[shard]);
            sink.readFully(archive, cursor, payloadBytes[shard]);
            cursor += payloadBytes[shard];
        }
        // 整体校验（header 纳入双方相同口径）：失败即会话失败，不产出半成品蓝图，也不可重试出结果。
        if (!BlueprintDigest.matches(BlueprintDigest.sha256(archive), expectedDigest)) {
            failure = "archive failed its overall digest check";
            throw new BlueprintFormatException("Upload archive failed its overall digest check");
        }
        produced = true;
        return archive;
    }

    /** 取消/收敛：只清理本会话的临时片存储（完成、失败、取消均收敛清理）；close 幂等。 */
    @Override public void close() throws IOException {
        if (closed) return;
        closed = true;
        sink.close();
        store.close();
    }

    private void requireOpen() {
        if (closed) throw new IllegalStateException("Upload reception is closed");
    }
}
