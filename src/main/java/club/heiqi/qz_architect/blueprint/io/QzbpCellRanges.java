package club.heiqi.qz_architect.blueprint.io;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;

/**
 * 可信 QZBP 解析提供的完整 cell 区间（§8.1）：顺序解析一次（解码即验证），记录每个 cell 在
 * 档案字节中的 [offset, offset+length)，并核对 cell 流连续紧凑。统一传输片从这里切
 * 「完整 cell 边界」的字节区间；不新造另一份蓝图格式与 cell 模型——解析走既有
 * {@link QzbpBinaryCodec.CellReader}。
 */
public final class QzbpCellRanges {

    private final BlueprintHeader header;
    private final long[] offsets;
    private final int[] lengths;
    private final int headerBytes;

    private QzbpCellRanges(BlueprintHeader header, long[] offsets, int[] lengths, int headerBytes) {
        this.header = header;
        this.offsets = offsets;
        this.lengths = lengths;
        this.headerBytes = headerBytes;
    }

    public static QzbpCellRanges scan(byte[] archive, BlueprintDecodePolicy policy) throws IOException {
        Objects.requireNonNull(archive, "archive");
        Objects.requireNonNull(policy, "policy");
        ByteArrayInputStream input = new ByteArrayInputStream(archive);
        QzbpBinaryCodec.CellReader reader = new QzbpBinaryCodec.CellReader(input, policy);
        BlueprintHeader header = reader.getHeader();
        long cellCount = header.getCellCount();
        if (cellCount > Integer.MAX_VALUE) {
            throw new BlueprintTooLargeException("QZBP cell count exceeds its integer domain: " + cellCount);
        }
        int count = (int) cellCount;
        long[] offsets = new long[count];
        int[] lengths = new int[count];
        int headerBytes = count == 0 ? archive.length : -1;
        for (int i = 0; i < count; i++) {
            long before = archive.length - input.available();
            reader.readNext();
            long after = archive.length - input.available();
            if (i == 0) {
                headerBytes = (int) before;
            } else if (offsets[i - 1] + lengths[i - 1] != before) {
                throw new BlueprintFormatException("QZBP cell stream is not contiguous at cell " + i);
            }
            offsets[i] = before;
            lengths[i] = (int) (after - before);
        }
        reader.complete();
        return new QzbpCellRanges(header, offsets, lengths, headerBytes);
    }

    public BlueprintHeader header() {
        return header;
    }

    public long cellCount() {
        return offsets.length;
    }

    /** @return 头部（首个 cell 之前）的字节数；整体摘要把 header 纳入同一口径 */
    public int headerBytes() {
        return headerBytes;
    }

    /** @return 该 cell 的编码字节长度（单 cell 超通道容量时的拒绝依据） */
    public int lengthOf(long cellIndex) {
        requireCell(cellIndex);
        return lengths[(int) cellIndex];
    }

    /**
     * @param fromCell 起始 cell（含）
     * @param toCell   结束 cell（不含）；与 fromCell 相等时为空区间
     * @return [fromCell, toCell) 全部 cell 的连续字节区间（相对档案起点）
     */
    public Range rangeOf(long fromCell, long toCell) {
        if (fromCell < 0L || toCell < fromCell || toCell > offsets.length) {
            throw new IllegalArgumentException("Cell range is outside the archive: " + fromCell + ".." + toCell);
        }
        if (fromCell == toCell) {
            return new Range(0L, 0);
        }
        long offset = offsets[(int) fromCell];
        long end = offsets[(int) toCell - 1] + lengths[(int) toCell - 1];
        return new Range(offset, (int) (end - offset));
    }

    private void requireCell(long cellIndex) {
        if (cellIndex < 0L || cellIndex >= offsets.length) {
            throw new IllegalArgumentException("Cell index is outside the archive: " + cellIndex);
        }
    }

    /** 档案内一段连续字节区间。 */
    public static final class Range {
        private final long offset;
        private final int length;

        Range(long offset, int length) {
            this.offset = offset;
            this.length = length;
        }

        public long offset() {
            return offset;
        }

        public int length() {
            return length;
        }
    }
}
