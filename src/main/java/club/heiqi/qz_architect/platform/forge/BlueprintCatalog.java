package club.heiqi.qz_architect.platform.forge;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import club.heiqi.qz_architect.core.library.BlueprintLibrary;
import club.heiqi.qz_architect.core.library.BlueprintSummary;
import club.heiqi.qz_architect.core.storage.ContentReader;
import club.heiqi.qz_architect.core.tool.SingleplayerSession.LibraryPage;
import club.heiqi.qz_architect.storage.binary.BodyReader;
import club.heiqi.qz_architect.storage.png.PngCardReader;

/** 后台分片检索目录；按 UUID 选出最前一页，只持有本页和一条后继。 */
final class BlueprintCatalog implements Closeable {

    private static final int PAGE_SIZE = 32, MAX_READS = 8, ENTRIES_PER_STEP = 64, HEADERS_PER_STEP = 4;
    private final Path cards;
    private final BlueprintLibrary library;
    private final BooleanSupplier active;
    private final Set<ReadSession> reads = new HashSet<>();
    private volatile boolean closed;

    BlueprintCatalog(Path cards, BlueprintLibrary library, BooleanSupplier active) {
        this.cards = cards;
        this.library = library;
        this.active = active;
    }

    /** 创建不执行 I/O；同一会话的 advance/close 由原文件工作者串行调用。 */
    ReadSession beginRead(String query, UUID cursor) throws IOException {
        synchronized (reads) {
            if (closed || !active.getAsBoolean()) throw new IOException("单人会话已关闭");
            if (reads.size() >= MAX_READS) throw new IOException("蓝图库查询正在处理，请稍后重试");
            ReadSession read = new ReadSession(query, cursor);
            reads.add(read);
            return read;
        }
    }

    final class ReadSession implements Closeable {

        private final String query;
        private final UUID cursor;
        private final TreeMap<UUID, BlueprintSummary> selected = new TreeMap<>();
        private DirectoryStream<Path> stream;
        private Iterator<Path> iterator;
        private LibraryPage result;
        private volatile boolean cancelled;
        private boolean ended;
        private long visited;

        private ReadSession(String query, UUID cursor) {
            this.query = query;
            this.cursor = cursor;
        }

        long visited() {
            return visited;
        }

        void cancel() {
            cancelled = true;
        }

        private boolean usable() {
            return !cancelled && !closed
                && active.getAsBoolean()
                && !Thread.currentThread()
                    .isInterrupted();
        }

        private void check() throws IOException {
            if (!usable()) throw new IOException("蓝图库查询已取消或会话已关闭");
        }

        /** 未完成返回 null；让出后须排到队尾，保证目录管理及其他查询取得执行机会。 */
        LibraryPage advance(long deadline) throws IOException {
            if (ended) {
                if (result != null) return result;
                throw new IOException("蓝图库查询已关闭");
            }
            try {
                check();
                if (System.nanoTime() >= deadline) return null;
                if (stream == null) {
                    stream = Files.newDirectoryStream(cards, "*.png");
                    iterator = stream.iterator();
                }
                int entries = 0, headers = 0;
                while (entries < ENTRIES_PER_STEP && headers < HEADERS_PER_STEP && System.nanoTime() < deadline) {
                    check();
                    if (!iterator.hasNext()) return finish();
                    Path file = iterator.next();
                    entries++;
                    visited = Math.incrementExact(visited);
                    String name = file.getFileName()
                        .toString();
                    UUID id;
                    try {
                        id = UUID.fromString(name.substring(0, name.length() - 4));
                    } catch (IllegalArgumentException error) {
                        continue;
                    }
                    if (!name.equals(id + ".png") || cursor != null && id.compareTo(cursor) <= 0) continue;
                    if (selected.size() > PAGE_SIZE && id.compareTo(selected.lastKey()) >= 0) continue;
                    headers++;
                    BlueprintSummary summary;
                    try (PngCardReader card = PngCardReader.openStreaming(library.file(id), this::usable);
                        ContentReader body = new BodyReader(card, 0, this::usable)) {
                        if (!card.identity().id.equals(id)) throw new IOException("文件名与蓝图 UUID 不一致");
                        summary = new BlueprintSummary(
                            card.identity(),
                            card.owner(),
                            card.name(),
                            card.world(),
                            card.length(),
                            body.sizeX(),
                            body.sizeY(),
                            body.sizeZ());
                    } catch (IOException | RuntimeException error) {
                        throw new IOException("卡片读取失败：" + id, error);
                    }
                    check();
                    if (!query.isEmpty() && !summary.name.toLowerCase(Locale.ROOT)
                        .contains(query)
                        && !id.toString()
                            .contains(query))
                        continue;
                    if (selected.size() == PAGE_SIZE + 1 && !selected.containsKey(id)) selected.pollLastEntry();
                    selected.put(id, summary);
                }
                return null;
            } catch (IOException | RuntimeException error) {
                try {
                    close();
                } catch (IOException cleanup) {
                    error.addSuppressed(cleanup);
                }
                throw error;
            }
        }

        private LibraryPage finish() throws IOException {
            check();
            List<BlueprintSummary> values = new ArrayList<>(PAGE_SIZE);
            for (BlueprintSummary summary : selected.values()) {
                if (values.size() == PAGE_SIZE) break;
                values.add(summary);
            }
            UUID next = selected.size() > PAGE_SIZE ? values.get(values.size() - 1).identity.id : null;
            LibraryPage page = new LibraryPage(values, next);
            close();
            result = page;
            return page;
        }

        @Override
        public void close() throws IOException {
            if (ended) return;
            ended = true;
            cancelled = true;
            selected.clear();
            try {
                if (stream != null) stream.close();
            } finally {
                stream = null;
                iterator = null;
                synchronized (reads) {
                    reads.remove(this);
                }
            }
        }
    }

    /** 宿主可即时取消；目录句柄由原工作者的关闭尾任务回收。 */
    void cancel() {
        closed = true;
    }

    @Override
    public void close() throws IOException {
        List<ReadSession> closing;
        synchronized (reads) {
            closed = true;
            closing = new ArrayList<>(reads);
        }
        IOException failure = null;
        for (ReadSession read : closing) try {
            read.close();
        } catch (IOException | RuntimeException error) {
            IOException cleanup = error instanceof IOException ? (IOException) error
                : new IOException("关闭蓝图库目录句柄失败", error);
            if (failure == null) failure = cleanup;
            else failure.addSuppressed(cleanup);
        }
        if (failure != null) throw failure;
    }
}
