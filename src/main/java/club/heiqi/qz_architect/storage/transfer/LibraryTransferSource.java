package club.heiqi.qz_architect.storage.transfer;

import java.io.IOException;
import java.util.UUID;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.library.BlueprintLibrary;
import club.heiqi.qz_architect.core.transfer.TransferSender;
import club.heiqi.qz_architect.storage.png.PngCardReader;

/** 宿主校验连接读取权限后使用。正式不可变本体按offset读取，封面独立于本接口。 */
public final class LibraryTransferSource implements TransferSender.Sources {
    private final BlueprintLibrary library;
    public LibraryTransferSource(BlueprintLibrary library){this.library=library;}
    @Override public TransferSender.Source open(UUID connection,BlueprintIdentity identity) throws IOException {
        PngCardReader reader=new PngCardReader(library.file(identity.id));
        if(!reader.identity().equals(identity)){reader.close();throw new IOException("来源内容身份冲突");}
        return new TransferSender.Source(){
            @Override public long length(){return reader.length();}
            @Override public void read(long offset,byte[] bytes) throws IOException {reader.readFully(offset,bytes,0,bytes.length);}
            @Override public void close() throws IOException {reader.close();}
        };
    }
}
