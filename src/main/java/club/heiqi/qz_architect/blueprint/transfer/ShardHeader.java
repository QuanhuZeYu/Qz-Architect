package club.heiqi.qz_architect.blueprint.transfer;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.zip.CRC32;

import club.heiqi.qz_architect.blueprint.io.BlueprintFormatException;
import club.heiqi.qz_architect.blueprint.io.VarInts;

/**
 * 传输片的片头（设计稿 2.10 / S7）：每片自带，便于独立校验与乱序处理。
 *
 * <p><b>字段</b>：片序号 / 总片数 / 本片覆盖的 cell 区间 {@code [fromCell, toCell)} / 有效字节数 /
 * 片校验（CRC32）。第 0 片额外承担"整份摘要与 header"的载体（由传输层消息族表达，不在本类里）。</p>
 *
 * <p><b>格式</b>：magic + version + 五个 VarUInt63 + CRC32（raw UInt32）。magic/version 与 QZBP 的
 * VarInt 风格一致（{@link VarInts}），并做最小编码校验——片头是不可信输入，畸形帧必须按类型拒绝，
 * 不得静默截断。</p>
 *
 * <p><b>与 QZBP 的关系</b>：片头是<b>传输层</b>字段，不改 QZBP 格式与版本（设计稿 七-12 的裁定口径：
 * 片结构不落盘到 QZBP 内部；"存档即分片"另属格式变更）。</p>
 */
public final class ShardHeader {

    /** "QZSH"：片帧魔数。 */
    private static final long MAGIC = 0x515A5348L;
    private static final long VERSION = 1L;

    private final int shardIndex;
    private final int shardCount;
    private final long fromCell;
    private final long toCell;
    private final int payloadBytes;
    private final long checksum;
    /** 本片头编码后的字节数（{@link #decode} 时记录，供载荷切分）。 */
    private final int headerBytes;

    private ShardHeader(
        int shardIndex,
        int shardCount,
        long fromCell,
        long toCell,
        int payloadBytes,
        long checksum,
        int headerBytes) {
        this.shardIndex = shardIndex;
        this.shardCount = shardCount;
        this.fromCell = fromCell;
        this.toCell = toCell;
        this.payloadBytes = payloadBytes;
        this.checksum = checksum;
        this.headerBytes = headerBytes;
    }

    /**
     * 构造片头（编码侧）。
     *
     * @param shardIndex   片序号
     * @param shardCount   总片数
     * @param fromCell     起始 cell（含）
     * @param toCell       结束 cell（不含）
     * @param payloadBytes 本片有效字节数
     * @param checksum     载荷的 CRC32
     * @return 片头
     */
    public static ShardHeader of(
        int shardIndex, int shardCount, long fromCell, long toCell, int payloadBytes, long checksum) {
        if (shardIndex < 0) {
            throw new IllegalArgumentException("Shard index must not be negative: " + shardIndex);
        }
        if (shardCount <= 0) {
            throw new IllegalArgumentException("Shard count must be positive: " + shardCount);
        }
        if (shardIndex >= shardCount) {
            throw new IllegalArgumentException("Shard index is outside the shard count: " + shardIndex);
        }
        if (fromCell < 0L || toCell < fromCell) {
            throw new IllegalArgumentException("Shard cell range is reversed: " + fromCell + ".." + toCell);
        }
        if (payloadBytes < 0) {
            throw new IllegalArgumentException("Payload length must not be negative: " + payloadBytes);
        }
        return new ShardHeader(shardIndex, shardCount, fromCell, toCell, payloadBytes, checksum, -1);
    }

    public int shardIndex() {
        return shardIndex;
    }

    public int shardCount() {
        return shardCount;
    }

    public long fromCell() {
        return fromCell;
    }

    public long toCell() {
        return toCell;
    }

    public int payloadBytes() {
        return payloadBytes;
    }

    public long checksum() {
        return checksum;
    }

    /** @return 片头自身编码后的字节数 */
    public int headerBytes() {
        return headerBytes;
    }

    /** 编码片头。 */
    public byte[] encode() {
        ByteArrayOutputStream output = new ByteArrayOutputStream(32);
        try {
            VarInts.writeRawUInt32(output, MAGIC);
            VarInts.writeVarUInt63(output, VERSION);
            VarInts.writeVarUInt63(output, shardIndex);
            VarInts.writeVarUInt63(output, shardCount);
            VarInts.writeVarUInt63(output, fromCell);
            VarInts.writeVarUInt63(output, toCell);
            VarInts.writeVarUInt63(output, payloadBytes);
            VarInts.writeRawUInt32(output, checksum);
        } catch (IOException impossible) {
            throw new IllegalStateException("In-memory shard header encoding must not fail", impossible);
        }
        return output.toByteArray();
    }

