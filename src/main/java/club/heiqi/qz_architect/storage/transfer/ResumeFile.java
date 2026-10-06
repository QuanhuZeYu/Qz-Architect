package club.heiqi.qz_architect.storage.transfer;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.storage.binary.BodyReader;

/** 仅后台顺序访问。有效范围按字节offset保存，不绑定传输片大小或存储页。
 * data先sync再追加SHA记录；重启仅采用实际文件中仍完整且hash相符的段。
 * 有效资料无TTL、不自动清理；discardInvalid只处理整体校验失败的无效半成品。
 */
public final class ResumeFile implements AutoCloseable {
    private static final int MAGIC=0x515a5452;
    public static final int MAX_CHUNK=1024*1024;
    private static final int LOG_RECORD=8+4+32;
    public final BlueprintIdentity identity;
    public final long length;
    private final Path directory,bodyPath,logPath;
    private RandomAccessFile body,log;
    private final TreeMap<Long,Long> ranges=new TreeMap<>();
    private boolean closed;
    public ResumeFile(Path root,BlueprintIdentity identity,long length) throws IOException {
        if(length<=0)throw new IOException("本体长度必须为正");
        this.identity=identity;this.length=length;
        directory=root.resolve(identity.id.toString()).resolve(hex(identity.hash()));
        Files.createDirectories(directory);bodyPath=directory.resolve("body.part");logPath=directory.resolve("ranges.log");
        Path header=directory.resolve("identity");
        if(Files.exists(header)){
            try(DataInputStream in=new DataInputStream(Files.newInputStream(header))){
                if(in.readInt()!=MAGIC)throw new IOException("续传标识损坏");
                UUID id=new UUID(in.readLong(),in.readLong());byte[] hash=new byte[32];in.readFully(hash);
                if(!identity.equals(new BlueprintIdentity(id,hash))||in.readLong()!=length||in.read()!=-1)
                    throw new IOException("续传身份或长度冲突");
            }
        }else{
            Path temp=Files.createTempFile(directory,"identity-",".tmp");
            try{
                try(DataOutputStream out=new DataOutputStream(Files.newOutputStream(temp))){
                    out.writeInt(MAGIC);out.writeLong(identity.id.getMostSignificantBits());out.writeLong(identity.id.getLeastSignificantBits());
                    out.write(identity.hash());out.writeLong(length);
                }
                Files.move(temp,header,StandardCopyOption.ATOMIC_MOVE);
            }finally{Files.deleteIfExists(temp);}
        }
        try{
            body=new RandomAccessFile(bodyPath.toFile(),"rw");log=new RandomAccessFile(logPath.toFile(),"rw");reopen();
        }catch(IOException|RuntimeException e){close();throw e;}
    }
    private void reopen() throws IOException {
        long completeBytes=log.length()/LOG_RECORD*LOG_RECORD;
        // 截断崩溃留下的不完整尾记录；完整但无效记录保留但不计coverage。
        log.setLength(completeBytes);log.seek(0);
        byte[] expected=new byte[32];byte[] buffer=new byte[64*1024];
        while(log.getFilePointer()<completeBytes){
            long offset=log.readLong();int size=log.readInt();log.readFully(expected);
            if(offset<0||size<=0||size>MAX_CHUNK||offset>length-size||offset>body.length()-size)continue;
            MessageDigest digest=sha256();body.seek(offset);int remaining=size;
            while(remaining>0){int n=Math.min(remaining,buffer.length);body.readFully(buffer,0,n);digest.update(buffer,0,n);remaining-=n;}
            if(Arrays.equals(expected,digest.digest()))add(offset,offset+size);
        }
        log.seek(log.length());
    }
    public static byte[] checksum(byte[] bytes){return sha256().digest(bytes);}
    public void save(long offset,byte[] bytes,byte[] expected) throws IOException {
        ensureOpen();int size=bytes.length;
        if(size<=0||size>MAX_CHUNK||offset<0||offset>length-size)throw new IOException("传输片范围越界");
        if(expected.length!=32||!Arrays.equals(checksum(bytes),expected))throw new ChunkChecksumException("传输片SHA-256不匹配");
        // 已验证数据不被新片覆写；动态片尺寸只能请求coverage缺口。
        Map.Entry<Long,Long> floor=ranges.floorEntry(offset);
        Map.Entry<Long,Long> ceiling=ranges.ceilingEntry(offset);
        if((floor!=null&&floor.getValue()>offset)||(ceiling!=null&&ceiling.getKey()<offset+size))
            throw new IOException("传输片与已验证范围重叠");
        body.seek(offset);body.write(bytes);body.getFD().sync();
        log.seek(log.length());log.writeLong(offset);log.writeInt(size);log.write(expected);log.getFD().sync();
        add(offset,offset+size);
    }
    private void add(long start,long end) throws IOException {
        Map.Entry<Long,Long> before=ranges.floorEntry(start);
        if(before!=null&&before.getValue()>=start){start=before.getKey();end=Math.max(end,before.getValue());ranges.remove(before.getKey());}
        Map.Entry<Long,Long> next=ranges.ceilingEntry(start);
        while(next!=null&&next.getKey()<=end){end=Math.max(end,next.getValue());ranges.remove(next.getKey());next=ranges.ceilingEntry(start);}
        if(ranges.size()>=65536)throw new IOException("有效离散范围达到65536项上限；资料保留，需管理员处理");
        ranges.put(start,end);
    }
    public Range missing(int chunkSize){
        if(chunkSize<=0||chunkSize>MAX_CHUNK)throw new IllegalArgumentException("分片尺寸超限");
        long cursor=0;
        for(Map.Entry<Long,Long> range:ranges.entrySet()){
            if(range.getKey()>cursor)return new Range(cursor,(int)Math.min(chunkSize,range.getKey()-cursor));
            cursor=Math.max(cursor,range.getValue());
        }
        return cursor<length?new Range(cursor,(int)Math.min(chunkSize,length-cursor)):null;
    }
    public long verifiedBytes(){long sum=0;for(Map.Entry<Long,Long> range:ranges.entrySet())sum+=range.getValue()-range.getKey();return sum;}
    public Path validate() throws IOException {
        ensureOpen();if(missing(MAX_CHUNK)!=null)throw new IOException("本体尚未完整");
        MessageDigest digest=sha256();byte[] buffer=new byte[64*1024];body.seek(0);long remain=length;
        while(remain>0){int n=(int)Math.min(buffer.length,remain);body.readFully(buffer,0,n);digest.update(buffer,0,n);remain-=n;}
        if(!Arrays.equals(digest.digest(),identity.hash()))throw new InvalidBodyException("完整本体SHA-256不匹配");
        try(BodyReader reader=new BodyReader(new FileBodySource(bodyPath))){reader.validate();}
        catch(IOException|IllegalArgumentException e){throw new InvalidBodyException("完整本体格式无效",e);}
        return bodyPath;
    }
    /** 调用权限由宿主裁决；只能删除固定续传布局，不触及正式PNG，也不要求损坏metadata可打开。 */
    public static void clear(Path root,BlueprintIdentity identity) throws IOException {
        Path directory=root.resolve(identity.id.toString()).resolve(hex(identity.hash()));
        if(!Files.exists(directory))return;
        Files.deleteIfExists(directory.resolve("ranges.log"));Files.deleteIfExists(directory.resolve("body.part"));
        Files.deleteIfExists(directory.resolve("identity"));
        try(java.nio.file.DirectoryStream<Path> temps=Files.newDirectoryStream(directory,"identity-*.tmp")){
            for(Path temp:temps)Files.deleteIfExists(temp);
        }
        Files.deleteIfExists(directory);
    }
    public void discardInvalid() throws IOException {close();clear(directory.getParent().getParent(),identity);}
    private void ensureOpen() throws IOException {if(closed)throw new EOFException("续传文件已关闭");}
    @Override public void close() throws IOException {
        if(closed)return;closed=true;IOException error=null;
        try{if(log!=null)log.close();}catch(IOException e){error=e;}
        try{if(body!=null)body.close();}catch(IOException e){if(error==null)error=e;else error.addSuppressed(e);}
        if(error!=null)throw error;
    }
    private static String hex(byte[] bytes){StringBuilder text=new StringBuilder();for(byte b:bytes)text.append(String.format("%02x",b&255));return text.toString();}
    private static MessageDigest sha256(){try{return MessageDigest.getInstance("SHA-256");}catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}}
    public static final class Range {
        public final long offset;public final int length;
        public Range(long offset,int length){this.offset=offset;this.length=length;}
    }
    public static final class ChunkChecksumException extends IOException {
        private static final long serialVersionUID=1L;
        ChunkChecksumException(String reason){super(reason);}
    }
    public static final class InvalidBodyException extends IOException {
        private static final long serialVersionUID=1L;
        InvalidBodyException(String reason){super(reason);}
        InvalidBodyException(String reason,Throwable cause){super(reason,cause);}
    }
}
