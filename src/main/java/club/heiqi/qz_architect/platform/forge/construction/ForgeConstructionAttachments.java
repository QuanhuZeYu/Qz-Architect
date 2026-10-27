package club.heiqi.qz_architect.platform.forge.construction;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Consumer;
import club.heiqi.qz_architect.core.construction.ConstructionSliceSpool;
import club.heiqi.qz_architect.core.construction.ConstructionUnits;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.RecordRef;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.storage.binary.BodyReader;

/** 单后台所有权：顺序扫描附件索引一次，按世界单元分组；正文在消费格位时才解码。
 * 不改用户卡片、不复制正文；清单只保存世界坐标及正式记录ID，避免回读全局哈希链。 */
final class ForgeConstructionAttachments implements AutoCloseable {
    private final InstanceFacts facts;
    private final ConstructionUnits units;
    private final BodyReader reader;
    private final BodyReader.AttachmentScanCursor source;
    private final ConstructionSliceSpool groups;
    private final Path directory,dataPath,indexPath;
    private final Runnable check;
    private final Consumer<Throwable> problem;
    private final java.util.Map<Long,ByteBuffer> buffers=new java.util.LinkedHashMap<>();
    private final long[] origin;
    private final BodyReader.AttachmentScanConsumer receiver=this::append;
    private boolean indexed,sourceDone;
    private long indexedRows,indexNanos,unitRows;

    ForgeConstructionAttachments(InstanceFacts facts,ConstructionUnits units,BodyReader reader,Path directory,
        Runnable check,Consumer<Throwable> problem)throws IOException{
        this.facts=facts;this.units=units;this.reader=reader;this.directory=directory;this.check=check;this.problem=problem;
        source=reader.scanAttachments();dataPath=directory.resolve("attachments.work");indexPath=directory.resolve("attachments.heads");
        // 正式工厂已拒绝旋转/镜像，坐标平移可复用，不逐行构造八角点。
        origin=facts.transform.cell(0,0,0);
        try{groups=reader.attachmentCount()==0?null:new ConstructionSliceSpool(dataPath,indexPath,units.count(),32*1024,check);}
        catch(IOException|RuntimeException error){IOException cleanup=delete(dataPath,null);cleanup=delete(indexPath,cleanup);if(cleanup!=null)error.addSuppressed(cleanup);throw error;}
        indexed=groups==null;
    }
    private void append(long x,long y,long z,long id)throws IOException{
        check.run();long wx=x+origin[0],wy=y+origin[1],wz=z+origin[2];
        long group=units.index(wx,wy,wz);ByteBuffer buffer=buffers.get(group);
        if(buffer==null){
            if(buffers.size()==128){
                java.util.Map.Entry<Long,ByteBuffer> eldest=buffers.entrySet().iterator().next();
                flush(eldest.getKey(),eldest.getValue());buffers.remove(eldest.getKey());buffer=eldest.getValue();buffer.clear();
            }else buffer=ByteBuffer.allocate(32*1024);
            buffers.put(group,buffer);
        }
        buffer.putLong(wx).putLong(wy).putLong(wz).putLong(id);indexedRows++;
        if(!buffer.hasRemaining()){flush(group,buffer);buffer.clear();}
    }
    private void flush(long group,ByteBuffer buffer)throws TemporaryIndexFailure{
        if(buffer.position()==0)return;
        try{groups.append(group,java.util.Arrays.copyOf(buffer.array(),buffer.position()));}
        catch(IOException error){throw new TemporaryIndexFailure(error);}
    }
    boolean advance(long deadline)throws IOException{
        if(indexed)return true;long started=System.nanoTime();
        try{
            while(System.nanoTime()<deadline){
                check.run();
                if(sourceDone){
                    if(!buffers.isEmpty()){java.util.Map.Entry<Long,ByteBuffer> entry=buffers.entrySet().iterator().next();flush(entry.getKey(),entry.getValue());buffers.remove(entry.getKey());continue;}
                    groups.seal();indexed=true;return true;
                }
                try{sourceDone=source.advance(1024,receiver);}
                catch(TemporaryIndexFailure error){throw error;}
                catch(IOException error){
                    check.run();if(Thread.currentThread().isInterrupted())throw error;
                    problem.accept(new IOException("附件索引顺序读取失败，已跳过损坏范围 @ "+source.position(),error));
                }

            }
            return false;
        }finally{indexNanos+=System.nanoTime()-started;}
    }
    String progress(){return "顺序整理附件索引 "+source.position()+" / "+reader.attachmentCount();}
    String diagnostic(){return "attachmentIndexRows="+source.position()+" attachmentGroupedRows="+indexedRows
        +" attachmentIndexNs="+indexNanos+" attachmentUnitRows="+unitRows;}

