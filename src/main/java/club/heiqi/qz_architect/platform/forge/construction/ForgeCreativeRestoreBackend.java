package club.heiqi.qz_architect.platform.forge.construction;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import net.minecraft.block.Block;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagDouble;
import net.minecraft.nbt.NBTTagFloat;
import net.minecraft.nbt.NBTTagList;
import club.heiqi.qz_architect.core.construction.CreativeRestoreJob;
import club.heiqi.qz_architect.core.construction.ConstructionCursor;
import club.heiqi.qz_architect.core.construction.ConstructionSliceSpool;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.library.BlueprintLibrary;
import club.heiqi.qz_architect.platform.forge.ServerRuntime;
import club.heiqi.qz_architect.platform.forge.content.NbtSnapshot;
import club.heiqi.qz_architect.storage.binary.BodyReader;
import club.heiqi.qz_architect.storage.binary.ValueCodec;
import club.heiqi.qz_architect.storage.png.PngCardReader;

/** 后台按需读取当前批次，首放不依赖整份来源遍历或清单生成。
 * 后续阶段清单随方块流生成；局部错误记录并跳过，文件版本变化与清单 I/O 失败结束作业。 */
final class ForgeCreativeRestoreBackend implements CreativeRestoreJob.Backend {
    private static final int[] PHASES={0,1,3,4,5,2};
    private static final String[] NAMES={"流式恢复方块","恢复全部TE","重建光照","发布世界更新","核验恢复结果","恢复实体"};
    private final InstanceFacts facts;
    private final BlueprintLibrary library;
    private final ForgeCreativeRestoreWorld world;
    private final ConstructionCursor cursor;
    private final ForgeMetadataStorage metadataStorage=new ForgeMetadataStorage();
    private final int height;
    private final ConstructionSliceSpool[] spools=new ConstructionSliceSpool[6];
    private final Path[] paths=new Path[6],indexes=new Path[6];
    private Path card,directory;
    private BasicFileAttributes version;
    private BodyReader reader;
    private volatile boolean cancelled;
    private volatile long errors,total;
    private volatile String detail="打开流式恢复来源";
    private int stage;
    private long entityOrdinal,lightX,lightZ,minLightX,minLightZ,maxLightX,maxLightZ;
    private long[] deferred;
    private CellRead reading;
    // 上一批结果由宿主标记；下一后台机会只为实际成功方块生成后续动作。
    private final List<Work> followups=new ArrayList<>();
    private boolean firstPublished,lightsEnded;

