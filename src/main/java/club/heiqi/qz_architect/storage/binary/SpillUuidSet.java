package club.heiqi.qz_architect.storage.binary;

import java.io.Closeable;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Path;
import java.util.UUID;

/** 首次符合选区的来源 UUID 集合；同位置不同 UUID 仍独立，集合完全落盘。 */
final class SpillUuidSet implements Closeable {
    private static final int BUCKETS=4096, ROW_SIZE=24;
    private final RandomAccessFile heads, rows;
    SpillUuidSet(Path directory) throws IOException {
        RandomAccessFile h=null,r=null;
        try {
            h=new RandomAccessFile(directory.resolve("entity-uuid-heads.tmp").toFile(),"rw");
            r=new RandomAccessFile(directory.resolve("entity-uuids.tmp").toFile(),"rw");
            h.setLength(0); h.setLength(BUCKETS*8L); r.setLength(0);
        } catch (IOException | RuntimeException failure) {
            if (h!=null) try { h.close(); } catch (IOException e) { failure.addSuppressed(e); }
            if (r!=null) try { r.close(); } catch (IOException e) { failure.addSuppressed(e); }
            throw failure;
        }
        heads=h; rows=r;
    }
    boolean add(UUID uuid) throws IOException {
        long bucket=(uuid.hashCode() & (BUCKETS-1))*8L; heads.seek(bucket); long head=heads.readLong(),link=head;
        while (link!=0) {
            rows.seek(link-1); long next=rows.readLong(),most=rows.readLong(),least=rows.readLong();
            if (most==uuid.getMostSignificantBits() && least==uuid.getLeastSignificantBits()) return false;
            link=next;
        }
        long offset=rows.length(); rows.seek(offset); rows.writeLong(head); rows.writeLong(uuid.getMostSignificantBits()); rows.writeLong(uuid.getLeastSignificantBits());
        heads.seek(bucket); heads.writeLong(offset+1); return true;
    }
    @Override public void close() throws IOException { try { heads.close(); } finally { rows.close(); } }
}
