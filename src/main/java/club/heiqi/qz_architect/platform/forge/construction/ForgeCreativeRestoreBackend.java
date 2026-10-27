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
import club.heiqi.qz_architect.core.construction.ConstructionUnits;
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

/** 后台先顺序整理附件索引，正文按当前单元读取，不预解码整份蓝图。
 * 后续阶段清单随方块流生成；局部错误记录并跳过，文件版本变化与清单 I/O 失败结束作业。 */
final class ForgeCreativeRestoreBackend implements CreativeRestoreJob.Backend {
    private static final int[] PHASES={0,1,3,4,5,2};
    private static final String[] NAMES={"流式恢复方块","恢复全部TE","重建光照","发布世界更新","核验恢复结果","恢复实体"};
    private final InstanceFacts facts;
    private final BlueprintLibrary library;
    private final ForgeCreativeRestoreWorld world;
    private final ConstructionUnits units;
    private final ForgeSemanticRestore semantics=new ForgeSemanticRestore();
    private ForgeConstructionAttachments attachments;
    private ForgeConstructionAttachments.Unit unit;
    private long lastIndexProgress;
    private String attachmentDiagnostic="";
    private final List<Work> prepared=new ArrayList<>();
    private long preparedBytes;
    private Work deferredWork,queuedWork;
    private long queuedCharge;
    private final ForgeMetadataStorage metadataStorage=new ForgeMetadataStorage();
    private final int height;
    private final ConstructionSliceSpool[] spools=new ConstructionSliceSpool[6];
    private final Path[] paths=new Path[6],indexes=new Path[6];
    private Path card,directory;
    private BasicFileAttributes version;
    private BodyReader reader;
    private volatile boolean cancelled;
    private volatile long errors,total,skipped;
    private final long[] skippedBlocks=new long[ForgeSemanticRestore.Skip.values().length];
    private long skippedEntities;
    private long chunkNotReady;
    private volatile String detail="打开流式恢复来源";
    private int stage,outstanding;
    private boolean blocksEnded;
    private long entityOrdinal,lightX,lightZ,minLightX,minLightZ,maxLightX,maxLightZ;
    private long[] deferred;
    private CellRead reading;
    // prepared 仅归当前 preparing 槽；已发布的 Work 只由各批 Completion 持有。
    // deferredWork/queuedWork 是既有的单条解码工作区，不会进入两个批次闭包。
    private boolean lightsEnded;

