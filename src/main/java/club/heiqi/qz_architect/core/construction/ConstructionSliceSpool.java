package club.heiqi.qz_architect.core.construction;

import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/** 单后台所有权的临时分层清单：正文仅追加，磁盘保存每层链头。
 * 写入只缓存最多128个层头，不随蓝图增大；正文每条只写一次、读一次，无全量内存排序或归并趟数。
 * 层内以追加链逆序消费。预先流式清零索引，避免依赖文件空洞内容或驻留全部层头。
 * 编码正文的额度由调用方预留；本类另有固定缓冲和两个至多单片段的读写工作区。 */
public final class ConstructionSliceSpool implements AutoCloseable {
    private final Path dataPath,indexPath;
    private final long slices;
    private final int maxRecord;
    private final Runnable check;
    private final Map<Long,Long> heads=new LinkedHashMap<>();
    private final byte[] headBytes=new byte[8],header=new byte[12];
    private DataOutputStream output;
    private RandomAccessFile index,input;
    private long position,layer,next,pendingNext;
    private int pendingLength;
    private boolean sealed,forward;
    public ConstructionSliceSpool(Path dataPath,Path indexPath,long slices,int maxRecord,Runnable check)throws IOException{
        if(slices<=0||slices>Long.MAX_VALUE/8)throw new IOException("分层索引尺寸非法");
        this.dataPath=dataPath;this.indexPath=indexPath;this.slices=slices;this.maxRecord=maxRecord;this.check=check;
        // 构造失败也不遗留打开的句柄；文件删除由作业统一负责。
        try{
            try(DataOutputStream zeros=new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(indexPath)))){
                byte[] buffer=new byte[8192];long remaining=Math.multiplyExact(slices,8);
                while(remaining>0){check.run();int size=(int)Math.min(remaining,buffer.length);zeros.write(buffer,0,size);remaining-=size;}
            }
            index=new RandomAccessFile(indexPath.toFile(),"rw");
            output=new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(dataPath)));
        }catch(IOException|RuntimeException error){try{close();}catch(IOException cleanup){error.addSuppressed(cleanup);}throw error;}
    }
    public void append(long slice,byte[] payload)throws IOException{
        check.run();if(sealed||slice<0||slice>=slices||payload.length<=0||payload.length>maxRecord)throw new IOException("分层写入参数非法");
        Long head=heads.get(slice);
        if(head==null){
            if(heads.size()==128){Map.Entry<Long,Long> eldest=heads.entrySet().iterator().next();writeHead(eldest.getKey(),eldest.getValue());heads.remove(eldest.getKey());}
            head=readHead(slice);
        }
        output.writeLong(head);output.writeInt(payload.length);output.write(payload);
        heads.put(slice,Math.addExact(position,1));position=Math.addExact(position,Math.addExact(12L,payload.length));
    }
    private static long longAt(byte[] bytes,int offset){long value=0;for(int i=0;i<8;i++)value=(value<<8)|(bytes[offset+i]&255L);return value;}
    private static int intAt(byte[] bytes,int offset){int value=0;for(int i=0;i<4;i++)value=(value<<8)|(bytes[offset+i]&255);return value;}
    private long readHead(long slice)throws IOException{
        index.seek(Math.multiplyExact(slice,8));index.readFully(headBytes);return longAt(headBytes,0);
    }
    private void writeHead(long slice,long head)throws IOException{
        for(int i=7;i>=0;i--){headBytes[i]=(byte)head;head>>>=8;}
        index.seek(Math.multiplyExact(slice,8));index.write(headBytes);
    }
    public void seal()throws IOException{seal(false);}
    /** 已按业务顺序追加的流可顺序消费，避免重排已经有序的后续阶段。 */
    public void seal(boolean forward)throws IOException{
        if(sealed)return;
        for(Map.Entry<Long,Long> entry:heads.entrySet()){check.run();writeHead(entry.getKey(),entry.getValue());}
        heads.clear();output.close();output=null;index.close();index=null;sealed=true;
        this.forward=forward;if(forward){layer=slices;next=position==0?0:1;}
    }
    /** 仅看下一条长度，不消耗正文；调用方获得足够额度后才 read。-1 表示耗尽。 */
    public int nextLength()throws IOException{
        check.run();if(!sealed)throw new IOException("分层清单尚未封口");
        if(input==null){
            input=new RandomAccessFile(dataPath.toFile(),"r");index=new RandomAccessFile(indexPath.toFile(),"r");
            if(input.length()!=position)throw new IOException("分层正文长度变化");
        }
        if(pendingLength!=0)return pendingLength;
        while(next==0){
            if(layer==slices)return -1;
            check.run();next=readHead(layer++);
        }
        if(next<1||next-1>position-12)throw new IOException("分层链指针越界");
        input.seek(next-1);input.readFully(header);pendingNext=longAt(header,0);pendingLength=intAt(header,8);
        if(pendingNext<0||(pendingNext!=0&&pendingNext>=next)||pendingLength<=0||pendingLength>maxRecord||pendingLength>position-(next-1)-12)throw new IOException("分层清单损坏");
        if(forward){long end=Math.addExact(next-1,12L+pendingLength);pendingNext=end==position?0:end+1;}
        return pendingLength;
    }
    public byte[] read()throws IOException{
        if(nextLength()<0)throw new IOException("分层清单已耗尽");
        byte[] payload=new byte[pendingLength];input.readFully(payload);next=pendingNext;pendingLength=0;return payload;
    }
    @Override public void close()throws IOException{
        IOException failure=null;
        if(output!=null)try{output.close();}catch(IOException error){failure=error;}finally{output=null;}
        if(index!=null)try{index.close();}catch(IOException error){if(failure==null)failure=error;else failure.addSuppressed(error);}finally{index=null;}
        if(input!=null)try{input.close();}catch(IOException error){if(failure==null)failure=error;else failure.addSuppressed(error);}finally{input=null;}
        heads.clear();if(failure!=null)throw failure;
    }
}
