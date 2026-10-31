package club.heiqi.qz_architect.storage.png;

import java.io.Closeable;
import java.io.IOException;

/** PNG 定位层直接提供连续本体字节。 */
public interface BodyByteSource extends Closeable {

    long length();

    void readFully(long offset, byte[] target, int start, int length) throws IOException;
}
