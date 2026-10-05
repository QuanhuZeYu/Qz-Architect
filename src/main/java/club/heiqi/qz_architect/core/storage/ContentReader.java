package club.heiqi.qz_architect.core.storage;

import java.io.Closeable;
import java.io.IOException;
import club.heiqi.qz_architect.core.content.ContentRecord;

public interface ContentReader extends Closeable {
    long sizeX();
    long sizeY();
    long sizeZ();
    void readCells(long minX, long minY, long minZ, long maxX, long maxY, long maxZ, CellConsumer receiver) throws IOException;
    interface CellConsumer {
        void accept(long x, long y, long z, ContentRecord content) throws IOException;
    }
}