    ForgeCreativeRestoreBackend(InstanceFacts facts,BlueprintLibrary library,ForgeCreativeRestoreWorld world){
        this.facts=facts;this.library=library;this.world=world;height=world.height();cursor=new ConstructionCursor(facts);
    }
    private void check(){if(cancelled)throw new java.util.concurrent.CancellationException("创造恢复已取消");}
    @Override public void cancel(){cancelled=true;}
    @Override public String detail(){return detail;}
    @Override public long total(){return total;}
    @Override public long errors(){return errors;}
    @Override public void problem(Throwable error){
        errors=Math.incrementExact(errors);
        ServerRuntime.LOG.error("创造复原跳过错误 instance="+facts.id+" phase="+PHASES[Math.min(stage,PHASES.length-1)]+" errors="+errors,error);
    }
    @Override public long prepare(long available)throws IOException {
        check();card=library.file(facts.content.id);version=Files.readAttributes(card,BasicFileAttributes.class);
        PngCardReader png=PngCardReader.openStreaming(card,()->!cancelled);
        try{
            if(!facts.content.equals(png.identity()))throw new IOException("创造恢复蓝图身份冲突");
            reader=new BodyReader(png);
        }catch(IOException|RuntimeException error){try{png.close();}catch(IOException close){error.addSuppressed(close);}throw error;}
        if(reader.sizeX()!=facts.sizeX||reader.sizeY()!=facts.sizeY||reader.sizeZ()!=facts.sizeZ)throw new IOException("实例与来源尺寸不符");
        long[] a=facts.transform.cell(0,0,0),b=facts.transform.cell(facts.sizeX-1,facts.sizeY-1,facts.sizeZ-1);
        minLightX=Math.floorDiv(Math.min(a[0],b[0]),16);maxLightX=Math.floorDiv(Math.max(a[0],b[0]),16);
        minLightZ=Math.floorDiv(Math.min(a[2],b[2]),16);maxLightZ=Math.floorDiv(Math.max(a[2],b[2]),16);
        lightX=minLightX;lightZ=minLightZ;unchanged();return 0;
    }
    private void unchanged()throws IOException {
        check();BasicFileAttributes now=Files.readAttributes(card,BasicFileAttributes.class);
        if(!now.isRegularFile()||now.size()!=version.size()||!now.lastModifiedTime().equals(version.lastModifiedTime())||!Objects.equals(now.fileKey(),version.fileKey()))throw new IOException("恢复期间蓝图来源已变化");
    }
    private int[] position(long x,long y,long z)throws IOException {
        if(x< -30000000||x>=30000000||z< -30000000||z>=30000000||y<0||y>=height)throw new IOException("创造恢复坐标超出世界范围："+x+","+y+","+z);
        return new int[]{Math.toIntExact(x),Math.toIntExact(y),Math.toIntExact(z)};
    }
    /** 当前格位的附加链按预算跨后台机会续读，工作区只保留解析所需的三类附加资料。
     * 既有卡片的固定桶索引仍需访问碰撞链，续读限制单次占用，不承诺查询总成本恒定。 */
    private final class CellRead {
        final int[] worldPosition;final long[] local;final ContentRecord content;
        final ForgeCreativeRestoreContent.Attachments parts=new ForgeCreativeRestoreContent.Attachments();
        final BodyReader.AttachmentCursor attachments;
        CellRead(long[] point)throws IOException {
            worldPosition=position(point[0],point[1],point[2]);local=facts.transform.inverseCell(point[0],point[1],point[2]);
            final ContentRecord[] found={null};reader.readCells(local[0],local[1],local[2],local[0],local[1],local[2],(x,y,z,value)->found[0]=value);content=found[0];
            attachments=reader.attachments(local[0],local[1],local[2]);
        }
    }
    private Work cell(long[] point,long deadline)throws IOException {
        if(reading==null)reading=new CellRead(point);
        boolean complete;
        do{check();complete=reading.attachments.advance(1,reading.parts::accept);}while(!complete&&System.nanoTime()<deadline);
        if(!complete)return null;
        int[] p=reading.worldPosition;long[] local=reading.local;
        ForgeCreativeRestoreContent.Cell cell=ForgeCreativeRestoreContent.cell(reader,local[0],local[1],local[2],reading.content,reading.parts);reading=null;
        Block block=ForgeCreativeRestoreWorld.block(cell.identity);metadataStorage.require(cell.identity,cell.metadata);
        if(cell.tag!=null){
            if(!block.hasTileEntity(cell.metadata))throw new IOException("原始TE资料与方块能力不符："+cell.identity);
            if(!cell.tag.hasKey("id",8))throw new IOException("原始TE缺少类型");
            cell.tag.setInteger("x",p[0]);cell.tag.setInteger("y",p[1]);cell.tag.setInteger("z",p[2]);
        }
        return new Work(0,p[0],p[1],p[2],cell.identity,cell.metadata,cell.tag,cell.tag!=null);
    }
    private Work entity(ContentRecord record)throws IOException {
        check();NBTTagCompound tag=ForgeCreativeRestoreContent.entity(record);
        tag.setInteger("Dimension",facts.dimension);
        if(tag.hasKey("Riding")||tag.hasKey("Leash"))throw new IOException("实体关系来源尚无完整恢复能力："+record.ref);
        double x=Double.longBitsToDouble(ForgeCreativeRestoreContent.number(record.value,"x",SemanticValue.Type.DOUBLE));
        double y=Double.longBitsToDouble(ForgeCreativeRestoreContent.number(record.value,"y",SemanticValue.Type.DOUBLE));
        double z=Double.longBitsToDouble(ForgeCreativeRestoreContent.number(record.value,"z",SemanticValue.Type.DOUBLE));
        double[] target=facts.transform.point(x,y,z);
        if(!Double.isFinite(target[0])||!Double.isFinite(target[1])||!Double.isFinite(target[2])||target[0]<-30000000||target[0]>=30000000||target[2]<-30000000||target[2]>=30000000||target[1]<0||target[1]>=height)throw new IOException("实体恢复坐标越界");
        NBTTagList source=tag.getTagList("Pos",6);
        if(source.tagCount()!=3)throw new IOException("实体原始Pos缺失");
        // 捕获独立位置是实体实际位置；原始 PosY 可能含 ySize，不将其当实际点覆盖。
        double dx=target[0]-source.func_150309_d(0),dy=target[1]-source.func_150309_d(1),dz=target[2]-source.func_150309_d(2);
        translateHanging(tag,dx,dy,dz);
        NBTTagList position=new NBTTagList();for(double coordinate:target)position.appendTag(new NBTTagDouble(coordinate));tag.setTag("Pos",position);
        NBTTagList rotation=new NBTTagList();rotation.appendTag(new NBTTagFloat(Float.intBitsToFloat((int)ForgeCreativeRestoreContent.number(record.value,"yaw",SemanticValue.Type.FLOAT))));
        rotation.appendTag(new NBTTagFloat(Float.intBitsToFloat((int)ForgeCreativeRestoreContent.number(record.value,"pitch",SemanticValue.Type.FLOAT))));tag.setTag("Rotation",rotation);
        return new Work(2,(int)Math.floor(target[0]),(int)Math.floor(target[1]),(int)Math.floor(target[2]),"",0,tag,true);
    }
    private static void translateHanging(NBTTagCompound tag,double dx,double dy,double dz)throws IOException {
        if(!tag.hasKey("TileX")&&!tag.hasKey("TileY")&&!tag.hasKey("TileZ"))return;
        if(!tag.hasKey("TileX",3)||!tag.hasKey("TileY",3)||!tag.hasKey("TileZ",3)||dx!=Math.rint(dx)||dy!=Math.rint(dy)||dz!=Math.rint(dz))throw new IOException("悬挂实体锚点不能可靠平移");
        tag.setInteger("TileX",Math.toIntExact(Math.addExact(tag.getInteger("TileX"),(long)dx)));
        tag.setInteger("TileY",Math.toIntExact(Math.addExact(tag.getInteger("TileY"),(long)dy)));
        tag.setInteger("TileZ",Math.toIntExact(Math.addExact(tag.getInteger("TileZ"),(long)dz)));
    }

