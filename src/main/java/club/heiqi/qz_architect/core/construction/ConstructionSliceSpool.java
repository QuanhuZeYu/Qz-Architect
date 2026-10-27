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
 * 层头缓存由固定容量约束，不随蓝图增大；正文每条只写一次、读一次，无全量内存排序或归并趟数。
 * 层内以追加链逆序消费。预先流式清零索引，避免依赖文件空洞内容或驻留全部层头。
 * 编码正文的额度由调用方预留；本类另有固定缓冲和两个至多单片段的读写工作区。 */
public final class ConstructionSliceSpool implements AutoCloseable {
    private final Path dataPath,indexPath;
    private final long slices;
    private final int maxRecord,headLimit;
    private final byte[][] readBuffers={new byte[65536],new byte[65536]};
    private final long[] readStarts={-1,-1};
    private final int[] readLengths=new int[2];
    private int replaceBuffer;
    private final Runnable check;
    private final Map<Long,Long> heads=new LinkedHashMap<>();
    private final byte[] headBytes=new byte[8],header=new byte[12];
    private DataOutputStream output;
    private RandomAccessFile index,input;
    private long position,layer,next,pendingNext;
    private int pendingLength;
    private boolean sealed,forward,selected;
    public ConstructionSliceSpool(Path dataPath,Path indexPath,long slices,int maxRecord,Runnable check)throws IOException{
        this(dataPath,indexPath,slices,maxRecord,128,check);
    }
    /** 单元格位头可固定缓存4096项，避免逐格目录小I/O；其它清单维持默认128项。 */
    public ConstructionSliceSpool(Path dataPath,Path indexPath,long slices,int maxRecord,int headLimit,Runnable check)throws IOException{
        if(slices<=0||slices>Long.MAX_VALUE/8||headLimit<=0||headLimit>4096)throw new IOException("分层索引尺寸非法");
        this.headLimit=headLimit;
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
            if(heads.size()==headLimit){Map.Entry<Long,Long> eldest=heads.entrySet().iterator().next();writeHead(eldest.getKey(),eldest.getValue());heads.remove(eldest.getKey());}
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
    /** 封口后的分组可按坐标直接选取；消费仅限该组，不落入后续组。单后台所有权不变。 */
    public void select(long slice)throws IOException{
        check.run();if(!sealed||forward||slice<0||slice>=slices)throw new IOException("分层选择参数非法");
        openInput();
        next=readHead(slice);pendingLength=0;selected=true;
    }
    private void openInput()throws IOException{
        if(input==null){
            input=new RandomAccessFile(dataPath.toFile(),"r");index=new RandomAccessFile(indexPath.toFile(),"r");
            if(input.length()!=position)throw new IOException("分层正文长度变化");
        }
    }
    /** 仅看下一条长度，不消耗正文；调用方获得足够额度后才 read。-1 表示耗尽。 */
    public int nextLength()throws IOException{
        check.run();if(!sealed)throw new IOException("分层清单尚未封口");openInput();
        if(pendingLength!=0)return pendingLength;
        while(next==0){
            if(selected||layer==slices)return -1;
            check.run();next=readHead(layer++);
        }
        if(next<1||next-1>position-12)throw new IOException("分层链指针越界");
        readData(next-1,header);pendingNext=longAt(header,0);pendingLength=intAt(header,8);
        if(pendingNext<0||(pendingNext!=0&&pendingNext>=next)||pendingLength<=0||pendingLength>maxRecord||pendingLength>position-(next-1)-12)throw new IOException("分层清单损坏");
        if(forward){long end=Math.addExact(next-1,12L+pendingLength);pendingNext=end==position?0:end+1;}
        return pendingLength;
    }
    public byte[] read()throws IOException{
        if(nextLength()<0)throw new IOException("分层清单已耗尽");
        byte[] payload=new byte[pendingLength];readData(next-1+12,payload);next=pendingNext;pendingLength=0;return payload;
    }
    /** 封口正文不可变；两块固定缓冲消除逐记录头/正文的底层读取。 */
    private void readData(long at,byte[] target)throws IOException{
        int copied=0;
        while(copied<target.length){
            check.run();long start=at-at%65536;int slot=-1;
            for(int i=0;i<2;i++)if(readStarts[i]==start){slot=i;break;}
            if(slot<0){
                slot=replaceBuffer;replaceBuffer=1-replaceBuffer;int length=(int)Math.min(65536,position-start);
                if(length<=0)throw new IOException("分层读取越界");
                readStarts[slot]=-1;input.seek(start);input.readFully(readBuffers[slot],0,length);
                readStarts[slot]=start;readLengths[slot]=length;
            }
            int offset=(int)(at-start),length=Math.min(target.length-copied,readLengths[slot]-offset);
            if(length<=0)throw new IOException("分层读取越界");
            System.arraycopy(readBuffers[slot],offset,target,copied,length);at+=length;copied+=length;
        }
    }
    @Override public void close()throws IOException{
        IOException failure=null;
        if(output!=null)try{output.close();}catch(IOException error){failure=error;}finally{output=null;}
        if(index!=null)try{index.close();}catch(IOException error){if(failure==null)failure=error;else failure.addSuppressed(error);}finally{index=null;}
        if(input!=null)try{input.close();}catch(IOException error){if(failure==null)failure=error;else failure.addSuppressed(error);}finally{input=null;}
        heads.clear();if(failure!=null)throw failure;
    }
}
