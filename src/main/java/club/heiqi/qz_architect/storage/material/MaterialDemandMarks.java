package club.heiqi.qz_architect.storage.material;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** 组合只遍历一次，正式叶只认领一个实际格位；稀疏位图落盘，内存固定保留四个小块。 */
final class MaterialDemandMarks implements AutoCloseable {

    private static final int BLOCK_BYTES = 4096, MAX_BLOCKS = 4;
    private final Path path;
    private final FileChannel file;
    private final long records, cells, cellBase, ownerBase;
    private final Map<Long, Block> blocks = new LinkedHashMap<>(8, 0.75f, true);

    MaterialDemandMarks(Path directory, long records, long cells) throws IOException {
        this.records = records;
        this.cells = cells;
        cellBase = Math.addExact(records, 7) / 8;
        long bitmapBytes = Math.addExact(cellBase, Math.addExact(cells, 7) / 8);
        ownerBase = Math.multiplyExact(Math.addExact(bitmapBytes, BLOCK_BYTES - 1) / BLOCK_BYTES, BLOCK_BYTES);
        path = directory.resolve("material-visits-" + UUID.randomUUID() + ".tmp");
        try {
            file = FileChannel.open(
                path,
                StandardOpenOption.CREATE_NEW,
                StandardOpenOption.READ,
                StandardOpenOption.WRITE,
                StandardOpenOption.SPARSE);
        } catch (IOException | RuntimeException | Error failure) {
            try {
                Files.deleteIfExists(path);
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    boolean firstGroup(long record) throws IOException {
        return !bit(record, records, 0, true);
    }

    boolean firstCell(long cell, long record) throws IOException {
        if (record < 0 || record >= records) throw new IOException("材料组成叶引用越界");
        boolean previous = bit(cell, cells, cellBase, true);
        long offset = Math.addExact(ownerBase, Math.multiplyExact(cell, Long.BYTES));
        Block block = block(offset / BLOCK_BYTES);
        int index = (int) (offset % BLOCK_BYTES);
        ByteBuffer buffer = ByteBuffer.wrap(block.bytes);
        if (previous) {
            if (buffer.getLong(index) != record) throw new IOException("同一实际格位存在不同材料叶记录：" + cell);
        } else {
            buffer.putLong(index, record);
            block.dirty = true;
        }
        return !previous;
    }

    boolean hasCell(long cell) throws IOException {
        return bit(cell, cells, cellBase, false);
    }

    private boolean bit(long ordinal, long limit, long base, boolean mark) throws IOException {
        if (ordinal < 0 || ordinal >= limit) throw new IOException("材料组成去重位置越界");
        long offset = Math.addExact(base, ordinal >>> 3), key = offset / BLOCK_BYTES;
        Block block = block(key);
        int index = (int) (offset % BLOCK_BYTES), mask = 1 << (ordinal & 7);
        boolean previous = (block.bytes[index] & mask) != 0;
        if (mark && !previous) {
            block.bytes[index] |= mask;
            block.dirty = true;
        }
        return previous;
    }

    private Block block(long key) throws IOException {
        Block block = blocks.get(key);
        if (block == null) {
            if (blocks.size() == MAX_BLOCKS) {
                Long oldest = blocks.keySet()
                    .iterator()
                    .next();
                flush(oldest, blocks.get(oldest));
                blocks.remove(oldest);
            }
            block = new Block();
            ByteBuffer buffer = ByteBuffer.wrap(block.bytes);
            long position = key * BLOCK_BYTES;
            while (buffer.hasRemaining()) {
                int count = file.read(buffer, position + buffer.position());
                if (count < 0) break;
                if (count == 0) throw new IOException("材料去重位图读取未推进");
            }
            blocks.put(key, block);
        }
        return block;
    }

    private void flush(long key, Block block) throws IOException {
        if (!block.dirty) return;
        ByteBuffer buffer = ByteBuffer.wrap(block.bytes);
        long position = key * BLOCK_BYTES;
        while (buffer.hasRemaining())
            if (file.write(buffer, position + buffer.position()) == 0) throw new IOException("材料去重位图写入未推进");
    }

    private static final class Block {

        final byte[] bytes = new byte[BLOCK_BYTES];
        boolean dirty;
    }

    @Override
    public void close() throws IOException {
        blocks.clear();
        IOException failure = null;
        try {
            file.close();
        } catch (IOException error) {
            failure = error;
        }
        try {
            Files.deleteIfExists(path);
        } catch (IOException error) {
            if (failure == null) failure = error;
            else failure.addSuppressed(error);
        }
        if (failure != null) throw failure;
    }
}