    private static long charge(long length){return Math.addExact(1024,Math.multiplyExact(length,12));}
    private final class Work {
        final int phase,x,y,z,metadata;final String identity;final NBTTagCompound tag;final boolean tile;
        boolean applied;
        Work(int phase,int x,int y,int z,String identity,int metadata,NBTTagCompound tag,boolean tile){
            this.phase=phase;this.x=x;this.y=y;this.z=z;this.identity=identity;this.metadata=metadata;this.tag=tag;this.tile=tile;
        }
        byte[] encode()throws IOException {
            byte[] nbt=tag==null?null:NbtSnapshot.encode(tag);ByteArrayOutputStream bytes=new ByteArrayOutputStream();DataOutputStream data=new DataOutputStream(bytes);
            data.writeInt(x);data.writeInt(y);data.writeInt(z);data.writeUTF(identity);data.writeInt(metadata);data.writeBoolean(tile);
            data.writeInt(nbt==null?0:nbt.length);if(nbt!=null)data.write(nbt);data.flush();byte[] payload=bytes.toByteArray();
            if(payload.length>ValueCodec.MAX_BYTES)throw new IOException("单条创造恢复资料超过片段上限");return payload;
        }
        CreativeRestoreJob.Operation operation(){return new CreativeRestoreJob.Operation(){
            @Override public void apply()throws IOException {
                try{
                    // 只预检当前动作；可选 TE 工厂对当前 metadata 返回 null 时允许无 NBT 格位。
                    if(phase==0){
                        if(tag!=null)preflight("tile",tag.getString("id"));
                        else if(ForgeCreativeRestoreWorld.block(identity).hasTileEntity(metadata))world.apply(6,x,y,z,identity,metadata,null);
                    }else if(phase==2)preflight("entity",tag.getString("id"));
                    world.apply(phase,x,y,z,identity,metadata,tag!=null?tag:tile?new NBTTagCompound():null);applied=true;
                }catch(IOException|RuntimeException error){throw new IOException("恢复动作失败 phase="+phase+" block="+identity+" @ "+x+","+y+","+z,error);}
            }
            @Override public int phase(){return phase;}
        };}
    }
    private void preflight(String kind,String identity)throws IOException {
        NBTTagCompound tag=new NBTTagCompound();tag.setString("id",identity);world.apply(6,0,0,0,kind,0,tag);
    }
    private void append(int phase,byte[] payload)throws IOException {
        if(directory==null)directory=Files.createTempDirectory("qz-creative-");
        if(spools[phase]==null){paths[phase]=directory.resolve(phase+".work");indexes[phase]=directory.resolve(phase+".heads");
            // 来源已经按正式建造顺序读取，后续阶段只需单链，不预分配全蓝图层索引。
            spools[phase]=new ConstructionSliceSpool(paths[phase],indexes[phase],1,ValueCodec.MAX_BYTES,this::check);}
        spools[phase].append(0,payload);total=Math.incrementExact(total);
    }
    private Work decode(int phase,byte[] payload)throws IOException {
        DataInputStream data=new DataInputStream(new ByteArrayInputStream(payload));
        int x=data.readInt(),y=data.readInt(),z=data.readInt();String identity=data.readUTF();int metadata=data.readInt();boolean tile=data.readBoolean();int length=data.readInt();
        if(length<0||length>data.available())throw new IOException("恢复NBT长度非法");NBTTagCompound tag=null;
        if(length!=0){byte[] nbt=new byte[length];data.readFully(nbt);tag=NbtSnapshot.decode(nbt);}
        if(data.available()!=0)throw new IOException("恢复清单有尾随字段");return new Work(phase,x,y,z,identity,metadata,tag,tile);
    }
    private CreativeRestoreJob.Operation rejected(int phase,String message){return new CreativeRestoreJob.Operation(){
        @Override public void apply()throws IOException{throw new IOException(message);}
        @Override public int phase(){return phase;}
    };}
    private void flushFollowups()throws IOException {
        for(Work work:followups){
            check();if(!work.applied)continue;
            if(work.tile)append(1,work.encode());
            byte[] location=new Work(4,work.x,work.y,work.z,work.identity,work.metadata,null,work.tile).encode();
            append(4,location);append(5,location);
        }
        followups.clear();
    }
    @Override public CreativeRestoreJob.Next next(long available,long limit,long workNanos)throws IOException {
        unchanged();flushFollowups();List<CreativeRestoreJob.Operation> operations=new ArrayList<>();long occupied=0,minimum=512;
        // 沿用调用方本次响应预算的时长；后台从实际开始时起算，不把排队时间误算成工作时间。
        long deadline=System.nanoTime()+workNanos;boolean attempted=false;
        while(stage<PHASES.length&&occupied<available&&(!attempted||System.nanoTime()<deadline)){
            attempted=true;
            check();int phase=PHASES[stage];Work work;byte[] payload;
            if(phase==0){
                long[] point=deferred==null?cursor.next():deferred;deferred=null;
                // 末批仍须先由宿主执行；下次 flush 结果后才封口，不能让待确认动作写入已封口清单。
                if(point==null){if(!operations.isEmpty())break;for(ConstructionSliceSpool spool:spools)if(spool!=null)spool.seal(true);stage++;continue;}
                try{work=cell(point,deadline);if(work==null){deferred=point;break;}payload=work.encode();}
                catch(IOException|RuntimeException error){reading=null;check();problem(new IOException("来源格位失败 @ "+point[0]+","+point[1]+","+point[2],error));occupied+=512;if(!firstPublished){firstPublished=true;break;}continue;}
                long charged=charge(payload.length);
                if(charged>limit){problem(new IOException("单条创造恢复资料超过快照额度 @ "+point[0]+","+point[1]+","+point[2]));occupied+=512;if(!firstPublished){firstPublished=true;break;}continue;}
                if(charged>available-occupied){deferred=point;minimum=charged;break;}
                followups.add(work);total=Math.incrementExact(total);
            }else if(phase==3){
                if(lightsEnded){stage++;if(!operations.isEmpty())break;continue;}
                work=new Work(3,Math.toIntExact(lightX*16),0,Math.toIntExact(lightZ*16),"",0,null,false);payload=work.encode();
                if(charge(payload.length)>limit){
                    operations.add(rejected(phase,"光照动作超过当前快照额度 @ "+lightX+","+lightZ));occupied+=512;
                    if(lightZ<maxLightZ)lightZ++;else{lightZ=minLightZ;if(lightX<maxLightX)lightX++;else lightsEnded=true;}total=Math.incrementExact(total);continue;
                }
                if(charge(payload.length)>available-occupied){minimum=charge(payload.length);break;}
                if(lightZ<maxLightZ)lightZ++;else{lightZ=minLightZ;if(lightX<maxLightX)lightX++;else lightsEnded=true;}total=Math.incrementExact(total);
            }else if(phase==2){
                if(entityOrdinal==reader.entityCount()){stage++;break;}
                try{work=entity(reader.entity(entityOrdinal));payload=work.encode();}
                catch(IOException|RuntimeException error){check();problem(new IOException("实体来源失败 ordinal="+entityOrdinal,error));entityOrdinal++;occupied+=512;continue;}
                long charged=charge(payload.length);
                if(charged>limit){problem(new IOException("单条实体资料超过快照额度 ordinal="+entityOrdinal));entityOrdinal++;occupied+=512;continue;}
                if(charged>available-occupied){minimum=charged;break;}entityOrdinal++;total=Math.incrementExact(total);
            }else{
                ConstructionSliceSpool spool=spools[phase];int length=spool==null?-1:spool.nextLength();
                if(length<0){if(spool!=null)spool.close();stage++;if(!operations.isEmpty())break;continue;}
                if(charge(length)>limit){
                    spool.read();operations.add(rejected(phase,"后续动作超过当前快照额度 phase="+phase));occupied+=512;continue;
                }
                if(charge(length)>available-occupied){minimum=charge(length);break;}
                work=decode(phase,spool.read());payload=null;
                operations.add(work.operation());occupied+=charge(length);continue;
            }
            operations.add(work.operation());occupied+=charge(payload.length);
            // 首条就绪立即交付；后续批次在字节与响应预算内连续工作，避免逐格跨线程往返。
            if(!firstPublished){firstPublished=true;break;}
        }
        unchanged();detail=stage<NAMES.length?NAMES[stage]:"恢复清单已消费";
        return new CreativeRestoreJob.Next(operations,operations.isEmpty()?minimum:512,stage==PHASES.length);
    }
    @Override public void close()throws IOException {
        reading=null;followups.clear();IOException failure=null;
        for(int i=0;i<spools.length;i++)if(spools[i]!=null)try{spools[i].close();}catch(IOException error){failure=merge(failure,error);}finally{spools[i]=null;}
        if(reader!=null)try{reader.close();}catch(IOException error){failure=merge(failure,error);}finally{reader=null;}
        for(Path path:paths)if(path!=null)try{Files.deleteIfExists(path);}catch(IOException error){failure=merge(failure,error);}
        for(Path path:indexes)if(path!=null)try{Files.deleteIfExists(path);}catch(IOException error){failure=merge(failure,error);}
        if(directory!=null)try{Files.deleteIfExists(directory);}catch(IOException error){failure=merge(failure,error);}
        if(failure!=null)throw failure;
    }
    private static IOException merge(IOException first,IOException next){if(first==null)return next;first.addSuppressed(next);return first;}
}
