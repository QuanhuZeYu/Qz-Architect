package club.heiqi.qz_architect.core.library;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.UUID;
import club.heiqi.qz_architect.core.capture.CaptureRequest;
import club.heiqi.qz_architect.storage.png.CardValidator;
import club.heiqi.qz_architect.storage.png.PngCardWriter;

/** 负责临时卡片校验和正式发布，正式文件从不随捕获清理删除。 */
public final class BlueprintLibrary {
    private final Path directory;
    public BlueprintLibrary(Path directory) throws IOException { this.directory = directory; Files.createDirectories(directory); }
    public Path file(UUID id) { return directory.resolve(id + ".png"); }
    public BlueprintIdentity publish(Path body, Path temporary, CaptureRequest request) throws IOException {
        PngCardWriter.write(body, temporary, request);
        BlueprintIdentity identity = CardValidator.validate(temporary);
        synchronized (this) {
            Path target = file(identity.id);
            if (Files.exists(target)) {
                if (!CardValidator.validate(target).equals(identity)) throw new IOException("同 UUID 不同本体，拒绝覆盖");
                Files.delete(temporary);
            } else {
                // 临时目录与正式目录同一存储位置；原子移交后只清理临时资源。
                Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE);
            }
        }
        return identity;
    }
}
