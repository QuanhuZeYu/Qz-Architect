package club.heiqi.qz_architect.core.library;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import club.heiqi.qz_architect.core.capture.CaptureRequest;
import club.heiqi.qz_architect.storage.png.PngCardReader;
import club.heiqi.qz_architect.storage.png.PngCardWriter;

/** 正式文件只在完整卡片封口后公开；打包过程由捕获工作者按响应片推进。 */
public final class BlueprintLibrary {

    private final BlueprintIndex index;
    private final Path directory;

    /** 独立使用同步打开；游戏会话用共享索引在后台分片完成首次发现。 */
    public BlueprintLibrary(Path directory) throws IOException {
        this(new BlueprintIndex(directory));
        try (BlueprintIndex.Scan scan = index.scan()) {
            while (!scan.advance(Long.MAX_VALUE, () -> true)) {}
        }
    }

    public BlueprintLibrary(BlueprintIndex index) throws IOException {
        this.index = index;
        directory = index.directory();
        Files.createDirectories(directory);
    }

    public Path file(UUID id) {
        return index.file(id);
    }

    public Publication beginPublish(Path body, CaptureRequest request) throws IOException {
        return beginPublish(body, request, null);
    }

    /** 节点源图随卡片保存，不参与投影本体的身份计算。 */
    public Publication beginPublish(Path body, CaptureRequest request, byte[] model) throws IOException {
        return new Publication(body, request, model, null);
    }

    public Publication beginRevision(Path body, CaptureRequest request, byte[] model, BlueprintIndex.Revision old)
        throws IOException {
        return new Publication(body, request, model, java.util.Objects.requireNonNull(old));
    }

    public BlueprintIdentity publish(Path body, Path temporary, CaptureRequest request) throws IOException {
        try (Publication publication = beginPublish(body, request)) {
            BlueprintIdentity identity;
            do {
                identity = publication.advance(Long.MAX_VALUE, () -> true);
                if (Thread.currentThread()
                    .isInterrupted()) throw new java.io.InterruptedIOException("捕获发布已中断");
            } while (identity == null);
            return identity;
        }
    }

    public final class Publication implements java.io.Closeable {

        private final Path staged;
        private final BlueprintIndex.Revision original;
        private final String name, world;
        private final PngCardWriter.WriteSession writer;
        private BlueprintIdentity published;
        private boolean closed;

        private Publication(Path body, CaptureRequest request, byte[] model, BlueprintIndex.Revision original)
            throws IOException {
            this.original = original;
            name = request.name;
            world = request.world;
            staged = Files.createTempFile(directory, ".capture-", ".tmp");
            try {
                writer = new PngCardWriter.WriteSession(body, staged, request, model);
            } catch (IOException | RuntimeException error) {
                try {
                    Files.deleteIfExists(staged);
                } catch (IOException cleanup) {
                    error.addSuppressed(cleanup);
                }
                throw error;
            }
        }

        public BlueprintIdentity publishedIdentity() {
            return published;
        }

        public long revision() {
            return writer.revision();
        }

        public String progress() {
            return writer.progress();
        }

        public BlueprintIdentity advance(long deadline, BooleanSupplier active) throws IOException {
            if (published != null) return published;
            if (closed) throw new IOException("捕获发布已关闭");
            if (!writer.advance(deadline, active) || !active.getAsBoolean()
                || Thread.currentThread()
                    .isInterrupted())
                return null;
            BlueprintIdentity identity = writer.identity();
            synchronized (index) {
                if (!active.getAsBoolean()) return null;
                BlueprintIndex.Entry entry = index.find(identity.id);
                if (original != null) {
                    index.revise(original, staged, identity, name, world, active);
                } else if (entry != null) {
                    if (!identity.equals(entry.identity)) throw new IOException("同 UUID 不同本体，拒绝覆盖");
                    try (PngCardReader existing = PngCardReader.openStreaming(entry.file, active)) {
                        if (!existing.identity().equals(identity)) throw new IOException("蓝图身份已变化，请刷新列表");
                    }
                } else {
                    Path target = BlueprintFileName.available(directory, name, identity.id, null);
                    index.commit(staged, target, identity, name, world, active);
                }
                // 重命名之后发布事实已确定；取消不能把已公开文件伪报为取消。
                published = identity;
            }
            close();
            return published;
        }

        @Override
        public void close() throws IOException {
            if (closed) return;
            closed = true;
            IOException failure = null;
            try {
                writer.close();
            } catch (IOException error) {
                failure = error;
            }
            try {
                Files.deleteIfExists(staged);
            } catch (IOException error) {
                if (failure == null) failure = error;
                else failure.addSuppressed(error);
            }
            if (failure != null) throw failure;
        }
    }
}
