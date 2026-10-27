package club.heiqi.qz_architect.platform.forge.construction;

import java.io.IOException;
import java.util.UUID;
import java.util.Map;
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
    private final Thread host=Thread.currentThread();
    private final WorldServer world;
    private final ForgeConstructionChunks chunks;
    private final ForgeConstructionChunks lightChunks;
    private boolean lightWindow;
    private int lightMinX,lightMinZ,lightMaxX,lightMaxZ;
    private boolean closed,dirty;
    private int heldX,heldZ;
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
        if(!chunks.holds(x,z)){releaseChunk();chunks.acquire(x,z);heldX=x;heldZ=z;}
        try{
            if(stage==0||stage==3||stage==4)ensureLightWindow(x,z);
            Chunk chunk=world.getChunkFromChunkCoords(x>>4,z>>4);
            if(stage==3){chunk.generateSkylightMap();chunk.setChunkModified();return;}
            if(stage==2){spawn(tag);return;}
            Block block=block(identity);
            if(stage==0){
                // 初始TE与格位一起安装，取消不会留下已完成箱体无库存；最终TE仍在全部方块后重装。
                TileEntity initial=tag==null?null:TileEntity.createAndLoadEntity(tag);
                if(tag!=null&&initial==null)throw new IOException("原始TE无法构造："+tag.getString("id"));
                world.removeTileEntity(x,y,z);
                ExtendedBlockStorage[] sections=chunk.getBlockStorageArray();int index=y>>4;
                if(sections[index]==null)sections[index]=new ExtendedBlockStorage(index<<4,!world.provider.hasNoSky);
                sections[index].func_150818_a(x&15,y&15,z&15,block);
                sections[index].setExtBlockMetadata(x&15,y&15,z&15,metadata);chunk.setChunkModified();dirty=true;
                if(initial!=null){world.setTileEntity(x,y,z,initial);initial.markDirty();}
                updateLight(x,y,z);world.markBlockForUpdate(x,y,z);
            }else if(stage==1){
                verify(x,y,z,block,metadata,false);TileEntity tile=TileEntity.createAndLoadEntity(tag);
                if(tile==null)throw new IOException("TE类型不可用："+tag.getString("id"));
                world.setTileEntity(x,y,z,tile);tile.markDirty();
                if(world.getTileEntity(x,y,z)!=tile)throw new IOException("平台未接受原始TE："+x+","+y+","+z);
            }else if(stage==4){updateLight(x,y,z);world.markBlockForUpdate(x,y,z);world.notifyBlocksOfNeighborChange(x,y,z,block);}
            else if(stage==5)verify(x,y,z,block,metadata,tag!=null);
            else throw new IOException("未知创造恢复阶段");
        }catch(IOException|RuntimeException error){try{releaseChunk();}catch(RuntimeException cleanup){error.addSuppressed(cleanup);}throw error;}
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
    /** World.updateLightByType 要求坐标周围17格的全部区块存在。
     * 使用同一整数区块边界计算，缓存精确矩形；交集票据保留，只申请滑出窗口的新边缘。 */
    private void ensureLightWindow(int x,int z)throws IOException {
        int minX=(x-17)>>4,minZ=(z-17)>>4,maxX=(x+17)>>4,maxZ=(z+17)>>4;
        if(lightWindow&&lightMinX==minX&&lightMinZ==minZ&&lightMaxX==maxX&&lightMaxZ==maxZ)return;
        lightWindow=false;lightChunks.retainChunks(minX,minZ,maxX,maxZ);
        lightMinX=minX;lightMinZ=minZ;lightMaxX=maxX;lightMaxZ=maxZ;lightWindow=true;
    }
    private void updateLight(int x,int y,int z)throws IOException {
        // func_147451_t 对两类结果做 OR，不能用于确认两种光照都处理成功。
        if(!world.doChunksNearChunkExist(x,y,z,17))throw new IOException("创造恢复光照邻区块不完整");
        if(!world.provider.hasNoSky&&!world.updateLightByType(EnumSkyBlock.Sky,x,y,z))throw new IOException("创造恢复天光更新未执行");
        if(!world.updateLightByType(EnumSkyBlock.Block,x,y,z))throw new IOException("创造恢复方块光更新未执行");
    }
    private void flush(){
        if(dirty){world.getChunkFromChunkCoords(heldX>>4,heldZ>>4).generateSkylightMap();dirty=false;}
    }
    private void releaseChunk(){try{flush();}finally{chunks.close();}}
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
    @Override public void close(){
        if(Thread.currentThread()!=host)throw new IllegalStateException("创造恢复关闭必须在服务器线程");
        try{releaseChunk();}finally{try{lightChunks.close();}finally{lightWindow=false;closed=true;}}
    }
}
