package club.heiqi.qz_architect.platform.forge.construction;

import java.io.IOException;
import java.util.UUID;
import java.util.Map;
import java.util.Arrays;
import java.util.BitSet;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import cpw.mods.fml.relauncher.ReflectionHelper;
import net.minecraft.block.Block;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityList;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.WorldServer;
import net.minecraft.world.EnumSkyBlock;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;
import club.heiqi.qz_architect.core.construction.CreativeRestoreJob;
import club.heiqi.qz_architect.core.instance.InstanceFacts;

/** 原始快照的世界端口。直接写区块存储，避免 setBlock 的 onBlockAdded/breakBlock 在半成品上执行。
 * 逐格保持初始TE一致，全体方块完成后重新加载最终TE，再发布邻居更新并核验；不运行原版放置规则。 */
final class ForgeCreativeRestoreWorld implements CreativeRestoreJob.WorldAccess {
    private static final Method RELIGHT_COLUMN=ReflectionHelper.findMethod(Chunk.class,null,
        new String[]{"relightBlock","func_76615_h"},int.class,int.class,int.class);
    private final Thread host=Thread.currentThread();
    private final WorldServer world;
    private final ForgeConstructionChunks chunks;
    private final ForgeConstructionChunks lightChunks;
    // 工作集只属于当前 world-aligned 16³ 单元；预算退出保留游标和区块占用，完成刷新才释放。
    private final BitSet updates=new BitSet(4096),lights=new BitSet(4096);
    private final int[] columnTops=new int[256];
    private Chunk chunk;
    private ExtendedBlockStorage section;
    private int baseX,baseY,baseZ;
    private boolean closed,modified,relightAll,lightWindow,flushing;
    private int flushPhase,flushColumn,flushLight,flushUpdate;
    private IOException flushFailure;
    ForgeCreativeRestoreWorld(InstanceFacts facts,WorldServer world){
        if(world==null||world.isRemote||world.provider.dimensionId!=facts.dimension)throw new IllegalArgumentException("创造恢复世界与实例不符");
        this.world=world;chunks=new ForgeConstructionChunks(world);lightChunks=new ForgeConstructionChunks(world);
    }
    int height(){return world.getHeight();}
    private void requireHost()throws IOException {
        if(Thread.currentThread()!=host)throw new IllegalStateException("创造恢复世界操作必须在服务器线程");
        if(closed)throw new IOException("创造恢复世界端口已关闭");
        if(world.captureBlockSnapshots)throw new IOException("世界正在捕获其他操作，不能恢复原始数据");
    }
    static Block block(String identity)throws IOException {
        Block block=(Block)Block.blockRegistry.getObject(identity);
        if(block==null||!identity.equals(Block.blockRegistry.getNameForObject(block)))throw new IOException("方块注册身份不可用："+identity);
        return block;
    }
    void apply(int stage,int x,int y,int z,String identity,int metadata,NBTTagCompound tag)throws IOException {
        requireHost();if(stage==6){
            if(tag==null){
                // Malisis Doors 等提供者对上半部返回 null；接口能力不等于每个 metadata 都有 TE。
                // 仅确认工厂是否需要来源数据，不安装默认 TE；缺失资料仍须在任何写世界之前失败。
                if(block(identity).createTileEntity(world,metadata)!=null)throw new IOException("原始TE资料缺失："+identity+" metadata="+metadata+" @ "+x+","+y+","+z);
            }else preflight(identity,metadata,tag);
            return;
        }
            acquireUnit(x,y,z);
            if(stage==0||stage==1||stage==3||stage==4)ensureLightWindow();
            if(stage==3){relightAll=true;return;}
            if(stage==2){spawn(tag);return;}
            Block block=block(identity);
            if(stage==0){
                // 初始TE与格位一起安装，取消不会留下已完成箱体无库存；最终TE仍在全部方块后重装。
                TileEntity initial=tag==null?null:TileEntity.createAndLoadEntity(tag);
                if(tag!=null&&initial==null)throw new IOException("原始TE无法构造："+tag.getString("id"));
                queueUpdate(x,y,z,true);modified=true;
                world.removeTileEntity(x,y,z);
                if(section==null){section=chunk.getBlockStorageArray()[y>>4];if(section==null)section=createSection();}
                section.func_150818_a(x&15,y&15,z&15,block);
                section.setExtBlockMetadata(x&15,y&15,z&15,metadata);
                if(initial!=null){world.setTileEntity(x,y,z,initial);initial.markDirty();}
            }else if(stage==1){
                verify(x,y,z,block,metadata,false);TileEntity tile=TileEntity.createAndLoadEntity(tag);
                if(tile==null)throw new IOException("TE类型不可用："+tag.getString("id"));
                queueUpdate(x,y,z,true);
                world.setTileEntity(x,y,z,tile);tile.markDirty();
                if(world.getTileEntity(x,y,z)!=tile)throw new IOException("平台未接受原始TE："+x+","+y+","+z);
            }else if(stage==4){queueUpdate(x,y,z,false);world.notifyBlocksOfNeighborChange(x,y,z,block);}
            else if(stage==5)verify(x,y,z,block,metadata,tag!=null);
            else throw new IOException("未知创造恢复阶段");
    }
    private void verify(int x,int y,int z,Block block,int metadata,boolean tile)throws IOException {
        if(world.getBlock(x,y,z)!=block||world.getBlockMetadata(x,y,z)!=metadata)throw new IOException("恢复后方块状态不符："+x+","+y+","+z);
        if(tile&&world.getTileEntity(x,y,z)==null)throw new IOException("恢复后TE缺失："+x+","+y+","+z);
    }
    private void spawn(NBTTagCompound tag)throws IOException {
        // 捕获并未声明实体关系图能力；已存在的关系不能被忽略后报告完整成功。
        if(tag.hasKey("Riding")||tag.hasKey("Leash"))throw new IOException("实体关系来源尚无完整恢复能力");
        UUID id=UUID.randomUUID();tag.setLong("UUIDMost",id.getMostSignificantBits());tag.setLong("UUIDLeast",id.getLeastSignificantBits());
        tag.removeTag("PersistentIDMSB");tag.removeTag("PersistentIDLSB");
        Entity entity=EntityList.createEntityFromNBT(tag,world);
        if(entity==null)throw new IOException("实体类型不可用："+tag.getString("id"));
        // readFromNBT 已按实际Pos构建位置；悬挂实体还会按Tile锚点专门重建包围盒，不能再次定位。
        if(!world.spawnEntityInWorld(entity)||entity.isDead)throw new IOException("平台未接受恢复实体："+tag.getString("id"));
    }
    private void acquireUnit(int x,int y,int z)throws IOException {
        int nextX=x&~15,nextY=y&~15,nextZ=z&~15;
        if(flushing)throw new IOException("创造恢复上一单元尚未刷新完成");
        if(chunk!=null&&baseX==nextX&&baseY==nextY&&baseZ==nextZ)return;
        if(chunk!=null)throw new IOException("创造恢复跨单元前尚有待提交更新");
        chunks.acquire(x,z);
        baseX=nextX;baseY=nextY;baseZ=nextZ;chunk=world.getChunkFromChunkCoords(x>>4,z>>4);
        section=y>=0&&y<world.getHeight()?chunk.getBlockStorageArray()[y>>4]:null;
    }
    private ExtendedBlockStorage createSection(){
        ExtendedBlockStorage created=new ExtendedBlockStorage(baseY,!world.provider.hasNoSky);
        // null section 的 Sky 由高度图隐含；安装存储前保留每格原有值，避免未触及空气突然变暗。
        if(!world.provider.hasNoSky)for(int x=0;x<16;x++)for(int z=0;z<16;z++)for(int y=0;y<16;y++)
            created.setExtSkylightValue(x,y,z,chunk.getSavedLightValue(EnumSkyBlock.Sky,x,baseY+y,z));
        chunk.getBlockStorageArray()[baseY>>4]=created;return created;
    }
    private void queueUpdate(int x,int y,int z,boolean column){
        int local=(x&15)|((z&15)<<4)|((y&15)<<8);updates.set(local);lights.set(local);
        if(column){int index=local&255;columnTops[index]=Math.max(columnTops[index],y+1);}
    }
    /** 两类光传播保留原版删光再回填；列入口还访问四邻列，因此窗口覆盖单元外18格。 */
    private void ensureLightWindow()throws IOException {
        if(lightWindow)return;
        lightChunks.retainChunks((baseX-18)>>4,(baseZ-18)>>4,(baseX+33)>>4,(baseZ+33)>>4);lightWindow=true;
    }
    private void updateLight(int x,int y,int z)throws IOException {
        // func_147451_t 对两类结果做 OR，不能用于确认两种光照都处理成功。
        if(!world.doChunksNearChunkExist(x,y,z,17))throw new IOException("创造恢复光照邻区块不完整");
        if(!world.provider.hasNoSky&&!world.updateLightByType(EnumSkyBlock.Sky,x,y,z))throw new IOException("创造恢复天光更新未执行");
        if(!world.updateLightByType(EnumSkyBlock.Block,x,y,z))throw new IOException("创造恢复方块光更新未执行");
    }
    /** relightBlock 从 max(旧高度,最高变动格+1) 下扫，维护高度图和旧新高度之间的直射天光。
     * 不能用 generateSkylightMap 替代：它既不传播方块光，也不清除封顶下方原有的正天光。 */
    private void relightColumn(int index,int top)throws IOException {
        int x=index&15,z=index>>4,previous=chunk.heightMap[index];
        // 原版入口以 &255 读取旧高度；保留真实扫描起点，再将256归到255，顶格另行传播。
        top=Math.max(top,previous);if(previous==256)chunk.heightMap[index]=255;
        chunk.precipitationHeightMap[index]=-999;
        try{RELIGHT_COLUMN.invoke(chunk,x,top,z);}
        catch(IllegalAccessException error){chunk.heightMap[index]=previous;throw new IOException("原版列光照入口不可用",error);}
        catch(InvocationTargetException error){
            Throwable cause=error.getCause();
            if(cause instanceof Error)throw (Error)cause;
            throw new IOException("原版列光照修复失败 @ "+(baseX+x)+","+(baseZ+z),cause);
        }
        if(previous==256&&!world.provider.hasNoSky){
            if(!world.updateLightByType(EnumSkyBlock.Sky,baseX+x,255,baseZ+z))throw new IOException("创造恢复顶层天光更新未执行");
        }
    }
    private static IOException collect(IOException previous,Exception error){
        IOException failure=error instanceof IOException?(IOException)error:new IOException("创造恢复批次刷新失败",error);
        if(previous==null)return failure;previous.addSuppressed(failure);return previous;
    }
    private void flushAll()throws IOException {flush(Long.MAX_VALUE);}
    /** 预算结束保留同一单元和区块占用；宿主在返回 true 前不能安装下一批 cell。 */
    @Override public boolean flush(long deadline)throws IOException {
        requireHost();if(chunk==null)return true;
        if(!flushing){flushing=true;if(modified)chunk.setChunkModified();}
        boolean attempted=false;
        while(true){
            if(flushPhase==0){
                if(!relightAll&&lights.isEmpty()){flushPhase=2;continue;}
                if(flushColumn<columnTops.length){
                    int index=flushColumn,top=relightAll?chunk.getTopFilledSegment()+16:columnTops[index];
                    if(top==0){flushColumn++;continue;}
                    if(attempted&&System.nanoTime()>=deadline)return false;
                    attempted=true;flushColumn++;
                    try{relightColumn(index,top);}catch(IOException|RuntimeException error){flushFailure=collect(flushFailure,error);}
                    continue;
                }
                chunk.heightMapMinimum=Integer.MAX_VALUE;
                for(int height:chunk.heightMap)chunk.heightMapMinimum=Math.min(chunk.heightMapMinimum,height);
                flushPhase=1;
            }else if(flushPhase==1){
                int cell=lights.nextSetBit(flushLight);
                if(cell<0){flushPhase=2;continue;}
                if(attempted&&System.nanoTime()>=deadline)return false;
                attempted=true;flushLight=cell+1;
                // 每格保留原版删光再回填，处理旧光源删除与遮挡变化；phase4同样执行。
                try{updateLight(baseX+(cell&15),baseY+(cell>>8),baseZ+((cell>>4)&15));}
                catch(IOException|RuntimeException error){flushFailure=collect(flushFailure,error);}
            }else{
                int cell=updates.nextSetBit(flushUpdate);
                if(cell<0){finishFlush();return true;}
                if(attempted&&System.nanoTime()>=deadline)return false;
                attempted=true;flushUpdate=cell+1;
                // Forge按配置阈值发送section，并逐变动格发送TE；不可只上报前64格。
                try{world.markBlockForUpdate(baseX+(cell&15),baseY+(cell>>8),baseZ+((cell>>4)&15));}
                catch(RuntimeException error){flushFailure=collect(flushFailure,error);}
            }
        }
    }
    private void finishFlush()throws IOException {
        IOException failure=flushFailure;
        chunk=null;section=null;updates.clear();lights.clear();Arrays.fill(columnTops,0);
        modified=false;relightAll=false;lightWindow=false;flushing=false;
        flushPhase=0;flushColumn=0;flushLight=0;flushUpdate=0;flushFailure=null;
        try{chunks.close();}catch(RuntimeException error){failure=collect(failure,error);}
        try{lightChunks.close();}catch(RuntimeException error){failure=collect(failure,error);}
        if(failure!=null)throw failure;
    }
    private static void preflight(String kind,int unused,NBTTagCompound tag)throws IOException {
        String id=tag.getString("id");Class<?> type;
        if(kind.equals("tile")){
            Map<?,?> mappings=ReflectionHelper.getPrivateValue(TileEntity.class,null,"nameToClassMap","field_145855_i");
            type=(Class<?>)mappings.get(id);
        }else type=EntityList.stringToClassMapping.get(id);
        if(type==null||Modifier.isAbstract(type.getModifiers()))throw new IOException("来源类型未注册或不可实例化："+id);
        try{if(kind.equals("tile"))type.getConstructor();else type.getConstructor(net.minecraft.world.World.class);}
        catch(NoSuchMethodException error){throw new IOException("来源类型缺少平台构造入口："+id,error);}
    }
    @Override public void close()throws IOException {
        if(Thread.currentThread()!=host)throw new IllegalStateException("创造恢复关闭必须在服务器线程");
        if(closed)return;try{flushAll();}finally{closed=true;}
    }
}
