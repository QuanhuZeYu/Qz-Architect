package club.heiqi.qz_architect.storage.transfer;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Path;
import club.heiqi.qz_architect.storage.png.BodyByteSource;

/** 原始本体的稳定只读源，不将PNG封面纳入传输身份。调用者保证文件在使用期间不可变。 */
public final class FileBodySource implements BodyByteSource {
    private final RandomAccessFile file;
    private final long length;
    public FileBodySource(Path path) throws IOException {file=new RandomAccessFile(path.toFile(),"r");length=file.length();}
    @Override public long length(){return length;}
    @Override public synchronized void readFully(long offset,byte[] target,int start,int size) throws IOException {
        if(offset<0||size<0||offset>length-size)throw new IOException("本体读取越界");
        file.seek(offset);file.readFully(target,start,size);
    }
    @Override public void close() throws IOException {file.close();}
}
