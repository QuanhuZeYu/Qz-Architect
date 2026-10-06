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
    private final Path partial,complete;private RandomAccessFile out;private BodyReader reader;
    private final long[] totals=new long[4];private long bodyCells,rows,summaryOffset,bx,by,bz;private int metadataCrc;private boolean exhausted;
    public ScanLedger(InstanceFacts facts,BlueprintLibrary library,Path root,ContentRegistry<Capability> registry){
        this.facts=facts;this.library=library;this.registry=registry;
        String job=UUID.randomUUID().toString();Path directory=root.resolve(facts.id.toString());
        partial=directory.resolve(job+".partial");complete=directory.resolve(job+".scan");
    }
    public Path partial(){return partial;}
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
    }
    @Override public List<Target> next(int maximum) throws IOException {
        if(maximum<64)throw new IllegalArgumentException("扫描读取段需容纳4³格");
        if(exhausted)return Collections.emptyList();
        long x=bx*4,y=by*4,z=bz*4;
        long ex=x+Math.min(4,facts.sizeX-x),ey=y+Math.min(4,facts.sizeY-y),ez=z+Math.min(4,facts.sizeZ-z);
        List<Target> result=new ArrayList<>();reader.readCells(x,y,z,ex-1,ey-1,ez-1,(cx,cy,cz,record)->result.add(new Target(cx,cy,cz,record.ref)));
        // 实体按不相交半开小段访问，不汇集全量实体或来源UUID。
        reader.readEntities(x,y,z,ex,ey,ez,entity->{
            double px=Double.longBitsToDouble(entity.value.propertyValues().get("x").bits());
            double py=Double.longBitsToDouble(entity.value.propertyValues().get("y").bits());
            double pz=Double.longBitsToDouble(entity.value.propertyValues().get("z").bits());
            write(new Row(new Target((long)Math.floor(px),(long)Math.floor(py),(long)Math.floor(pz),entity.ref),"entity",
                Result.of(Status.UNSUPPORTED,"独立实体放置能力尚未支持"),"",0,false,px,py,pz));
        });
        if(bz<(facts.sizeZ-1)/4)bz++;else{bz=0;if(by<(facts.sizeY-1)/4)by++;else{by=0;if(bx<(facts.sizeX-1)/4)bx++;else exhausted=true;}}
        return result;
    }
    @Override public void append(List<Actual> actual) throws IOException {
        for(Actual value:actual){
            ContentRecord record=reader.record(value.target.ref);Capability capability=record.ref.partition.equals(ContentRecord.ENTRY)?registry.find(record.contract):null;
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
        out.writeInt(payload.length);out.write(payload);out.writeInt((int)crc.getValue());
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
        try{closeResources();}finally{try{Files.deleteIfExists(partial);}finally{Files.deleteIfExists(complete);}}
    }
    private void closeResources() throws IOException {try{if(reader!=null)reader.close();}finally{reader=null;if(out!=null){try{out.close();}finally{out=null;}}}}
    private static void uuid(DataOutput out,UUID id)throws IOException{out.writeLong(id.getMostSignificantBits());out.writeLong(id.getLeastSignificantBits());}
    public static final class Row {
        public final Target target;public final String part,actualIdentity;public final Result result;public final int metadata;public final boolean tileEntity;public final double entityX,entityY,entityZ;
        Row(Target target,String part,Result result,String identity,int metadata,boolean tileEntity,double x,double y,double z){this.target=target;this.part=part;this.result=result;actualIdentity=identity;this.metadata=metadata;this.tileEntity=tileEntity;entityX=x;entityY=y;entityZ=z;}
    }
    /** 顺序磁盘消费，不把需求或材料身份全量放入内存。实例保存层持久化完成产物的路径。 */
    public static final class Reader implements AutoCloseable {
        private final RandomAccessFile in;public final boolean complete;public final long bodyCells,rows,revision,sizeX,sizeY,sizeZ;
        public final UUID instance;public final BlueprintIdentity content;public final int dimension;public final InstanceFacts.Type type;public final SpatialTransform transform;
        public final long[] counts=new long[4];private final long[] actualCounts=new long[4];private long consumed,actualBodyCells;
        public Reader(Path path)throws IOException{
            in=new RandomAccessFile(path.toFile(),"r");
            try{byte[] metadata=new byte[METADATA_BYTES];in.readFully(metadata);DataInputStream data=new DataInputStream(new ByteArrayInputStream(metadata));
                if(data.readInt()!=MAGIC||data.readInt()!=VERSION)throw new IOException("非法扫描ledger版本");
                int metadataCrc=in.readInt();CRC32 crc=new CRC32();crc.update(metadata);if((int)crc.getValue()!=metadataCrc)throw new IOException("扫描实例metadata CRC错误");
                instance=new UUID(data.readLong(),data.readLong());UUID blueprint=new UUID(data.readLong(),data.readLong());byte[] hash=new byte[32];data.readFully(hash);content=new BlueprintIdentity(blueprint,hash);
                revision=data.readLong();sizeX=data.readLong();sizeY=data.readLong();sizeZ=data.readLong();dimension=data.readInt();int kind=data.readInt();
                if(revision<=0||sizeX<=0||sizeY<=0||sizeZ<=0||kind<0||kind>=InstanceFacts.Type.values().length)throw new IOException("扫描头实例事实无效");
                type=InstanceFacts.Type.values()[kind];long ax=data.readLong(),ay=data.readLong(),az=data.readLong();int[] basis={data.readInt(),data.readInt(),data.readInt()};
                transform=SpatialTransform.restore(sizeX,sizeY,sizeZ,ax,ay,az,basis);
                byte[] summary=new byte[SUMMARY_BYTES];in.readFully(summary);if(in.readInt()!=summaryCrc(summary,metadataCrc))throw new IOException("扫描summary CRC错误");
                DataInputStream totals=new DataInputStream(new ByteArrayInputStream(summary));int done=totals.readUnsignedByte();if(done>1)throw new IOException("扫描完成标记无效");complete=done==1;
                bodyCells=totals.readLong();rows=totals.readLong();long sum=0;for(int i=0;i<4;i++){counts[i]=totals.readLong();if(counts[i]<0)throw new IOException("扫描计数无效");sum=Math.addExact(sum,counts[i]);}
                if(bodyCells<0||rows<bodyCells||sum!=rows)throw new IOException("扫描汇总不一致");
                if(complete&&bodyCells!=Math.multiplyExact(Math.multiplyExact(sizeX,sizeY),sizeZ))throw new IOException("扫描完成体积不符");
            }catch(IOException|RuntimeException e){try{in.close();}catch(IOException c){e.addSuppressed(c);}throw e;}
        }
        public Row next()throws IOException{
            long start=in.getFilePointer();if(start==in.length()){
                if(complete){if(consumed!=rows||actualBodyCells!=bodyCells)throw new IOException("扫描真实主体或结果行数不符");
                    for(int i=0;i<counts.length;i++)if(actualCounts[i]!=counts[i])throw new IOException("扫描真实分类汇总不符");}
                return null;
            }
            if(in.length()-start<4){if(complete)throw new IOException("扫描结果截断");return null;}
            int length=in.readInt();if(length<0||length>MAX_ROW)throw new IOException("扫描结果行长度无效");
            if(in.length()-in.getFilePointer()<length+4L){in.seek(start);if(complete)throw new IOException("扫描结果行截断");return null;}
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
