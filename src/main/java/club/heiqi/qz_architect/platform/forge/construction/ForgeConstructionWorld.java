package club.heiqi.qz_architect.platform.forge.construction;

import java.io.IOException;
import java.util.Collections;
import net.minecraft.block.Block;
import net.minecraft.world.WorldServer;
import club.heiqi.qz_architect.core.construction.ConstructionCapability;
import club.heiqi.qz_architect.core.construction.ConstructionCapability.Action;
import club.heiqi.qz_architect.core.construction.ConstructionCapability.Disposition;
import club.heiqi.qz_architect.core.construction.ConstructionCapability.Outcome;
import club.heiqi.qz_architect.core.construction.ScanJob.Actual;
import club.heiqi.qz_architect.core.construction.ScanJob.Target;
import club.heiqi.qz_architect.core.instance.InstanceFacts;

/** 正式完整方块动作的主线程世界端口；解释、扣料和结算由适配器与核心负责。 */
public final class ForgeConstructionWorld implements ConstructionCapability.Source {
    private final Thread host=Thread.currentThread();
    private final InstanceFacts fixed;
    private final WorldServer world;
    private final ForgeConstructionChunks chunks;
    private boolean closed;
    public ForgeConstructionWorld(InstanceFacts fixed,WorldServer world){
        if(world==null||world.isRemote||world.provider.dimensionId!=fixed.dimension)throw new IllegalArgumentException("建造实例世界不符");
        this.fixed=fixed;this.world=world;this.chunks=new ForgeConstructionChunks(world);
    }
    private void requireHost()throws IOException{
        if(Thread.currentThread()!=host)throw new IllegalStateException("建造世界访问必须在服务器宿主线程");
        if(closed)throw new IOException("建造世界用途已关闭");
    }
    private int[] position(Target target)throws IOException{
        long[] p=fixed.transform.cell(target.x,target.y,target.z);
        if(p[0]<-30000000||p[0]>=30000000||p[2]<-30000000||p[2]>=30000000||p[1]<0||p[1]>=world.getHeight())throw new IOException("建造世界坐标越界");
        return new int[]{Math.toIntExact(p[0]),Math.toIntExact(p[1]),Math.toIntExact(p[2])};
    }
    @Override public boolean prepare(Target target)throws IOException{
        requireHost();int[] p=position(target);
        if(world.captureBlockSnapshots)throw new IOException("世界正在捕获其他动作快照，不能发起建造");
        chunks.acquire(p[0],p[2]);return true;
    }
    private Actual at(Target target,int[] p)throws IOException{
        Block block=world.getBlock(p[0],p[1],p[2]);String name=(String)Block.blockRegistry.getNameForObject(block);
        if(name==null)throw new IOException("现场方块缺少注册身份");
        return new Actual(target,name,world.getBlockMetadata(p[0],p[1],p[2]),world.getTileEntity(p[0],p[1],p[2])!=null);
    }
    @Override public Actual read(Target target)throws IOException{
        requireHost();int[] p=position(target);boolean temporary=!chunks.holds(p[0],p[2]);
        if(temporary)chunks.acquire(p[0],p[2]);
        try{return at(target,p);}finally{if(temporary)chunks.close();}
    }
    private static boolean same(Actual a,Actual b){return a.identity.equals(b.identity)&&a.metadata==b.metadata&&a.tileEntity==b.tileEntity;}
    private static Outcome unchanged(String reason){return new Outcome(Disposition.UNCHANGED,false,Collections.emptyList(),Collections.emptyList(),reason);}
    @Override public Outcome execute(Action action)throws IOException{
        requireHost();int[] p=position(action.target);
        if(!chunks.holds(p[0],p[2]))throw new IOException("动作必需区块未持有占用");
        if(world.captureBlockSnapshots)return unchanged("世界正在捕获其他动作，未发起写入");
        Actual before=at(action.target,p);
        if(!same(before,action.expected))return unchanged("现场已变化，未发起写入");
        Block target=(Block)Block.blockRegistry.getObject(action.identity);
        if(target==null||!action.identity.equals(Block.blockRegistry.getNameForObject(target)))throw new IOException("目标方块注册身份不可用："+action.identity);
        if(action.metadata!=0||target.hasTileEntity(action.metadata))throw new IOException("该平台动作只接受无方块实体的完整方块主体");
        if(action.force&&fixed.type!=InstanceFacts.Type.CREATIVE)throw new IOException("生存实例不得执行强制覆盖");
        if(!action.force&&(!before.identity.equals("minecraft:air")||before.tileEntity))return unchanged("现场冲突，未发起写入");
        // Forge 写入可触发邻居回调；false 也要核现场，不能仅凭返回值退款。
        boolean written=world.setBlock(p[0],p[1],p[2],target,action.metadata,3);
        Actual after=at(action.target,p);
        if(after.identity.equals(action.identity)&&after.metadata==action.metadata&&!after.tileEntity)
            return new Outcome(Disposition.APPLIED,true,action.materials,Collections.emptyList(),"");
        if(!written&&same(before,after))return unchanged("平台拒绝写入且现场保持原状");
        return new Outcome(Disposition.UNKNOWN,false,Collections.emptyList(),Collections.emptyList(),"写入后的现场不满足明确结果，停止实例且不推断退款");
    }
    @Override public void release(){if(Thread.currentThread()!=host)throw new IllegalStateException("区块释放必须在宿主线程");chunks.close();}
    @Override public void close(){release();closed=true;}
}
