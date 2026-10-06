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
    /** 已收到的本体只在完整校验后公开；占位封面不影响 UUID + 本体哈希。 */
    public BlueprintIdentity publishReceived(Path body, BlueprintIdentity expected, UUID owner, String name, String world) throws IOException {
        Path temporary = Files.createTempFile(directory, ".received-", ".png");
        try {
            BlueprintIdentity actual = PngCardWriter.write(body, temporary, expected.id, owner, name, world);
            if (!actual.equals(expected)) throw new IOException("接收本体哈希与声明不符");
            if (!CardValidator.validate(temporary).equals(expected)) throw new IOException("接收卡片身份不符");
            synchronized (this) {
                Path target = file(expected.id);
                if (Files.exists(target)) {
                    if (!CardValidator.validate(target).equals(expected)) throw new IOException("同 UUID 不同本体，拒绝覆盖");
                } else Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE);
            }
            return expected;
        } finally { Files.deleteIfExists(temporary); }
    }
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
    /** 仅复制本库已完整发布的受管卡片；远端文件入库仍须走完整验证的publishReceived。 */
    public synchronized void copyTo(BlueprintIdentity expected,BlueprintLibrary destination)throws IOException{
        if(destination==this||Files.isSameFile(directory,destination.directory))throw new IOException("副本库必须独立");
        Path source=file(expected.id);
        Path staged=Files.createTempFile(destination.directory,".capture-copy-",".png");
        try{
            Files.copy(source,staged,StandardCopyOption.REPLACE_EXISTING);
            // 只完整验证复制后的文件一次，不重复验证源文件；副本失败不撤销源库发布。
            if(!CardValidator.validate(staged).equals(expected))throw new IOException("捕获副本身份不一致");
            synchronized(destination){
                Path target=destination.file(expected.id);
                if(Files.exists(target)){
                    // 已有本地副本保留自己的名称与封面；完整验证同本体后复用，不覆写。
                    if(!CardValidator.validate(target).equals(expected))throw new IOException("本地同UUID不同本体，拒绝覆盖");
                }else Files.move(staged,target);
            }
        }finally{Files.deleteIfExists(staged);}
    }
}
