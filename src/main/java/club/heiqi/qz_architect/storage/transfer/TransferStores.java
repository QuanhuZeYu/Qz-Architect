package club.heiqi.qz_architect.storage.transfer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.library.BlueprintLibrary;
import club.heiqi.qz_architect.core.transfer.TransferReceiver;
import club.heiqi.qz_architect.storage.png.CardValidator;
import club.heiqi.qz_architect.storage.png.PngCardReader;

/** 接收端正式库及续传接缝；名字/世界摘要是本端选择，不提供上传文件owner入口。 */
public final class TransferStores implements TransferReceiver.Stores {
    private final Path resumes;
    private final BlueprintLibrary library;
    private final String name,world;
    public TransferStores(Path resumes,BlueprintLibrary library,String name,String world){
        this.resumes=resumes;this.library=library;this.name=name;this.world=world;
    }
    @Override public TransferReceiver.Store open(BlueprintIdentity identity,long length) throws IOException {
        Path existing=library.file(identity.id);
        if(Files.exists(existing)){
            if(!CardValidator.validate(existing).equals(identity))throw new IOException("同UUID不同本体，拒绝覆盖");
            try(PngCardReader reader=new PngCardReader(existing)){
                if(reader.length()!=length)throw new IOException("完整库本体长度冲突");
            }
            return new CompleteStore(length);
        }
        return new PartialStore(new ResumeFile(resumes,identity,length));
    }
    @Override public void clearResume(BlueprintIdentity identity,long length) throws IOException {
        // 独立于正式库；只有宿主通过receiver停止在途并校验管理员权限后调用。
        ResumeFile.clear(resumes,identity);
    }
    private final class PartialStore implements TransferReceiver.Store {
        private final ResumeFile file;
        PartialStore(ResumeFile file){this.file=file;}
        @Override public TransferReceiver.Range missing(int size){ResumeFile.Range range=file.missing(size);
            return range==null?null:new TransferReceiver.Range(range.offset,range.length);}
        @Override public void save(long offset,byte[] bytes,byte[] checksum) throws IOException {
            try{file.save(offset,bytes,checksum);}
            catch(ResumeFile.ChunkChecksumException e){throw new TransferReceiver.RetryableChunkException(e.getMessage(),e);}
        }
        @Override public long verifiedBytes(){return file.verifiedBytes();}
        @Override public void publish(UUID authenticatedOwner) throws IOException {
            Path raw;
            try{raw=file.validate();}
            catch(ResumeFile.InvalidBodyException e){throw new TransferReceiver.InvalidContentException(e.getMessage(),e);}
            library.publishReceived(raw,file.identity,authenticatedOwner,name,world);
        }
        @Override public void discardInvalid() throws IOException {file.discardInvalid();}
        @Override public void close() throws IOException {file.close();}
    }
    private static final class CompleteStore implements TransferReceiver.Store {
        private final long length;
        CompleteStore(long length){this.length=length;}
        @Override public TransferReceiver.Range missing(int size){return null;}
        @Override public void save(long offset,byte[] bytes,byte[] checksum) throws IOException {throw new IOException("正式内容不可变");}
        @Override public long verifiedBytes(){return length;}
        @Override public void publish(UUID owner){}
        @Override public void discardInvalid() throws IOException {throw new IOException("不得删除正式内容");}
        @Override public void close(){}
    }
}
