package club.heiqi.qz_architect.storage.binary;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;

/** 本体帧的字段布局与校验由解码和额度预检共用。 */
final class BodyFrameHeader {

    static final int BYTES = Integer.BYTES * 2 + Byte.BYTES;
    final int rawLength, storedLength, encoding;

    BodyFrameHeader(int rawLength, int storedLength, int encoding) {
        this.rawLength = rawLength;
        this.storedLength = storedLength;
        this.encoding = encoding;
    }

    static BodyFrameHeader read(DataInput in, int frameLength) throws IOException {
        int rawLength = in.readInt(), storedLength = in.readInt(), encoding = in.readUnsignedByte();
        if (rawLength < 0 || rawLength > ValueCodec.MAX_BYTES || storedLength != frameLength - BYTES)
            throw new IOException("非法片段长度");
        if (encoding == 0 && rawLength != storedLength) throw new IOException("原始片段长度错误");
        if (encoding != 0 && encoding != 1) throw new IOException("未知压缩编码");
        return new BodyFrameHeader(rawLength, storedLength, encoding);
    }

    void write(DataOutput out) throws IOException {
        out.writeInt(rawLength);
        out.writeInt(storedLength);
        out.writeByte(encoding);
    }

    int frameLength() {
        return BYTES + storedLength;
    }
}
