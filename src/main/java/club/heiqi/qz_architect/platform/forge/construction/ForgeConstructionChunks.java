package club.heiqi.qz_architect.platform.forge.construction;

import java.io.IOException;
import net.minecraft.world.WorldServer;
import net.minecraft.world.ChunkCoordIntPair;
import net.minecraftforge.common.ForgeChunkManager;
import net.minecraftforge.common.ForgeChunkManager.Ticket;

/** 动作期间的实际占用，不持久恢复票据，也不设置 Architect 全局加载额度。 */
public final class ForgeConstructionChunks implements AutoCloseable {
    private static Object mod;
    private final Thread host=Thread.currentThread();
    private final WorldServer world;
    private final java.util.Map<ChunkCoordIntPair,Ticket> tickets=new java.util.HashMap<>();
    public static void initialize(Object instance){
        mod=instance;
        ForgeChunkManager.setForcedChunkLoadingCallback(instance,(tickets,loadedWorld)->{
            // 加载占用是本次运行资源；重启后业务作业按需重新申请。
            for(Ticket saved:tickets)ForgeChunkManager.releaseTicket(saved);
        });
    }
    public ForgeConstructionChunks(WorldServer world){this.world=world;}
    private void requireHost(){if(Thread.currentThread()!=host)throw new IllegalStateException("建造区块占用必须在服务器宿主线程");}
    public boolean holds(int x,int z){requireHost();return tickets.containsKey(new ChunkCoordIntPair(x>>4,z>>4));}
    public void acquire(int x,int z)throws IOException{
        requireHost();if(holds(x,z))return;
        if(tickets.size()>=64)throw new IOException("安装组区块占用超限");
        if(mod==null)throw new IOException("建造区块加载回调尚未注册");
        Ticket next=ForgeChunkManager.requestTicket(mod,world,ForgeChunkManager.Type.NORMAL);
        if(next==null)throw new IOException("Forge 未提供建造区块票据，请检查服务器区块加载配置");
        Ticket ticket=next;ChunkCoordIntPair chunk=new ChunkCoordIntPair(x>>4,z>>4);tickets.put(chunk,ticket);
        try{
            ForgeChunkManager.forceChunk(ticket,chunk);
            if(!ticket.getChunkList().contains(chunk))throw new IOException("Forge 未保留动作所需区块占用");
            world.getChunkFromChunkCoords(chunk.chunkXPos,chunk.chunkZPos);
            if(!world.getChunkProvider().chunkExists(chunk.chunkXPos,chunk.chunkZPos))throw new IOException("动作区块尚未就绪");
        }catch(IOException|RuntimeException failure){
            try{close();}catch(RuntimeException cleanup){failure.addSuppressed(cleanup);}
            throw failure;
        }
    }
    @Override public void close(){
        requireHost();RuntimeException failed=null;java.util.Iterator<Ticket> iterator=tickets.values().iterator();
        while(iterator.hasNext()){Ticket held=iterator.next();try{ForgeChunkManager.releaseTicket(held);iterator.remove();}catch(RuntimeException e){if(failed==null)failed=e;else failed.addSuppressed(e);}}
        if(failed!=null)throw failed;
    }
}