    Unit open(ConstructionUnits.Unit bounds)throws IOException{
        if(!indexed)throw new IllegalStateException("附件索引尚未完成");
        if(groups!=null)groups.select(units.index(bounds.low[0],bounds.low[1],bounds.low[2]));
        return new Unit(bounds);
    }
    final class Unit implements AutoCloseable {
        final ConstructionUnits.Unit bounds;
        private final Path localData=directory.resolve("unit.attach"),localIndex=directory.resolve("unit.attach-heads");
        private final ByteBuffer record=ByteBuffer.allocate(12);
        private ConstructionSliceSpool sorted;
        private boolean ready;
        private byte[] pending;
        private ByteBuffer groupBlock;
        Unit(ConstructionUnits.Unit bounds)throws IOException{
            this.bounds=bounds;ready=groups==null||groups.nextLength()<0;
        }
        private int slot(long x,long y,long z){
            int p=facts.construction.axis.ordinal(),s=(p+1)%3,t=(p+2)%3;
            long[] point={x,y,z};
            for(int axis=0;axis<3;axis++)if(point[axis]<bounds.low[axis]||point[axis]>bounds.high[axis])
                throw new IllegalArgumentException("附件分组指向其它建造单元");
            long primary=facts.construction.reverse?bounds.high[p]-point[p]:point[p]-bounds.low[p];
            return Math.toIntExact((primary*(bounds.high[s]-bounds.low[s]+1)+point[s]-bounds.low[s])
                *(bounds.high[t]-bounds.low[t]+1)+point[t]-bounds.low[t]);
        }
        boolean advance(long deadline)throws IOException{
            if(ready)return true;
            if(sorted==null)sorted=new ConstructionSliceSpool(localData,localIndex,4096,12,4096,check);
            while(System.nanoTime()<deadline){
                check.run();
                if(groupBlock==null||!groupBlock.hasRemaining()){
                    if(groups.nextLength()<0){sorted.seal();ready=true;return true;}
                    groupBlock=ByteBuffer.wrap(groups.read());
                    if(groupBlock.remaining()%32!=0)throw new IOException("单元附件分组长度错误");
                }
                int slot=slot(groupBlock.getLong(),groupBlock.getLong(),groupBlock.getLong());long id=groupBlock.getLong();
                record.clear();record.putInt(slot).putLong(id);sorted.append(slot,record.array());unitRows++;
            }
            return false;
        }
        boolean read(long[] point,ForgeCreativeRestoreContent.Attachments parts,long deadline)throws IOException{
            if(!ready)throw new IllegalStateException("单元附件尚未排序");if(sorted==null)return true;
            int current=slot(point[0],point[1],point[2]);
            while(true){
                long id;int next;
                try{
                    if(pending==null){if(sorted.nextLength()<0)return true;pending=sorted.read();}
                    ByteBuffer value=ByteBuffer.wrap(pending);if(value.remaining()!=12)throw new IOException("格位附件分组长度错误");
                    next=value.getInt();id=value.getLong();
                    long cells=(bounds.high[0]-bounds.low[0]+1)*(bounds.high[1]-bounds.low[1]+1)*(bounds.high[2]-bounds.low[2]+1);
                    if(next<0||next>=cells)throw new IOException("格位附件分组顺序错误");
                }catch(IOException error){throw new TemporaryIndexFailure(error);}
                if(next>current)return true;pending=null;
                // 前一格正文损坏时，后续同格引用仍要消费，不阻塞其它格位。
                if(next<current){if(System.nanoTime()>=deadline)return false;continue;}
                ContentRecord content=reader.record(new RecordRef(ContentRecord.ANNEX,id));
                long[] local=facts.transform.inverseCell(point[0],point[1],point[2]);
                if(ForgeCreativeRestoreContent.number(content.value,"x",SemanticValue.Type.LONG)!=local[0]
                    ||ForgeCreativeRestoreContent.number(content.value,"y",SemanticValue.Type.LONG)!=local[1]
                    ||ForgeCreativeRestoreContent.number(content.value,"z",SemanticValue.Type.LONG)!=local[2])
                    throw new IOException("附件索引与实际格位不一致");
                parts.accept(content);if(System.nanoTime()>=deadline)return false;
            }
        }
        @Override public void close()throws IOException{
            IOException failure=null;
            if(sorted!=null)try{sorted.close();}catch(IOException error){failure=error;}finally{sorted=null;}
            failure=delete(localData,failure);failure=delete(localIndex,failure);if(failure!=null)throw failure;
        }
    }
    /** 临时目录错误必须终止作业，不当成来源的局部损坏继续建造。 */
    static final class TemporaryIndexFailure extends IOException {
        TemporaryIndexFailure(IOException cause){super("建造附件临时索引读写失败",cause);}
    }
    private static IOException delete(Path file,IOException failure){
        try{Files.deleteIfExists(file);}catch(IOException error){if(failure==null)failure=error;else failure.addSuppressed(error);}return failure;
    }
    @Override public void close()throws IOException{
        buffers.clear();IOException failure=null;if(groups!=null)try{groups.close();}catch(IOException error){failure=error;}
        failure=delete(dataPath,failure);failure=delete(indexPath,failure);
        // 构造或整理失败时也清理局部文件，已打开句柄由当前Unit先关闭。
        failure=delete(directory.resolve("unit.attach"),failure);failure=delete(directory.resolve("unit.attach-heads"),failure);
        if(failure!=null)throw failure;
    }
}
