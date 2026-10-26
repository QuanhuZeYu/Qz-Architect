package club.heiqi.qz_architect.core.library;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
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
        // 世界临时目录可能与游戏根不在同一文件系统；正式发布的临时PNG始终靠近目标。
        Path staged=Files.createTempFile(directory,".capture-",".png");
        try{PngCardWriter.write(body, staged, request);
        BlueprintIdentity identity = CardValidator.validate(staged);
        synchronized (this) {
            Path target = file(identity.id);
            if (Files.exists(target)) {
                if (!CardValidator.validate(target).equals(identity)) throw new IOException("同 UUID 不同本体，拒绝覆盖");
                Files.delete(staged);
            } else {
                // 无覆盖发布；同目录重命名公开完整文件，ATOMIC_MOVE不能承诺不覆盖已有目标。
                Files.move(staged, target);
            }
        }
        return identity;
        }finally{Files.deleteIfExists(staged);}
    }
}