    ForgeCreativeRestoreBackend(InstanceFacts facts,BlueprintLibrary library,ForgeCreativeRestoreWorld world){
        this.facts=facts;this.library=library;this.world=world;height=world.height();units=new ConstructionUnits(facts);
    }
    private void check(){if(cancelled)throw new java.util.concurrent.CancellationException("创造恢复已取消");}
    @Override public void cancel(){cancelled=true;}
    @Override public String detail(){return detail;}
    @Override public String diagnostics(){return attachmentDiagnostic;}
    @Override public long total(){return total;}
    @Override public long errors(){return errors;}
    @Override public long skipped(){return skipped;}
    private void skip(ForgeSemanticRestore.Skip reason){
        skippedBlocks[reason.ordinal()]=Math.incrementExact(skippedBlocks[reason.ordinal()]);skipped=Math.incrementExact(skipped);
    }
    @Override public synchronized void problem(Throwable error){
        errors=Math.incrementExact(errors);
        Throwable cause=error instanceof ForgeConstructionChunks.ChunkNotReadyException?error:error.getCause();
        // 只汇总已确认的区块就绪缺口；伴随清理异常时仍保留完整堆栈，不能掩盖资源释放失败。
        if(cause instanceof ForgeConstructionChunks.ChunkNotReadyException&&error.getSuppressed().length==0&&cause.getSuppressed().length==0){
            chunkNotReady=Math.incrementExact(chunkNotReady);
            if(chunkNotReady==1)ServerRuntime.LOG.warn("创造复原动作区块尚未就绪 instance="+facts.id
                +"；同类日志按作业汇总，保留错误计数；首次动作："+error.getMessage()+"；"+cause.getMessage());
            return;
        }
        // 前瞻时后台 stage 可能领先宿主；动作错误自身已携带真实 phase 与坐标。
        ServerRuntime.LOG.error("创造复原跳过错误 instance="+facts.id+" errors="+errors,error);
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
    private void ensureDirectory()throws IOException {if(directory==null)directory=Files.createTempDirectory("qz-creative-");}
    private final class CellRead {
        final int[] worldPosition;final long[] local;final ContentRecord content;
        final ForgeCreativeRestoreContent.Attachments parts=new ForgeCreativeRestoreContent.Attachments();
        Work work;
        CellRead(long[] point)throws IOException {
            worldPosition=position(point[0],point[1],point[2]);local=facts.transform.inverseCell(point[0],point[1],point[2]);
            final ContentRecord[] found={null};reader.readCells(local[0],local[1],local[2],local[0],local[1],local[2],(x,y,z,value)->found[0]=value);content=found[0];
        }
    }
    /** null仅表示附件预算未完；完成且无work表示正常跳过，不重试该点。 */
    private CellRead cell(long[] point,long deadline,long workspaceLimit)throws IOException {
        if(reading==null)reading=new CellRead(point);
        if(!unit.read(point,reading.parts,deadline))return null;
        CellRead result=reading;reading=null;int[] p=result.worldPosition;long[] local=result.local;
        ForgeCreativeRestoreContent.Cell cell;
        if(facts.transform.isTranslation())cell=ForgeCreativeRestoreContent.cell(reader,local[0],local[1],local[2],result.content,result.parts);
        else{
            ForgeSemanticRestore.Selection selected=semantics.restore(reader,local[0],local[1],local[2],result.content,result.parts,facts.transform,workspaceLimit);
            if(selected.skip!=null){skip(selected.skip);return result;}cell=selected.cell;
        }
        Block block=ForgeCreativeRestoreWorld.block(cell.identity);metadataStorage.require(cell.identity,cell.metadata);
        if(cell.tag!=null){
            if(!block.hasTileEntity(cell.metadata))throw new IOException("原始TE资料与方块能力不符："+cell.identity);
            if(!cell.tag.hasKey("id",8))throw new IOException("原始TE缺少类型");
            cell.tag.setInteger("x",p[0]);cell.tag.setInteger("y",p[1]);cell.tag.setInteger("z",p[2]);
        }
        result.work=new Work(0,p[0],p[1],p[2],cell.identity,cell.metadata,cell.tag,cell.tag!=null);return result;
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
        ensureDirectory();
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
    /** 后台串行拥有每批游标；宿主 flush 后重新提交任务，才读取 Work.applied。 */
    private final class BatchCompletion implements CreativeRestoreJob.Completion {
        private final List<Work> work;
        private int cursor;
        private boolean done;
        BatchCompletion(List<Work> work){this.work=work;outstanding++;}
        @Override public boolean complete(long workNanos)throws IOException {
            if(done)return true;
            long deadline=System.nanoTime()+workNanos;boolean attempted=false;
            while(cursor<work.size()&&(!attempted||System.nanoTime()<deadline)){
                attempted=true;check();Work item=work.get(cursor);
                if(item.phase==0&&item.applied){
                    if(item.tile)append(1,item.encode());
                    byte[] location=new Work(4,item.x,item.y,item.z,item.identity,item.metadata,null,item.tile).encode();
                    append(4,location);append(5,location);
                }
                work.set(cursor++,null);
            }
            if(cursor<work.size())return false;
            work.clear();done=true;outstanding--;return true;
        }
    }
    private CreativeRestoreJob.Next empty(long minimum,boolean exhausted,boolean blockedOnAck){
        return new CreativeRestoreJob.Next(java.util.Collections.emptyList(),minimum,exhausted,0,blockedOnAck,null);
    }
    private CreativeRestoreJob.Next publish(List<CreativeRestoreJob.Operation> operations,List<Work> work,long occupied){
        return new CreativeRestoreJob.Next(operations,512,false,occupied,false,new BatchCompletion(work));
    }
    @Override public CreativeRestoreJob.Next next(long available,long limit,long workNanos)throws IOException {
        // 沿用调用方本次响应预算的时长；后台从实际开始时起算，不把排队时间误算成工作时间。
        long deadline=System.nanoTime()+workNanos;
        unchanged();
        if(attachments==null){ensureDirectory();attachments=new ForgeConstructionAttachments(facts,units,reader,directory,this::check,this::problem);}
        if(!attachments.advance(deadline)){
            long now=System.nanoTime();if(now-lastIndexProgress>=java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(200)){detail=attachments.progress();lastIndexProgress=now;}
            unchanged();return empty(512,false,false);
        }
        List<CreativeRestoreJob.Operation> operations=new ArrayList<>();List<Work> batchWork=new ArrayList<>();
        long occupied=0,minimum=512;Work first=null;boolean attempted=false;
        if(stage==0){
            CreativeRestoreJob.Next next=nextUnit(available,limit,deadline);
            if(next!=null)return next;
            attempted=true;
        }
        while(stage<PHASES.length&&occupied<available&&(!attempted||System.nanoTime()<deadline)){
            attempted=true;
            check();int phase=PHASES[stage];Work work;byte[] payload;long workCharge;
            if(queuedWork!=null){
                work=queuedWork;workCharge=queuedCharge;
                if(workCharge>limit){
                    if(available-occupied<512){minimum=512;break;}
                    queuedWork=null;operations.add(rejected(work.phase,"待交接动作超过当前快照额度 phase="+work.phase));occupied+=512;continue;
                }
                if(workCharge>available-occupied){minimum=workCharge;break;}
                queuedWork=null;
            }else if(phase==3){
                if(lightsEnded){
                    if(!operations.isEmpty())break;
                    if(outstanding!=0)return empty(512,false,true);
                    stage++;continue;
                }
                work=new Work(3,Math.toIntExact(lightX*16),0,Math.toIntExact(lightZ*16),"",0,null,false);payload=work.encode();
                if(charge(payload.length)>limit){
                    if(available-occupied<512){minimum=512;break;}
                    operations.add(rejected(phase,"光照动作超过当前快照额度 @ "+lightX+","+lightZ));occupied+=512;
                    advanceLight();continue;
                }
                if(charge(payload.length)>available-occupied){minimum=charge(payload.length);break;}
                advanceLight();workCharge=charge(payload.length);
            }else if(phase==2){
                if(!facts.transform.isTranslation()&&entityOrdinal<reader.entityCount()){
                    // 当前实体尚无完整方向/内部坐标的语义变换，保留目标实体现场。
                    long remaining=reader.entityCount()-entityOrdinal;skippedEntities=Math.addExact(skippedEntities,remaining);
                    skipped=Math.addExact(skipped,remaining);entityOrdinal=reader.entityCount();
                }
                if(entityOrdinal==reader.entityCount()){
                    if(!operations.isEmpty())break;
                    if(outstanding!=0)return empty(512,false,true);
                    stage++;continue;
                }
                try{work=entity(reader.entity(entityOrdinal));payload=work.encode();}
                catch(IOException|RuntimeException error){check();problem(new IOException("实体来源失败 ordinal="+entityOrdinal,error));entityOrdinal++;continue;}
                long charged=charge(payload.length);
                if(charged>limit){problem(new IOException("单条实体资料超过快照额度 ordinal="+entityOrdinal));entityOrdinal++;continue;}
                if(charged>available-occupied){minimum=charged;break;}entityOrdinal++;total=Math.incrementExact(total);workCharge=charged;
            }else{
                ConstructionSliceSpool spool=spools[phase];int length=spool==null?-1:spool.nextLength();
                if(length<0){
                    if(!operations.isEmpty())break;
                    if(outstanding!=0)return empty(512,false,true);
                    if(spool!=null)spool.close();stage++;continue;
                }
                if(charge(length)>limit){
                    if(available-occupied<512){minimum=512;break;}
                    spool.read();operations.add(rejected(phase,"后续动作超过当前快照额度 phase="+phase));occupied+=512;continue;
                }
                if(charge(length)>available-occupied){minimum=charge(length);break;}
                work=decode(phase,spool.read());workCharge=charge(length);
            }
            // 所有世界阶段的交接均止于单元边界，宿主先完成该单元刷新再申请下一批。
            if(first!=null&&((first.x>>4)!=(work.x>>4)||(first.y>>4)!=(work.y>>4)||(first.z>>4)!=(work.z>>4))){
                queuedWork=work;queuedCharge=workCharge;break;
            }
            if(first==null)first=work;
            operations.add(work.operation());batchWork.add(work);occupied+=workCharge;
        }
        unchanged();detail=stage<NAMES.length?NAMES[stage]:"恢复清单已消费";
        return operations.isEmpty()?empty(minimum,stage==PHASES.length,false):publish(operations,batchWork,occupied);
    }
    private void advanceLight(){
        if(lightZ<maxLightZ)lightZ++;
        else{lightZ=minLightZ;if(lightX<maxLightX)lightX++;else lightsEnded=true;}
        total=Math.incrementExact(total);
    }
    /** 方块阶段独占当前单元与解码工作区；返回 null 表示全部单元已确认，可继续后续阶段。 */
    private CreativeRestoreJob.Next nextUnit(long available,long limit,long deadline)throws IOException {
        long minimum=512;boolean attempted=false;
        while(available>0&&(!attempted||System.nanoTime()<deadline)){
            attempted=true;check();
            if(unit==null){
                ConstructionUnits.Unit bounds=blocksEnded?null:units.next();
                if(bounds==null){
                    blocksEnded=true;
                    if(!prepared.isEmpty())return publishUnit();
                    if(outstanding!=0)return empty(512,false,true);
                    for(ConstructionSliceSpool spool:spools)if(spool!=null)spool.seal(true);
                    stage++;return null;
                }
                unit=attachments.open(bounds);
            }
            if(!unit.advance(deadline))break;
            long[] point=deferred==null?unit.bounds.next():deferred;deferred=null;
            if(point==null){
                try{unit.close();}finally{unit=null;}
                if(!prepared.isEmpty())return publishUnit();
                continue;
            }
            Work work;byte[] payload;
            try{
                work=deferredWork;deferredWork=null;
                if(work==null){
                    CellRead result=cell(point,deadline,limit);
                    if(result==null){deferred=point;break;}
                    if(result.work==null)continue;work=result.work;
                }
                payload=work.encode();
            }catch(ForgeConstructionAttachments.TemporaryIndexFailure error){throw error;}
            catch(IOException|RuntimeException error){reading=null;check();problem(new IOException("来源格位失败 @ "+point[0]+","+point[1]+","+point[2],error));continue;}
            long charged=charge(payload.length);
            if(charged>limit){problem(new IOException("单条创造恢复资料超过快照额度 @ "+point[0]+","+point[1]+","+point[2]));continue;}
            if(charged>available-preparedBytes){
                deferred=point;
                // 已解码的单条工作区与原有 reading 一样有片段上限；下一批无需重读已消费的附加流。
                deferredWork=work;
                if(!prepared.isEmpty())return publishUnit();
                minimum=charged;break;
            }
            prepared.add(work);preparedBytes+=charged;total=Math.incrementExact(total);
        }
        unchanged();detail="流式准备16³建造单元（已就绪 "+prepared.size()+" 格）";
        return empty(minimum,false,false);
    }
    /** 完整单元或已达额度的部分交接宿主，当前解码工作区不进入已发布批次。 */
    private CreativeRestoreJob.Next publishUnit()throws IOException {
        unchanged();List<CreativeRestoreJob.Operation> result=new ArrayList<>(prepared.size());
        List<Work> work=new ArrayList<>(prepared);
        for(Work item:work)result.add(item.operation());
        long bytes=preparedBytes;prepared.clear();preparedBytes=0;detail="合批恢复16³建造单元";
        return publish(result,work,bytes);
    }
    private synchronized void summarizeChunkNotReady(){
        if(chunkNotReady==0)return;
        ServerRuntime.LOG.warn("创造复原动作区块未就绪汇总 instance="+facts.id+" count="+chunkNotReady+" totalErrors="+errors);
        chunkNotReady=0;
    }
    @Override public void close()throws IOException {
        summarizeChunkNotReady();
        if(skipped>0)ServerRuntime.LOG.info("创造复原语义跳过 instance="+facts.id+" skipped="+skipped
            +" blocksByReason="+java.util.Arrays.toString(skippedBlocks)+" entities="+skippedEntities+"；跳过项未直接写入");
        reading=null;deferredWork=null;queuedWork=null;prepared.clear();preparedBytes=0;IOException failure=null;
        if(unit!=null)try{unit.close();}catch(IOException error){failure=error;}finally{unit=null;}
        for(int i=0;i<spools.length;i++)if(spools[i]!=null)try{spools[i].close();}catch(IOException error){failure=merge(failure,error);}finally{spools[i]=null;}
        if(attachments!=null)try{attachments.close();}catch(IOException error){failure=merge(failure,error);}
            finally{attachmentDiagnostic=attachments.diagnostic();attachments=null;}
        if(reader!=null)try{reader.close();}catch(IOException error){failure=merge(failure,error);}finally{reader=null;}
        for(Path path:paths)if(path!=null)try{Files.deleteIfExists(path);}catch(IOException error){failure=merge(failure,error);}
        for(Path path:indexes)if(path!=null)try{Files.deleteIfExists(path);}catch(IOException error){failure=merge(failure,error);}
        if(directory!=null)try{Files.deleteIfExists(directory);}catch(IOException error){failure=merge(failure,error);}
        if(failure!=null)throw failure;
    }
    private static IOException merge(IOException first,IOException next){if(first==null)return next;first.addSuppressed(next);return first;}
}
