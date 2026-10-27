package club.heiqi.qz_architect.platform.forge;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.Map;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.storage.png.PngCardReader;
import club.heiqi.qz_architect.storage.png.PngCardRewriter;

/** 同一共享目录只有当前会话可发布管理写入；旧后台任务可收尾，不能覆盖新世界的结果。 */
final class BlueprintManagement {
    private static final Map<Path,BlueprintManagement> OWNERS=new HashMap<>();
    private final Path directory;
    private boolean closed;
    BlueprintManagement(Path directory) {
        this.directory=directory.toAbsolutePath().normalize();
        synchronized(OWNERS){OWNERS.put(this.directory,this);}
    }
    private void requireOwner() throws IOException {
        if(closed||OWNERS.get(directory)!=this)throw new IOException("蓝图管理会话已关闭或被替换");
    }
    BlueprintIdentity rename(BlueprintIdentity identity,String name) throws IOException {
        return PngCardRewriter.rename(directory.resolve(identity.id+".png"),identity,name,(staged,target)->{
            synchronized(OWNERS){requireOwner();Files.move(staged,target,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}
        });
    }
    void delete(BlueprintIdentity identity) throws IOException {
        Path file=directory.resolve(identity.id+".png");
        synchronized(OWNERS){requireOwner();}
        // 文件读取不占会话所有权锁，退出世界无需等待来源 I/O；本体损坏不阻止管理清理。
        try(PngCardReader card=PngCardReader.openStreaming(file,()->true)){
            if(!card.identity().equals(identity))throw new IOException("蓝图身份已变化，请刷新列表");
        }
        synchronized(OWNERS){requireOwner();Files.delete(file);}
    }
    void close(){synchronized(OWNERS){closed=true;if(OWNERS.get(directory)==this)OWNERS.remove(directory);}}
}
