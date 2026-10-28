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

/** 共享目录的管理写入由当前会话发布；会话替换使在途任务的发布权限失效。 */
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
        // 来源读取在所有权锁外执行，退出世界可立即交接；删除校验头部身份，正文损坏的卡片仍可清理。
        try(PngCardReader card=PngCardReader.openStreaming(file,()->true)){
            if(!card.identity().equals(identity))throw new IOException("蓝图身份已变化，请刷新列表");
        }
        synchronized(OWNERS){requireOwner();Files.delete(file);}
    }
    void close(){synchronized(OWNERS){closed=true;if(OWNERS.get(directory)==this)OWNERS.remove(directory);}}
}
