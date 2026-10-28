package club.heiqi.qz_architect.core.library;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import club.heiqi.qz_architect.core.capture.CaptureRequest;
import club.heiqi.qz_architect.storage.png.PngCardReader;
import club.heiqi.qz_architect.storage.png.PngCardWriter;

/** 发布捕获 writer 生成的卡片，正式文件归蓝图库管理，捕获负责清理临时文件。 */
public final class BlueprintLibrary {
    private final Path directory;
    public BlueprintLibrary(Path directory) throws IOException { this.directory = directory; Files.createDirectories(directory); }
    public Path file(UUID id) { return directory.resolve(id + ".png"); }
    public BlueprintIdentity publish(Path body, Path temporary, CaptureRequest request) throws IOException {
        // 世界临时目录可能位于另一文件系统，发布临时 PNG 与目标同目录以支持重命名。
        Path staged=Files.createTempFile(directory,".capture-",".png");
        try {
            BlueprintIdentity identity = PngCardWriter.write(body, staged, request);
            synchronized (this) {
                Path target = file(identity.id);
                if (Files.exists(target)) {
                    // 捕获本体由 writer 生成，此处按既有头部身份确认同 UUID 文件可复用。
                    try (PngCardReader existing = PngCardReader.openStreaming(target, () -> true)) {
                        if (!existing.identity().equals(identity)) throw new IOException("同 UUID 不同本体，拒绝覆盖");
                    }
                } else {
                    // 同目录普通重命名公开完整文件并保留已有目标；ATOMIC_MOVE 的覆盖行为由实现决定。
                    Files.move(staged, target);
                }
            }
            return identity;
        } finally { Files.deleteIfExists(staged); }
    }
}
