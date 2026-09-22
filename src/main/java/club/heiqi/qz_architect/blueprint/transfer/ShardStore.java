package club.heiqi.qz_architect.blueprint.transfer;

import java.io.Closeable;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Objects;

/**
 * 片存储：把逐 cell 的编码字节按 {@link ShardPlan} 切分，顺序落到<b>临时文件</b>，内存只保留片索引
 * （偏移 / 长度 / CRC32）；完整 cell 直接串行写入文件，不保留跨 cell 片缓冲。
 *
 * <p><b>为什么落文件而不是内存</b>：设计稿 2.10 的验收判据之一是"服务端峰值内存与档案体积无关"。
 * 整份驻留（既有 {@code LimitedOutputStream} 路径）恰好违反这一条，而"当前片编码完即交网络层"又
 * 无法支持重传（片发出去就没了）。落临时文件同时满足两点：内存有界、片可重传可乱序读。</p>
 *
 * <p><b>片载荷是什么</b>：本类只承载"cell 编码字节"的切分；QZBP header 与整份摘要由传输层消息族
 * 另行传递（设计稿 2.10 的"第 0 片带 header 与整体摘要"由上层拼装，不在本类里）。</p>
 *
 * <p><b>整体摘要</b>：边写边算 SHA-256（{@link #overallDigest()}），供接收侧在全部片到齐后做整体校验。</p>
 *
 * <p><b>生命周期</b>：{@link #create} → 反复 {@link #appendCell} → {@link #complete} →
 * 任意次 {@link #readShardFrame} → {@link #close}（删除临时件）。取消或超时后直接 {@code close}
 * 即可回收。</p>
 */
public final class ShardStore implements Closeable {

    private final ShardPlan plan;
    private final Path file;
    private final club.heiqi.qz_architect.blueprint.io.TemporaryFileLease lease;
    private final RandomAccessFile handle;
    private final MessageDigest digest;
    private final byte[] headerBytes;
    private final long[] offsets;
    private final int[] lengths;
    private final long[] checksums;

    private final java.util.zip.CRC32 currentChecksum = new java.util.zip.CRC32();
    private int currentLength;
    private long currentOffset;
    private int currentShard = -1;
    private int writtenShards;
    private long totalBytes;
    /** 已追加的 cell 数：{@link #complete} 用它判定「喂满才允许收尾」。 */
    private long appendedCells;
    private boolean completed;
    private boolean closed;
    private boolean cleanupComplete;
    /** 收尾时冻结的整份摘要（{@link MessageDigest#digest()} 会终结摘要器，不能反复调用）。 */
    private byte[] digestSnapshot;

    private ShardStore(ShardPlan plan, club.heiqi.qz_architect.blueprint.io.TemporaryFileLease lease,
        RandomAccessFile handle, MessageDigest digest, byte[] headerBytes) {
        this.plan = plan;
        this.lease = lease;
        this.file = lease.path();
        this.handle = handle;
        this.digest = digest;
        this.headerBytes = headerBytes;
        this.offsets = new long[plan.shardCount()];
        this.lengths = new int[plan.shardCount()];
        this.checksums = new long[plan.shardCount()];
    }

