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
    /** 已经实机确认的高频区块就绪缺口，由作业日志按类型汇总，避免逐动作重复堆栈。 */
    static final class ChunkNotReadyException extends IOException {
        private static final long serialVersionUID=1L;
        ChunkNotReadyException(ChunkCoordIntPair chunk){super("动作区块尚未就绪 chunk="+chunk.chunkXPos+","+chunk.chunkZPos);}
    }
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
            if(!world.getChunkProvider().chunkExists(chunk.chunkXPos,chunk.chunkZPos))throw new ChunkNotReadyException(chunk);
        }catch(IOException|RuntimeException failure){
            try{close();}catch(RuntimeException cleanup){failure.addSuppressed(cleanup);}
            throw failure;
        }
    }
    /** 保留有界区块矩形，交集继续复用原票据，仅归还离开窗口的占用并申请新增边缘。
     * 参数是区块坐标；调用方按职责维护滑动窗口，不更改 Forge 的服务器配额。 */
    public void retainChunks(int minX,int minZ,int maxX,int maxZ)throws IOException {
        requireHost();
        long width=(long)maxX-minX+1,depth=(long)maxZ-minZ+1;
        if(width<=0||depth<=0||width>64||depth>64||width*depth>64)throw new IOException("区块占用窗口超过有界上限");
        java.util.Iterator<java.util.Map.Entry<ChunkCoordIntPair,Ticket>> iterator=tickets.entrySet().iterator();
        while(iterator.hasNext()){
            java.util.Map.Entry<ChunkCoordIntPair,Ticket> entry=iterator.next();ChunkCoordIntPair position=entry.getKey();
            if(position.chunkXPos<minX||position.chunkXPos>maxX||position.chunkZPos<minZ||position.chunkZPos>maxZ){
                ForgeChunkManager.releaseTicket(entry.getValue());iterator.remove();
            }
        }
        for(int x=minX;x<=maxX;x++)for(int z=minZ;z<=maxZ;z++)acquire(Math.multiplyExact(x,16),Math.multiplyExact(z,16));
    }
    @Override public void close(){
        requireHost();RuntimeException failed=null;java.util.Iterator<Ticket> iterator=tickets.values().iterator();
        while(iterator.hasNext()){Ticket held=iterator.next();try{ForgeChunkManager.releaseTicket(held);iterator.remove();}catch(RuntimeException e){if(failed==null)failed=e;else failed.addSuppressed(e);}}
        if(failed!=null)throw failed;
    }
}
