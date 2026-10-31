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

    private final Path directory;

    public BlueprintLibrary(Path directory) throws IOException {
        this.directory = directory;
        Files.createDirectories(directory);
    }

    public Path file(UUID id) {
        return directory.resolve(id + ".png");
    }

    public Publication beginPublish(Path body, CaptureRequest request) throws IOException {
        return new Publication(body, request);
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
        private final PngCardWriter.WriteSession writer;
        private BlueprintIdentity published;
        private boolean closed;

        private Publication(Path body, CaptureRequest request) throws IOException {
            staged = Files.createTempFile(directory, ".capture-", ".png");
            try {
                writer = new PngCardWriter.WriteSession(body, staged, request);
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
            synchronized (BlueprintLibrary.this) {
                if (!active.getAsBoolean()) return null;
                Path target = file(identity.id);
                if (Files.exists(target)) {
                    try (PngCardReader existing = PngCardReader.openStreaming(target, active)) {
                        if (!existing.identity()
                            .equals(identity)) throw new IOException("同 UUID 不同本体，拒绝覆盖");
                    }
                } else Files.move(staged, target);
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