    /**
     * 在指定目录下建一份片存储（临时文件由本类创建与删除）。
     *
     * @param directory   存放临时件的目录（必须存在且可写）
     * @param plan        片划分
     * @param headerBytes QZBP header 字节（计入整份摘要，与接收侧校验口径一致）
     * @return 片存储
     */
    public static ShardStore create(Path directory, ShardPlan plan, byte[] headerBytes) throws IOException {
        Objects.requireNonNull(directory, "directory");
        Objects.requireNonNull(plan, "plan");
        Objects.requireNonNull(headerBytes, "headerBytes");
        club.heiqi.qz_architect.blueprint.io.TemporaryFileLease lease =
            club.heiqi.qz_architect.blueprint.io.TemporaryFileLease.create(directory);
        RandomAccessFile handle = null;
        try {
            handle = new RandomAccessFile(lease.path().toFile(), "rw");
            MessageDigest digest = sha256();
            // 整份档案摘要 = header + 全部 cell 字节：接收侧拿到的是这两段拼起来的 .qzbp 字节，
            // 摘要若不含 header，客户端「到齐后整体校验」在真实链路上永远失败。此前只 update cell 字节，
            // 第 67 路的端到端用例（真保留件 → 编排 → 解码器）实测到这条必然失败。
            digest.update(headerBytes, 0, headerBytes.length);
            return new ShardStore(plan, lease, handle, digest, headerBytes.clone());
        } catch (IOException | RuntimeException failure) {
            try {
                if (handle != null) handle.close();
                lease.close();
            } catch (IOException cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    /**
     * 追加一个 cell 的编码字节（调用方按 cell 索引顺序喂）。
     *
     * @param cellIndex cell 索引（必须与 {@link ShardPlan} 的顺序一致）
     * @param cellBytes 该 cell 的编码字节
     */
    public void appendCell(long cellIndex, byte[] cellBytes) throws IOException {
        requireOpen();
        if (completed) {
            throw new IllegalStateException("Shard store is already complete");
        }
        Objects.requireNonNull(cellBytes, "cellBytes");
        if (cellIndex != appendedCells) {
            throw new IllegalArgumentException(
                "Cell index is out of order: " + cellIndex + " but " + appendedCells + " was expected");
        }
        int shard = plan.shardOf(cellIndex);
        if (shard != currentShard) {
            flushCurrentShard();
            currentShard = shard;
            currentOffset = handle.length();
            currentLength = 0;
            currentChecksum.reset();
        }
        if (cellBytes.length > Integer.MAX_VALUE - currentLength) {
            throw new IOException("Shard payload exceeds signed int frame capacity");
        }
        // 串行 IO 直接追加完整 cell；片界只保存索引/CRC，不累计多 cell 内存缓冲。
        handle.seek(currentOffset + currentLength);
        handle.write(cellBytes);
        currentChecksum.update(cellBytes);
        currentLength += cellBytes.length;
        digest.update(cellBytes, 0, cellBytes.length);
        totalBytes += cellBytes.length;
        appendedCells++;
        if (cellIndex == plan.toCell(shard) - 1L) {
            flushCurrentShard();
            currentShard = -1;
        }
    }

    /**
     * 收尾：落最后一片并标记完成（幂等）。
     *
     * <p><b>完整性判据</b>：必须已经喂满 {@code plan.cellCount()} 个 cell 才允许收尾。第 64 路 R64-O3
     * 实测，早期版本少喂一格也静默接受，产出的片头 cell 区间与载荷不符——整体摘要照样算得出来，坏数据
     * 要到接收侧整体校验才暴露，等于把服务端的错推给客户端。这里改成当场拒绝。</p>
     */
    public void complete() throws IOException {
        requireOpen();
        if (completed) {
            return;
        }
        if (appendedCells != plan.cellCount()) {
            throw new IOException("Shard store is incomplete: appended " + appendedCells
                + " of " + plan.cellCount() + " cells");
        }
        flushCurrentShard();
        digestSnapshot = digest.digest();
        completed = true;
    }

    /** 捕获侧在创建索引数组前将此成本计入独立存储租约；不是全蓝图内容缓存。 */
    public static long retainedCost(ShardPlan plan, int headerLength) {
        return Math.addExact(512L, Math.addExact(Math.multiplyExact(20L, plan.shardCount()),
            Math.multiplyExact(2L, headerLength)));
    }

    public long retainedCost() { return retainedCost(plan, headerBytes.length); }

    /** @return 片数（空蓝图为 0） */
    public int shardCount() {
        return plan.shardCount();
    }

    /** @return 第 N 片的有效载荷字节数 */
    public long shardPayloadBytes(int shardIndex) {
        if (shardIndex < 0 || shardIndex >= writtenShards) {
            throw new IndexOutOfBoundsException("Shard is not written yet: " + shardIndex);
        }
        return lengths[shardIndex];
    }

    /** @return 整份 cell 字节数 */
    public long totalBytes() {
        return totalBytes;
    }

    /** @return 整份摘要（SHA-256，32 字节；供接收侧整体校验）；收尾前调用抛错。 */
    public byte[] overallDigest() {
        if (digestSnapshot == null) {
            throw new IllegalStateException("Shard store is not complete yet");
        }
        return digestSnapshot.clone();
    }

    /**
     * @return QZBP header 字节（整份摘要的前半段）
     *
     * <p>持久化时必须一起落盘：片文件只承载 cell 载荷，没有 header 就拼不出能被接收侧校验通过的档案
     * （第 68 路 R66-B1 的口径教训；批次 148 的库存储因此写入 header）。</p>
     */
    public byte[] headerBytes() {
        return headerBytes.clone();
    }

    /** @return 临时件路径（诊断用） */
    public Path file() {
        return file;
    }

    /**
     * 读出一片的完整帧（片头 + 载荷）。
     *
     * @param shardIndex 片号
     * @return 片帧
     */
    public byte[] readShardFrame(int shardIndex) throws IOException {
        requireOpen();
        if (shardIndex < 0 || shardIndex >= writtenShards) {
            throw new IndexOutOfBoundsException("Shard is not written yet: " + shardIndex);
        }
        byte[] payload = new byte[lengths[shardIndex]];
        handle.seek(offsets[shardIndex]);
        handle.readFully(payload);
        ShardHeader header = ShardHeader.of(
            shardIndex,
            plan.shardCount(),
            plan.fromCell(shardIndex),
            plan.toCell(shardIndex),
            payload.length,
            checksums[shardIndex]);
        return header.frame(payload);
    }

    @Override
    public void close() throws IOException {
        if (cleanupComplete) return;
        closed = true;
        handle.close();
        // 数据句柄关闭后，删除失败可经持久归属记录交接，不再依赖作业继续存在。
        lease.close();
        cleanupComplete = true;
    }

    private void flushCurrentShard() throws IOException {
        if (currentShard < 0 || currentLength == 0) return;
        offsets[currentShard] = currentOffset;
        lengths[currentShard] = currentLength;
        checksums[currentShard] = currentChecksum.getValue();
        writtenShards = Math.max(writtenShards, currentShard + 1);
        currentLength = 0;
    }

    private void requireOpen() {
        if (closed) {
            throw new IllegalStateException("Shard store is closed");
        }
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 must be available", impossible);
        }
    }
}
