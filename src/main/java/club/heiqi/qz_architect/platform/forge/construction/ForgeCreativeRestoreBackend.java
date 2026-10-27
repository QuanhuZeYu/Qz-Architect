package club.heiqi.qz_architect.platform.forge.construction;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import net.minecraft.block.Block;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagDouble;
import net.minecraft.nbt.NBTTagFloat;
import net.minecraft.nbt.NBTTagList;
import club.heiqi.qz_architect.core.construction.CreativeRestoreJob;
import club.heiqi.qz_architect.core.construction.ConstructionSliceOrder;
import club.heiqi.qz_architect.core.construction.ConstructionSliceSpool;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.library.BlueprintLibrary;
import club.heiqi.qz_architect.core.library.SharedContentAccess;
import club.heiqi.qz_architect.core.storage.ContentReader;
import club.heiqi.qz_architect.platform.forge.content.NbtSnapshot;
import club.heiqi.qz_architect.storage.binary.ValueCodec;
import club.heiqi.qz_architect.storage.binary.BodyWriter;

/** 仅后台使用。先验证整份输入并流式分阶段落临时清单，避免缺来源时已破坏现场。
 * 清单是本作业的临时执行资料，不是事务日志，不支持自动重放或回滚。 */
final class ForgeCreativeRestoreBackend implements CreativeRestoreJob.Backend {
    private final InstanceFacts facts;
    private final BlueprintLibrary library;
    private final ForgeCreativeRestoreWorld world;
    private final int height;
    private final ForgeMetadataStorage metadataStorage = new ForgeMetadataStorage();
    private SharedContentAccess access;
    private SharedContentAccess.Lease lease;
    private Path directory;
    private final Path[] paths=new Path[7],indexes=new Path[7];
    private final ConstructionSliceSpool[] spools=new ConstructionSliceSpool[7];
    private final ConstructionSliceOrder order;
    private volatile boolean cancelled;
    private volatile String detail="预检原始恢复资料";
    // 类型预检先于写世界；实体等方块、TE、光照、更新和核验完成后才生成。
    private static final int[] PHASES={6,0,1,3,4,5,2};
    private static final String[] NAMES={"预检来源类型注册","恢复全部方块","恢复全部TE","重建光照","发布世界更新","核验恢复结果","恢复实体"};
    private int stage;
    private long total,available;
    ForgeCreativeRestoreBackend(InstanceFacts facts,BlueprintLibrary library,ForgeCreativeRestoreWorld world){
        this.facts=facts;this.library=library;this.world=world;this.height=world.height();
        this.order=new ConstructionSliceOrder(facts);
    }
    /** 不通过 Future.cancel 丢掉仍在读写的任务所有权。 */
    private void check(){if(cancelled)throw new java.util.concurrent.CancellationException("创造恢复已取消");}
    @Override public void cancel(){cancelled=true;}
    @Override public String detail(){return detail;}
    @Override public long prepare(long bytes)throws IOException {
        available=bytes;check();
        // 先验证两端世界边界，避免为不可能执行的实例初始化大型层索引。
        int[] min=position(0,0,0),max=position(facts.sizeX-1,facts.sizeY-1,facts.sizeZ-1);
        Path card=library.file(facts.content.id);
        access=new SharedContentAccess(card.getParent());lease=access.acquire(card);
        if(!facts.content.equals(lease.identity()))throw new IOException("创造恢复蓝图身份冲突");
        directory=Files.createTempDirectory("qz-creative-");
        for(int i=0;i<paths.length;i++){
            check();paths[i]=directory.resolve(i+".work");indexes[i]=directory.resolve(i+".heads");
            spools[i]=new ConstructionSliceSpool(paths[i],indexes[i],i==3||i==6?1:order.count(),ValueCodec.MAX_BYTES,this::check);
        }
        lease.read(reader->{
            if(reader.sizeX()!=facts.sizeX||reader.sizeY()!=facts.sizeY||reader.sizeZ()!=facts.sizeZ)throw new IOException("实例与来源尺寸不符");
            // 来源空间页没有解压缓存，必须按页只读一次；方向由磁盘层头索引表达。
            // 每条编码正文仅追加一次，层内无顺序承诺，后台消费层链而非逐层重读来源。
            int page=BodyWriter.PAGE_SIZE;
            for(long x=0;x<facts.sizeX;x=Math.addExact(x,page))for(long y=0;y<facts.sizeY;y=Math.addExact(y,page))for(long z=0;z<facts.sizeZ;z=Math.addExact(z,page)){
                check();reader.readCells(x,y,z,Math.min(facts.sizeX-1,x+page-1),Math.min(facts.sizeY-1,y+page-1),Math.min(facts.sizeZ-1,z+page-1),
                    (cx,cy,cz,body)->cell(reader,cx,cy,cz,body));
            }
            check();reader.readEntities(0,0,0,facts.sizeX,facts.sizeY,facts.sizeZ,this::entity);return null;
        });
        // 光照按区块只重建一次，随后逐格邻居通知、独立核验，实体最后生成。
        for(int cx=min[0]>>4;cx<=max[0]>>4;cx++)for(int cz=min[2]>>4;cz<=max[2]>>4;cz++){
            check();write(3,cx<<4,0,cz<<4,"",0,null,false);
        }
        for(ConstructionSliceSpool spool:spools){check();spool.seal();}
        detail="恢复全部方块";return total;
    }
    private int[] position(long x,long y,long z)throws IOException {
        long[] p=facts.transform.cell(x,y,z);
        if(p[0]<-30000000||p[0]>=30000000||p[2]<-30000000||p[2]>=30000000||p[1]<0||p[1]>=height)throw new IOException("创造恢复坐标超出世界范围");
        return new int[]{Math.toIntExact(p[0]),Math.toIntExact(p[1]),Math.toIntExact(p[2])};
    }
    private void cell(ContentReader reader,long x,long y,long z,ContentRecord body)throws IOException {
        check();ForgeCreativeRestoreContent.Cell cell=ForgeCreativeRestoreContent.cell(reader,x,y,z,body);
        int[] p=position(x,y,z);Block block=ForgeCreativeRestoreWorld.block(cell.identity);
        try { metadataStorage.require(cell.identity,cell.metadata); }
        catch(IOException error){throw new IOException(error.getMessage()+" @ "+x+","+y+","+z,error);}
        if(cell.tag!=null&&!block.hasTileEntity(cell.metadata))throw new IOException("原始TE资料与方块能力不符："+cell.identity+" @ "+x+","+y+","+z);
        // hasTileEntity 可仅声明整类方块能力；实际格位是否需要 TE 由宿主线程调用工厂确认。
        if(cell.tag==null&&block.hasTileEntity(cell.metadata))write(6,p[0],p[1],p[2],cell.identity,cell.metadata,null,false);
        if(cell.tag!=null){if(!cell.tag.hasKey("id",8))throw new IOException("原始TE缺少类型");cell.tag.setInteger("x",p[0]);cell.tag.setInteger("y",p[1]);cell.tag.setInteger("z",p[2]);}
        if(cell.tag!=null)preflight("tile",cell.tag.getString("id"));
        write(0,p[0],p[1],p[2],cell.identity,cell.metadata,cell.tag,cell.tag!=null);
        if(cell.tag!=null)write(1,p[0],p[1],p[2],cell.identity,cell.metadata,cell.tag,true);
        write(4,p[0],p[1],p[2],cell.identity,cell.metadata,null,false);
        write(5,p[0],p[1],p[2],cell.identity,cell.metadata,null,cell.tag!=null);
    }
    private void entity(ContentRecord record)throws IOException {
        check();NBTTagCompound tag=ForgeCreativeRestoreContent.entity(record);
        preflight("entity",tag.getString("id"));tag.setInteger("Dimension",facts.dimension);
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
        write(2,(int)Math.floor(target[0]),(int)Math.floor(target[1]),(int)Math.floor(target[2]),"",0,tag,true);
    }
    private static void translateHanging(NBTTagCompound tag,double dx,double dy,double dz)throws IOException {
        if(!tag.hasKey("TileX")&&!tag.hasKey("TileY")&&!tag.hasKey("TileZ"))return;
        if(!tag.hasKey("TileX",3)||!tag.hasKey("TileY",3)||!tag.hasKey("TileZ",3)||dx!=Math.rint(dx)||dy!=Math.rint(dy)||dz!=Math.rint(dz))throw new IOException("悬挂实体锚点不能可靠平移");
        tag.setInteger("TileX",Math.toIntExact(Math.addExact(tag.getInteger("TileX"),(long)dx)));
        tag.setInteger("TileY",Math.toIntExact(Math.addExact(tag.getInteger("TileY"),(long)dy)));
        tag.setInteger("TileZ",Math.toIntExact(Math.addExact(tag.getInteger("TileZ"),(long)dz)));
    }
    private void preflight(String kind,String identity)throws IOException {
        NBTTagCompound tag=new NBTTagCompound();tag.setString("id",identity);write(6,0,0,0,kind,0,tag,false);
    }
    private static long charge(long length){return Math.addExact(1024,Math.multiplyExact(length,12));}
    private void write(int phase,int x,int y,int z,String identity,int metadata,NBTTagCompound tag,boolean tile)throws IOException {
        check();byte[] nbt=tag==null?null:NbtSnapshot.encode(tag);
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();DataOutputStream data=new DataOutputStream(bytes);
        data.writeInt(x);data.writeInt(y);data.writeInt(z);data.writeUTF(identity);data.writeInt(metadata);data.writeBoolean(tile);
        data.writeInt(nbt==null?0:nbt.length);if(nbt!=null)data.write(nbt);data.flush();byte[] payload=bytes.toByteArray();
        if(payload.length>ValueCodec.MAX_BYTES||charge(payload.length)>available)throw new IOException("单条创造恢复资料超过快照额度或片段上限："+payload.length);
        spools[phase].append(phase==3||phase==6?0:order.slice(x,y,z),payload);total=Math.incrementExact(total);
    }
    @Override public CreativeRestoreJob.Next next(long bytes)throws IOException {
        if(cancelled)return new CreativeRestoreJob.Next(Collections.emptyList(),512,true);
        if(lease==null||!lease.valid())throw new IOException("恢复期间蓝图来源失效");
        lease.read(reader->null);
        List<CreativeRestoreJob.Operation> operations=new ArrayList<>();long occupied=0,minimum=512;
        // 字节额度约束驻留资料；宿主按逐动作截止时间让出执行权。固定条数会让小动作批次反复跨 tick 空等。
        while(stage<paths.length){
            check();int selected=PHASES[stage];
            ConstructionSliceSpool spool=spools[selected];int length=spool.nextLength();
            if(length<0){spool.close();stage++;if(!operations.isEmpty())break;continue;}
            long charged=charge(length);if(charged>bytes-occupied){minimum=charged;break;}
            byte[] payload=spool.read();DataInputStream data=new DataInputStream(new ByteArrayInputStream(payload));
            int x=data.readInt(),y=data.readInt(),z=data.readInt();String identity=data.readUTF();int metadata=data.readInt();boolean tile=data.readBoolean();int nbtLength=data.readInt();
            if(nbtLength<0||nbtLength>data.available())throw new IOException("恢复NBT长度非法");
            NBTTagCompound tag=null;if(nbtLength!=0){byte[] nbt=new byte[nbtLength];data.readFully(nbt);tag=NbtSnapshot.decode(nbt);}
            if(data.available()!=0)throw new IOException("恢复清单有尾随字段");
            final int phase=selected;final NBTTagCompound captured=tag!=null?tag:tile?new NBTTagCompound():null;
            operations.add(new CreativeRestoreJob.Operation(){
                @Override public void apply()throws IOException{world.apply(phase,x,y,z,identity,metadata,captured);}
                @Override public int phase(){return phase;}
            });occupied+=charged;
        }
        int current=operations.isEmpty()?-1:operations.get(0).phase();
        detail=stage<NAMES.length?NAMES[stage]:"恢复清单已消费";
        for(int i=0;i<PHASES.length;i++)if(PHASES[i]==current){detail=NAMES[i];break;}
        return new CreativeRestoreJob.Next(operations,operations.isEmpty()?minimum:512,stage==paths.length);
    }
    @Override public void close()throws IOException {
        IOException failure=null;
        for(int i=0;i<spools.length;i++)if(spools[i]!=null)try{spools[i].close();}catch(IOException error){failure=merge(failure,error);}finally{spools[i]=null;}
        if(lease!=null)try{lease.close();}catch(IOException error){failure=merge(failure,error);}finally{lease=null;}
        if(access!=null)try{access.close();}catch(IOException error){failure=merge(failure,error);}finally{access=null;}
        for(Path path:paths)if(path!=null)try{Files.deleteIfExists(path);}catch(IOException error){failure=merge(failure,error);}
        for(Path path:indexes)if(path!=null)try{Files.deleteIfExists(path);}catch(IOException error){failure=merge(failure,error);}
        if(directory!=null)try{Files.deleteIfExists(directory);}catch(IOException error){failure=merge(failure,error);}
        if(failure!=null)throw failure;
    }
    private static IOException merge(IOException first,IOException next){if(first==null)return next;first.addSuppressed(next);return first;}
}
