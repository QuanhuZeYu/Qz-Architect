package club.heiqi.qz_architect.core.storage;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Path;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.RecordRef;

public interface ContentWriteSession extends Closeable {
    void append(ContentRecord record) throws IOException;
    void appendPage(long x, long y, long z, RecordRef[] cells) throws IOException;
    Path finish() throws IOException;
}