    /** 拼出完整片帧（片头 + 载荷），并校验载荷长度与校验和一致。 */
    public byte[] frame(byte[] payload) {
        if (payload == null) {
            throw new IllegalArgumentException("Shard payload must not be null");
        }
        if (payload.length != payloadBytes) {
            throw new IllegalArgumentException(
                "Shard payload length mismatch: " + payload.length + " vs " + payloadBytes);
        }
        if (crc32(payload) != checksum) {
            throw new IllegalArgumentException("Shard payload checksum mismatch");
        }
        byte[] encoded = encode();
        byte[] frame = new byte[encoded.length + payload.length];
        System.arraycopy(encoded, 0, frame, 0, encoded.length);
        System.arraycopy(payload, 0, frame, encoded.length, payload.length);
        return frame;
    }

    /** 从片帧解析片头（不消费载荷；畸形帧抛 {@link BlueprintFormatException}）。 */
    public static ShardHeader decode(byte[] frame) throws IOException {
        if (frame == null) {
            throw new IllegalArgumentException("Shard frame must not be null");
        }
        ByteArrayInputStream input = new ByteArrayInputStream(frame);
        try {
            long magic = VarInts.readRawUInt32(input);
            if (magic != MAGIC) {
                throw new BlueprintFormatException("Shard frame magic does not match");
            }
            long version = VarInts.readVarUInt63(input);
            if (version != VERSION) {
                throw new BlueprintFormatException("Unsupported shard frame version: " + version);
            }
            long shardIndex = VarInts.readVarUInt63(input);
            long shardCount = VarInts.readVarUInt63(input);
            long fromCell = VarInts.readVarUInt63(input);
            long toCell = VarInts.readVarUInt63(input);
            long payloadBytes = VarInts.readVarUInt63(input);
            long checksum = VarInts.readRawUInt32(input);
            if (shardIndex > Integer.MAX_VALUE || shardCount > Integer.MAX_VALUE || payloadBytes > Integer.MAX_VALUE) {
                throw new BlueprintFormatException("Shard frame field exceeds its integer domain");
            }
            if (shardCount <= 0L || shardIndex >= shardCount) {
                throw new BlueprintFormatException("Shard frame index is outside its shard count");
            }
            if (toCell < fromCell) {
                throw new BlueprintFormatException("Shard frame cell range is reversed");
            }
            // 这里只解片头：片头本身可以单独传输（长度一致性由 payloadOf 在完整帧上校验）
            int headerBytes = frame.length - input.available();
            return new ShardHeader(
                (int) shardIndex, (int) shardCount, fromCell, toCell, (int) payloadBytes, checksum, headerBytes);
        } catch (BlueprintFormatException malformed) {
            // 自己的拒绝原因（坏 magic / 坏版本 / 字段越域）原样上抛：早期版本把它们一并吞成
            // "truncated"，排错时看不出到底坏在哪（第 64 路 R64-O1）。
            throw malformed;
        } catch (IOException truncated) {
            throw new BlueprintFormatException("Shard frame is truncated", truncated);
        }
    }

    /** 从片帧取出载荷（校验 CRC32；不一致抛 {@link BlueprintFormatException}）。 */
    public static byte[] payloadOf(byte[] frame) throws IOException {
        ShardHeader header = decode(frame);
        int available = frame.length - header.headerBytes;
        if (available != header.payloadBytes) {
            throw new BlueprintFormatException(
                "Shard frame payload length mismatch: " + available + " vs " + header.payloadBytes);
        }
        byte[] payload = new byte[header.payloadBytes];
        System.arraycopy(frame, header.headerBytes, payload, 0, header.payloadBytes);
        if (crc32(payload) != header.checksum) {
            throw new BlueprintFormatException("Shard payload checksum does not match");
        }
        return payload;
    }

    /** 计算 CRC32（无符号 32 位）。 */
    public static long crc32(byte[] payload) {
        CRC32 crc = new CRC32();
        crc.update(payload, 0, payload.length);
        return crc.getValue();
    }

    @Override
    public String toString() {
        return "ShardHeader[" + shardIndex + "/" + shardCount + ", cells " + fromCell + ".." + toCell
            + ", bytes=" + payloadBytes + "]";
    }
}
