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
 * <p><b>声明总长是收片的强制预算</b>：接收器持有会话声明的整档字节数，累计收片与最终产出都不得超过
 * 它——超限在<b>接收期</b>即失败；收齐但长度与声明不符也在产出前失败，不靠交付时由调用方发现。
 * 片数与三个 per-shard 数组的资源成本在分配前由该声明约束（每片至少承载 1 个完整 cell、每个 cell
 * 至少 1 字节，故片数不可能超过声明的 cell 字节预算）；绝对片数上界另由受理期按协议
 * {@code MAX_UPLOAD_SHARDS} 夹取。</p>
 *
 * <p>取消只清理本会话拥有的资源（临时片存储），不删除库中蓝图，不自动取消已独立建立的放置作业。
 * 片大小配置变化作用于新会话；在途会话的计划不可变。</p>
 */
public final class UploadReception implements AutoCloseable {

    private final ShardPlan plan;
    private final byte[] headerBytes;
    private final byte[] expectedDigest;
    /** 声明总长减去头部后的 cell 字节预算：收片与产出都不得越过它。 */
    private final long cellBudgetBytes;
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

    /**
     * @param directory      临时片存储目录
     * @param plan           统一 cell 计划（片数与片界由它决定）
     * @param totalBytes     会话声明的整档字节数（服务端受理期已按可信上限校验过）
     * @param headerBytes    QZBP 头部字节（重组时排在所有片载荷之前）
     * @param expectedDigest 整档摘要
     * @throws BlueprintFormatException 声明自相矛盾（头部吃光预算，或片数的资源成本超出声明）
     */
    public UploadReception(Path directory, ShardPlan plan, long totalBytes, byte[] headerBytes, byte[] expectedDigest)
        throws IOException {
        this.plan = Objects.requireNonNull(plan, "plan");
        this.headerBytes = Objects.requireNonNull(headerBytes, "headerBytes").clone();
        this.expectedDigest = Objects.requireNonNull(expectedDigest, "expectedDigest").clone();
        // 头部是档案真前缀（与 CreateIntent 同口径）：预算非正即声明自相矛盾
        this.cellBudgetBytes = totalBytes - this.headerBytes.length;
        if (totalBytes <= 0L || cellBudgetBytes <= 0L) {
            throw new BlueprintFormatException("Upload declares " + totalBytes + " bytes with a "
                + this.headerBytes.length + "-byte header: no room for any cell");
        }
        // 片数的资源成本必须由可信声明约束（审查 P1-4）：位图与三个 per-shard 数组都按声明片数分配，
        // 而片数完全由客户端声明决定。每片至少承载 1 个完整 cell、每个 cell 至少 1 字节，所以片数
        // 不可能超过 cell 字节预算——这是分配前唯一可用的可信关系；超限明确拒绝，不靠捕获 OOM。
        // 绝对片数上界（与协议 UploadStatus 位图字段同源）由受理期在构造本会话之前夹取。
        if ((long) plan.shardCount() > cellBudgetBytes) {
            throw new BlueprintFormatException("Upload plan declares " + plan.shardCount()
                + " shards for a " + cellBudgetBytes + "-byte cell budget");
        }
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
        if (problem == null && payload.length > cellBudgetBytes - written) {
            // 声明总长是强制预算（审查 P1-5）：超限在**接收期**即失败，不能等收齐后按实际累计量
            // 整包分配、再在交付时才发现长度不符（那时缓存已写、DONE 已发）。
            problem = "shard payload exceeds the declared upload budget: " + (written + payload.length)
                + " > " + cellBudgetBytes;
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
        // 收齐只证明片都在，不证明字节数就是声明的那份（审查 P1-5）：长度在分配整档之前先对声明量，
        // 不符即会话失败——不能产出一份短/长的字节，更不能让调用方在交付后才发现长度不对。
        if (written != cellBudgetBytes) {
            failure = "upload received " + written + " of " + cellBudgetBytes + " declared cell bytes";
            throw new BlueprintFormatException("Upload archive length does not match its declaration: "
                + (headerBytes.length + written) + " != " + (headerBytes.length + cellBudgetBytes));
        }
        // 分配上界取声明量：header + cell 预算 = totalBytes（受理期已夹在 int 域内），toIntExact 仍留着
        // 响亮拒绝的职责；绝不按实际累计量分配。
        byte[] archive = new byte[Math.toIntExact(headerBytes.length + cellBudgetBytes)];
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
