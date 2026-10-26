package club.heiqi.qz_architect.storage.construction;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutput;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.zip.CRC32;
import club.heiqi.qz_architect.core.construction.ScanJob.Actual;
import club.heiqi.qz_architect.core.construction.ScanJob.Backend;
import club.heiqi.qz_architect.core.construction.ScanJob.Capability;
import club.heiqi.qz_architect.core.construction.ScanJob.Material;
import club.heiqi.qz_architect.core.construction.ScanJob.Result;
import club.heiqi.qz_architect.core.construction.ScanJob.Status;
import club.heiqi.qz_architect.core.construction.ScanJob.Target;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.ContentRegistry;
import club.heiqi.qz_architect.core.content.RecordRef;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.library.BlueprintLibrary;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.storage.binary.BodyReader;
import club.heiqi.qz_architect.storage.binary.ValueCodec;
import club.heiqi.qz_architect.storage.png.CardValidator;
import club.heiqi.qz_architect.storage.png.PngCardReader;

/** 本轮结果逐条落盘，完成才原子发布；停止仅删本轮文件，不覆盖上轮成功结果。
 * 数据行使用长度+CRC，读取生成中的文件只消费完整行；头部complete=false时总量仍在发现。
 */
public final class ScanLedger implements Backend {
    private static final int MAGIC=0x515A5343,VERSION=2,MAX_ROW=65536;
    private static final int METADATA_BYTES=2*Integer.BYTES+4*Long.BYTES+32+4*Long.BYTES+2*Integer.BYTES+3*Long.BYTES+3*Integer.BYTES;
    private static final int SUMMARY_BYTES=1+6*Long.BYTES;
    private final InstanceFacts facts;private final BlueprintLibrary library;private final ContentRegistry<Capability> registry;
    private final Path partial,complete;private RandomAccessFile out;private BodyReader reader;private PreviewCompletionIndex.Writer previewIndex;
    private final club.heiqi.qz_architect.core.construction.ConstructionOrder order;
    private final long[] totals=new long[4];private long bodyCells,rows,summaryOffset,bx,by,bz;private int metadataCrc;private boolean exhausted;
    public ScanLedger(InstanceFacts facts,BlueprintLibrary library,Path root,ContentRegistry<Capability> registry){
        this.facts=facts;this.order=new club.heiqi.qz_architect.core.construction.ConstructionOrder(facts);this.library=library;this.registry=registry;
        String job=(facts.round==null?UUID.randomUUID():facts.round).toString();Path directory=root.resolve(facts.id.toString());
        partial=directory.resolve(job+".partial");complete=directory.resolve(job+".scan");
    }
    public Path partial(){return partial;}
    public long rows(){return rows;}
    public long bodyCells(){return bodyCells;}
    public long boundary()throws IOException{return out==null?Files.size(complete):out.getFilePointer();}
    @Override public void open() throws IOException {
        Path card=library.file(facts.content.id);
        if(!CardValidator.validate(card).equals(facts.content))throw new IOException("扫描蓝图身份冲突");
        PngCardReader png=new PngCardReader(card);
        try{reader=new BodyReader(png);}catch(IOException|RuntimeException e){try{png.close();}catch(IOException c){e.addSuppressed(c);}throw e;}
        if(reader.sizeX()!=facts.sizeX||reader.sizeY()!=facts.sizeY||reader.sizeZ()!=facts.sizeZ)throw new IOException("实例与蓝图尺寸不符");
        Files.createDirectories(partial.getParent());out=new RandomAccessFile(partial.toFile(),"rw");
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();DataOutputStream metadata=new DataOutputStream(bytes);
        metadata.writeInt(MAGIC);metadata.writeInt(VERSION);uuid(metadata,facts.id);uuid(metadata,facts.content.id);metadata.write(facts.content.hash());
        metadata.writeLong(facts.revision);metadata.writeLong(facts.sizeX);metadata.writeLong(facts.sizeY);metadata.writeLong(facts.sizeZ);
        metadata.writeInt(facts.dimension);metadata.writeInt(facts.type.ordinal());
        for(SpatialTransform.Axis axis:SpatialTransform.Axis.values())metadata.writeLong(facts.transform.anchor(axis));
        for(int axis:facts.transform.basis())metadata.writeInt(axis);metadata.flush();
        byte[] payload=bytes.toByteArray();if(payload.length!=METADATA_BYTES)throw new IOException("扫描头长度不符");
        CRC32 crc=new CRC32();crc.update(payload);metadataCrc=(int)crc.getValue();out.write(payload);out.writeInt(metadataCrc);
        summaryOffset=out.getFilePointer();writeSummary(false);
        previewIndex=new PreviewCompletionIndex.Writer(partial,facts);
    }
    @Override public List<Target> next(int maximum) throws IOException {
        if(maximum<64)throw new IllegalArgumentException("扫描读取段需容纳4³格");
        if(exhausted)return Collections.emptyList();
        club.heiqi.qz_architect.core.construction.ConstructionOrder.Box box=order.next();if(box==null){exhausted=true;return Collections.emptyList();}
        long x=box.low[0],y=box.low[1],z=box.low[2],ex=box.high[0]+1,ey=box.high[1]+1,ez=box.high[2]+1;
        List<Target> result=new ArrayList<>();reader.readCellRefs(x,y,z,ex-1,ey-1,ez-1,(cx,cy,cz,ref)->result.add(new Target(cx,cy,cz,ref)));
        // 实体按不相交半开小段访问，不汇集全量实体或来源UUID。
        reader.readEntities(x,y,z,ex,ey,ez,entity->{
            double px=Double.longBitsToDouble(entity.value.propertyValues().get("x").bits());
            double py=Double.longBitsToDouble(entity.value.propertyValues().get("y").bits());
            double pz=Double.longBitsToDouble(entity.value.propertyValues().get("z").bits());
            write(new Row(new Target((long)Math.floor(px),(long)Math.floor(py),(long)Math.floor(pz),entity.ref),"entity",
                Result.of(Status.UNSUPPORTED,"独立实体放置能力尚未支持"),"",0,false,px,py,pz));
        });
        result.sort((a,b)->{long[] wa=facts.transform.cell(a.x,a.y,a.z),wb=facts.transform.cell(b.x,b.y,b.z);int axis=facts.construction.axis.ordinal();int comparison=Long.compare(wa[axis],wb[axis]);if(facts.construction.reverse)comparison=-comparison;if(comparison!=0)return comparison;for(int n=1;n<3;n++){comparison=Long.compare(wa[(axis+n)%3],wb[(axis+n)%3]);if(comparison!=0)return comparison;}return 0;});
        return result;
    }
    @Override public club.heiqi.qz_architect.core.construction.ScanJob.Prepared prepare(List<Target> targets,long available,long cellBytes)throws IOException {return ScanPreparation.prepare(reader,targets,available,cellBytes);}
    @Override public void append(List<Actual> actual) throws IOException {
        for(Actual value:actual){
            ContentRecord record=value.target.content==null?reader.record(value.target.ref):value.target.content;Capability capability=record.ref.partition.equals(ContentRecord.ENTRY)?registry.find(record.contract):null;
            Result result=capability==null?Result.of(Status.UNSUPPORTED,"主体契约或来源资料尚无建造解释能力"):
                capability.compare(record,value,facts.type);
            write(new Row(value.target,"body",result,value.identity,value.metadata,value.tileEntity,Double.NaN,Double.NaN,Double.NaN));
            bodyCells=Math.incrementExact(bodyCells);
            reader.readAttachments(value.target.x,value.target.y,value.target.z,annex->write(new Row(
                new Target(value.target.x,value.target.y,value.target.z,annex.ref),"annex",Result.of(Status.UNSUPPORTED,"附加资料恢复能力尚未支持"),"",0,false,Double.NaN,Double.NaN,Double.NaN)));
        }
        out.getFD().sync();
    }
    private void write(Row row) throws IOException {
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();DataOutputStream data=new DataOutputStream(bytes);
        data.writeLong(row.target.x);data.writeLong(row.target.y);data.writeLong(row.target.z);ValueCodec.writeText(data,row.target.ref.partition);data.writeLong(row.target.ref.id);
        ValueCodec.writeText(data,row.part);data.writeByte(row.result.status.ordinal());ValueCodec.writeText(data,row.actualIdentity);data.writeInt(row.metadata);data.writeBoolean(row.tileEntity);
        data.writeDouble(row.entityX);data.writeDouble(row.entityY);data.writeDouble(row.entityZ);
        data.writeBoolean(row.result.material!=null);if(row.result.material!=null){ValueCodec.writeText(data,row.result.material.identity);data.writeInt(row.result.material.damage);data.writeLong(row.result.material.count);}
        ValueCodec.writeText(data,row.result.reason);data.flush();byte[] payload=bytes.toByteArray();
        if(payload.length>MAX_ROW)throw new IOException("扫描结果行超限");CRC32 crc=new CRC32();crc.update(payload);
        long rowOffset=out.getFilePointer();out.writeInt(payload.length);out.write(payload);out.writeInt((int)crc.getValue());
        previewIndex.append(rows,rowOffset,row.target.x,row.target.y,row.target.z,row.part,row.target.ref);
        rows=Math.incrementExact(rows);int status=row.result.status.ordinal();totals[status]=Math.incrementExact(totals[status]);
    }
    @Override public long[] counts(){return totals.clone();}
    @Override public Path finish() throws IOException {
        long expected;
        try{expected=Math.multiplyExact(Math.multiplyExact(facts.sizeX,facts.sizeY),facts.sizeZ);}catch(ArithmeticException e){throw new IOException("扫描格位计数超过long",e);}
        if(!exhausted||bodyCells!=expected)throw new IOException("扫描没有覆盖完整格位");
        out.seek(summaryOffset);writeSummary(true);out.getFD().sync();
        closeResources();Files.move(partial,complete,StandardCopyOption.ATOMIC_MOVE);return complete;
    }
    // 固定实例metadata独立CRC；summary CRC关联metadata CRC，不能把别轮汇总接到该实例。
    // 完成写头中途读取可能CRC失败，消费者可稍后重开；未完成的合法头不声明最终总量。
    private void writeSummary(boolean finished)throws IOException {
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();DataOutputStream data=new DataOutputStream(bytes);
        data.writeBoolean(finished);data.writeLong(finished?bodyCells:0);data.writeLong(finished?rows:0);for(long count:totals)data.writeLong(finished?count:0);data.flush();
        byte[] payload=bytes.toByteArray();out.write(payload);out.writeInt(summaryCrc(payload,metadataCrc));
    }
    private static int summaryCrc(byte[] payload,int metadataCrc){
        CRC32 crc=new CRC32();for(int shift=24;shift>=0;shift-=8)crc.update(metadataCrc>>>shift);crc.update(payload);return (int)crc.getValue();
    }
    @Override public void abort() throws IOException {
        try{closeResources();}finally{try{PreviewCompletionIndex.delete(partial);}finally{try{Files.deleteIfExists(partial);}finally{Files.deleteIfExists(complete);}}}
    }
    private void closeResources() throws IOException {
        try{if(previewIndex!=null)previewIndex.close();}finally{previewIndex=null;
            try{if(reader!=null)reader.close();}finally{reader=null;if(out!=null){try{out.close();}finally{out=null;}}}}
    }
    private static void uuid(DataOutput out,UUID id)throws IOException{out.writeLong(id.getMostSignificantBits());out.writeLong(id.getLeastSignificantBits());}
    public static final class Row {
        public final Target target;public final String part,actualIdentity;public final Result result;public final int metadata;public final boolean tileEntity;public final double entityX,entityY,entityZ;
        Row(Target target,String part,Result result,String identity,int metadata,boolean tileEntity,double x,double y,double z){this.target=target;this.part=part;this.result=result;actualIdentity=identity;this.metadata=metadata;this.tileEntity=tileEntity;entityX=x;entityY=y;entityZ=z;}
    }
    /** 顺序磁盘消费，不把需求或材料身份全量放入内存。实例保存层持久化完成产物的路径。 */
    public static final class Reader implements AutoCloseable {
        private final RandomAccessFile in;public final boolean complete;public final long bodyCells,rows,revision,sizeX,sizeY,sizeZ;
        public final UUID instance;public final BlueprintIdentity content;public final int dimension;public final InstanceFacts.Type type;public final SpatialTransform transform;
        public final long[] counts=new long[4];private final long[] actualCounts=new long[4];private long consumed,actualBodyCells;private final long boundary;
        public Reader(Path path)throws IOException{this(path,-1,0,0,null);}
        /** 宿主公布完整段边界与冻结汇总，忽略可变summary区，避免finish改头与读查询竞争。 */
        public Reader(Path path,long boundary,long frozenRows,long frozenCells,long[] frozenCounts)throws IOException{
            this.boundary=boundary;Path readable=path;if(boundary>=0&&!Files.exists(readable)&&readable.getFileName().toString().endsWith(".partial")){String name=readable.getFileName().toString();readable=readable.resolveSibling(name.substring(0,name.length()-8)+".scan");}in=new RandomAccessFile(readable.toFile(),"r");
            try{byte[] metadata=new byte[METADATA_BYTES];in.readFully(metadata);DataInputStream data=new DataInputStream(new ByteArrayInputStream(metadata));
                if(data.readInt()!=MAGIC||data.readInt()!=VERSION)throw new IOException("非法扫描ledger版本");
                int metadataCrc=in.readInt();CRC32 crc=new CRC32();crc.update(metadata);if((int)crc.getValue()!=metadataCrc)throw new IOException("扫描实例metadata CRC错误");
                instance=new UUID(data.readLong(),data.readLong());UUID blueprint=new UUID(data.readLong(),data.readLong());byte[] hash=new byte[32];data.readFully(hash);content=new BlueprintIdentity(blueprint,hash);
                revision=data.readLong();sizeX=data.readLong();sizeY=data.readLong();sizeZ=data.readLong();dimension=data.readInt();int kind=data.readInt();
                if(revision<=0||sizeX<=0||sizeY<=0||sizeZ<=0||kind<0||kind>=InstanceFacts.Type.values().length)throw new IOException("扫描头实例事实无效");
                type=InstanceFacts.Type.values()[kind];long ax=data.readLong(),ay=data.readLong(),az=data.readLong();int[] basis={data.readInt(),data.readInt(),data.readInt()};
                transform=SpatialTransform.restore(sizeX,sizeY,sizeZ,ax,ay,az,basis);
                if(boundary>=0){
                    in.seek(METADATA_BYTES+4L+SUMMARY_BYTES+4L);this.complete=true;this.rows=frozenRows;this.bodyCells=frozenCells;
                    if(boundary<in.getFilePointer()||boundary>in.length()||frozenRows<0||frozenCells<0||frozenCells>frozenRows||frozenCounts==null||frozenCounts.length!=this.counts.length)throw new IOException("冻结发布边界无效");long sum=0;for(int n=0;n<frozenCounts.length;n++){if(frozenCounts[n]<0)throw new IOException("冻结分类数量无效");this.counts[n]=frozenCounts[n];sum=Math.addExact(sum,frozenCounts[n]);}if(sum!=frozenRows)throw new IOException("冻结发布汇总无效");
                }else{
                byte[] summary=new byte[SUMMARY_BYTES];in.readFully(summary);if(in.readInt()!=summaryCrc(summary,metadataCrc))throw new IOException("扫描summary CRC错误");
                DataInputStream totals=new DataInputStream(new ByteArrayInputStream(summary));int done=totals.readUnsignedByte();if(done>1)throw new IOException("扫描完成标记无效");complete=done==1;
                bodyCells=totals.readLong();rows=totals.readLong();long sum=0;for(int i=0;i<4;i++){counts[i]=totals.readLong();if(counts[i]<0)throw new IOException("扫描计数无效");sum=Math.addExact(sum,counts[i]);}
                if(bodyCells<0||rows<bodyCells||sum!=rows)throw new IOException("扫描汇总不一致");
                if(complete&&bodyCells!=Math.multiplyExact(Math.multiplyExact(sizeX,sizeY),sizeZ))throw new IOException("扫描完成体积不符");
                }
            }catch(IOException|RuntimeException e){try{in.close();}catch(IOException c){e.addSuppressed(c);}throw e;}
        }
        /** 固定身份、尺寸和朝向不包含修订号与位置；各用途另查完成状态、位置和行数。 */
        boolean matchesFixedFacts(InstanceFacts facts) {
            return instance.equals(facts.id) && content.equals(facts.content)
                && dimension == facts.dimension && type == facts.type
                && sizeX == facts.sizeX && sizeY == facts.sizeY && sizeZ == facts.sizeZ
                && java.util.Arrays.equals(transform.basis(), facts.transform.basis());
        }
        boolean matchesPosition(InstanceFacts facts) {
            for (SpatialTransform.Axis axis : SpatialTransform.Axis.values())
                if (transform.anchor(axis) != facts.transform.anchor(axis)) return false;
            return true;
        }
        /** 仅供先完整CRC验证后的后台顺序索引访问；每行仍按正式长度/CRC解码。 */
        public Row at(long offset)throws IOException{if(offset<METADATA_BYTES+4L+SUMMARY_BYTES+4L||offset>=(boundary>=0?boundary:in.length()))throw new IOException("恢复行位置越界");consumed=0;actualBodyCells=0;java.util.Arrays.fill(actualCounts,0);in.seek(offset);return next();}
        public long position()throws IOException{return in.getFilePointer();}
        /** 后台自身保存的上一完整段检查点；从该处继续逐行CRC并在冻结边界核总数。 */
        public void resume(long offset,long consumed,long bodyCells,long[] counts)throws IOException{
            if(offset<METADATA_BYTES+4L+SUMMARY_BYTES+4L||offset>(boundary>=0?boundary:in.length())||consumed<0||bodyCells<0||bodyCells>consumed||counts.length!=actualCounts.length)throw new IOException("账本读取检查点无效");long sum=0;for(int n=0;n<counts.length;n++){if(counts[n]<0)throw new IOException("检查点计数无效");sum=Math.addExact(sum,counts[n]);actualCounts[n]=counts[n];}if(sum!=consumed)throw new IOException("检查点汇总不匹配");this.consumed=consumed;this.actualBodyCells=bodyCells;in.seek(offset);
        }
        public Row next()throws IOException{
            long limit=boundary>=0?boundary:in.length();long start=in.getFilePointer();if(start==limit){
                if(complete){if(consumed!=rows||actualBodyCells!=bodyCells)throw new IOException("扫描真实主体或结果行数不符");
                    for(int i=0;i<counts.length;i++)if(actualCounts[i]!=counts[i])throw new IOException("扫描真实分类汇总不符");}
                return null;
            }
            if(limit-start<4){if(complete)throw new IOException("扫描结果截断");return null;}
            int length=in.readInt();if(length<0||length>MAX_ROW)throw new IOException("扫描结果行长度无效");
            if(limit-in.getFilePointer()<length+4L){in.seek(start);if(complete)throw new IOException("扫描结果行截断");return null;}
            byte[] bytes=new byte[length];in.readFully(bytes);CRC32 crc=new CRC32();crc.update(bytes);if(in.readInt()!=(int)crc.getValue())throw new IOException("扫描结果CRC错误");
            DataInputStream data=new DataInputStream(new ByteArrayInputStream(bytes));Target target=new Target(data.readLong(),data.readLong(),data.readLong(),new RecordRef(ValueCodec.readText(data),data.readLong()));
            String part=ValueCodec.readText(data);if(!part.equals("body")&&!part.equals("annex")&&!part.equals("entity"))throw new IOException("扫描部分无效");
            int status=data.readUnsignedByte();if(status>=Status.values().length)throw new IOException("扫描分类无效");
            String identity=ValueCodec.readText(data);int metadata=data.readInt();boolean te=data.readBoolean();double x=data.readDouble(),y=data.readDouble(),z=data.readDouble();
            Material material=data.readBoolean()?new Material(ValueCodec.readText(data),data.readInt(),data.readLong()):null;
            Result result=new Result(Status.values()[status],material,ValueCodec.readText(data));if(data.available()!=0)throw new IOException("扫描行多余资料");
            consumed=Math.incrementExact(consumed);if(part.equals("body"))actualBodyCells=Math.incrementExact(actualBodyCells);actualCounts[status]=Math.incrementExact(actualCounts[status]);
            if(complete&&(consumed>rows||actualBodyCells>bodyCells))throw new IOException("扫描行超出汇总");
            return new Row(target,part,result,identity,metadata,te,x,y,z);
        }
        @Override public void close()throws IOException{in.close();}
    }
}