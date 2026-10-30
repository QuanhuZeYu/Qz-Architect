package club.heiqi.qz_architect.platform.forge.construction;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import net.minecraft.block.Block;
import net.minecraft.tileentity.TileEntityChest;
import net.minecraft.world.WorldServer;
import net.minecraftforge.common.util.ForgeDirection;
import club.heiqi.qz_architect.core.construction.ConstructionCapability;
import club.heiqi.qz_architect.core.construction.ConstructionStatus.Mode;
import club.heiqi.qz_architect.core.construction.ConstructionCapability.Action;
import club.heiqi.qz_architect.core.construction.ConstructionCapability.Placement;
import club.heiqi.qz_architect.core.construction.ConstructionCapability.Outcome;
import club.heiqi.qz_architect.core.construction.ConstructionCapability.Disposition;
import club.heiqi.qz_architect.core.construction.ConstructionData.Actual;
import club.heiqi.qz_architect.core.construction.ConstructionData.Target;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.platform.forge.content.ForgeVanillaStateCodec;

/** 宿主端口执行已声明动作；完整安装组在一次有界宿主机会执行，结果未知时保留现场与已扣材料。 */
public final class ForgeConstructionWorld implements ConstructionCapability.Source {
    private final Thread host=Thread.currentThread();
    private final ForgeMetadataStorage metadataStorage = new ForgeMetadataStorage();
    private final club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent content;
    private final InstanceFacts fixed;private final Mode mode;private final WorldServer world;private final ForgeConstructionChunks chunks;private final long cellBytes;private boolean closed;
    public ForgeConstructionWorld(InstanceFacts fixed,WorldServer world,Mode mode){this(fixed,world,mode,club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent.snapshot());}
    public ForgeConstructionWorld(InstanceFacts fixed,WorldServer world,Mode mode,club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent content){
        this.content=content;
        if(world==null||world.isRemote||world.provider.dimensionId!=fixed.dimension)throw new IllegalArgumentException("建造实例世界不符");
        this.fixed=fixed;this.mode=java.util.Objects.requireNonNull(mode);this.world=world;this.chunks=new ForgeConstructionChunks(world);
        long longest=0;for(Object block:Block.blockRegistry){String name=(String)Block.blockRegistry.getNameForObject(block);if(name!=null)longest=Math.max(longest,name.length());}
        this.cellBytes=Math.addExact(Math.addExact(224L,Math.multiplyExact(longest,2L)),content.maximumStateBytes());
    }
    @Override public long maximumCellBytes(){return cellBytes;}
    private void requireHost()throws IOException{if(Thread.currentThread()!=host)throw new IllegalStateException("建造世界访问必须在服务器宿主线程");if(closed)throw new IOException("建造世界用途已关闭");}
    private int[] position(Target target)throws IOException{
        long[] p=fixed.transform.cell(target.x,target.y,target.z);
        if(p[0]<-30000000||p[0]>=30000000||p[2]<-30000000||p[2]>=30000000||p[1]<0||p[1]>=world.getHeight())throw new IOException("建造世界坐标越界");
        return new int[]{Math.toIntExact(p[0]),Math.toIntExact(p[1]),Math.toIntExact(p[2])};
    }
    @Override public boolean prepare(Target target)throws IOException{
        requireHost();if(world.captureBlockSnapshots)throw new IOException("世界正在捕获其他动作快照，不能发起建造");
        int[] p=position(target);int minX=(p[0]-1)>>4,maxX=(p[0]+1)>>4,minZ=(p[2]-1)>>4,maxZ=(p[2]+1)>>4;
        for(Target member:target.members){p=position(member);minX=Math.min(minX,(p[0]-1)>>4);maxX=Math.max(maxX,(p[0]+1)>>4);minZ=Math.min(minZ,(p[2]-1)>>4);maxZ=Math.max(maxZ,(p[2]+1)>>4);}
        // 相邻格共用有界窗口与已有票据；宿主让出时由作业统一 release。
        chunks.retainChunks(minX,minZ,maxX,maxZ);return true;
    }
    private Actual at(Target target,int[] p)throws IOException{
        Block block=world.getBlock(p[0],p[1],p[2]);String name=(String)Block.blockRegistry.getNameForObject(block);
        if(name==null)throw new IOException("现场方块缺少注册身份");
        boolean support=ForgeBlockInstallation.supported(world,p,target);
        int sourceToken=world.getBlockMetadata(p[0],p[1],p[2]);
        boolean tileEntity=world.getTileEntity(p[0],p[1],p[2])!=null;
        return new Actual(target,name,content.observe(name,sourceToken,world.getTileEntity(p[0],p[1],p[2])), sourceToken,tileEntity,support,Collections.emptyList(),!tileEntity&&(block.isAir(world,p[0],p[1],p[2])||block.isReplaceable(world,p[0],p[1],p[2])));
    }
    @Override public Actual read(Target target)throws IOException{
        requireHost();boolean temporary=false;int[] p=position(target);if(!chunks.holds(p[0],p[2]))temporary=true;
        for(Target member:target.members){int[] q=position(member);if(!chunks.holds(q[0],q[2]))temporary=true;}
        if(temporary)prepare(target);
        try{Actual current=at(target,p);List<Actual> members=new ArrayList<>();for(Target member:target.members)members.add(at(member,position(member)));
            return new Actual(target,current.identity,current.state,current.sourceToken,current.tileEntity,current.solidSupport,members,current.replaceable);
        }finally{if(temporary)chunks.close();}
    }
    private static boolean same(Actual a,Actual b){return a.identity.equals(b.identity)&&a.sourceToken==b.sourceToken&&a.tileEntity==b.tileEntity&&a.solidSupport==b.solidSupport&&a.replaceable==b.replaceable;}
    private static boolean air(Actual value){return value.identity.equals("minecraft:air")&&!value.tileEntity;}
    private static boolean matches(Actual value,Placement target){return value.identity.equals(target.identity)&&target.state.equals(value.state)&&value.tileEntity==target.tileEntity;}
    private static Outcome unchanged(String reason){return new Outcome(Disposition.UNCHANGED,false,Collections.emptyList(),Collections.emptyList(),reason);}
    @Override public Outcome execute(Action action)throws IOException{
        requireHost();if(world.captureBlockSnapshots)return unchanged("世界正在捕获其他动作，未发起写入");
        if(action.force&&mode!=Mode.CREATIVE)throw new IOException("生存实例不得执行强制覆盖");
        boolean survival=mode==Mode.SURVIVAL,allSatisfied=true,allAir=true;
        List<int[]> positions=new ArrayList<>();List<Block> blocks=new ArrayList<>();
        int[] metadata=new int[action.placements.size()];int prepared=0;
        for(Placement member:action.placements){
            int[] p=position(member.target);for(int[] prior:positions)if(prior[0]==p[0]&&prior[1]==p[1]&&prior[2]==p[2])throw new IOException("安装组包含重复格位");positions.add(p);if(!chunks.holds(p[0],p[2]))throw new IOException("动作必需区块未持有占用");
            Actual before=at(member.target,p);if(!same(before,member.expected))return unchanged("现场已变化，未发起写入");
            allSatisfied&=matches(before,member);allAir&=before.replaceable;
            if(survival&&member.identity.equals("minecraft:air")&&!matches(before,member))return unchanged("生存建造保留目标空气格现场，未发起写入");
            Block target=(Block)Block.blockRegistry.getObject(member.identity);
            if(target==null||!member.identity.equals(Block.blockRegistry.getNameForObject(target)))throw new IOException("目标方块注册身份不可用："+member.identity);
            int encoded=content.encode(member.identity,member.state);
            if(encoded<0)throw new IOException("宿主版本不能编码目标语义状态："+member.identity);
            metadata[prepared++]=encoded;metadataStorage.require(member.identity,encoded);
            if(target.hasTileEntity(encoded)!=member.tileEntity)throw new IOException("目标状态与平台能力不符");
            boolean chest=member.identity.equals("minecraft:chest")||member.identity.equals("minecraft:trapped_chest");
            if(survival&&chest){
                // 箱体安装回调会调整相邻箱体朝向；生存安装遇到邻箱时保留整组现场。
                int[][] neighbors={{p[0]-1,p[2]},{p[0]+1,p[2]},{p[0],p[2]-1},{p[0],p[2]+1}};
                for(int[] neighbor:neighbors){chunks.acquire(neighbor[0],neighbor[1]);
                    if(world.getBlock(neighbor[0],p[1],neighbor[1])==target)return unchanged("相邻箱体会受安装回调影响，保留现场");}
            }
            if(chest&&before.identity.equals(member.identity)&&!(world.getTileEntity(p[0],p[1],p[2]) instanceof TileEntityChest))return unchanged("箱体现场方块实体类型不支持");
            boolean configuration=member.tileEntity&&before.identity.equals(member.identity)&&before.tileEntity;
            if(!survival&&!action.force&&!matches(before,member)&&!configuration&&!air(before))return unchanged("现场主体冲突，未发起写入");
            if(!before.solidSupport)return unchanged("目标安装缺少支撑或放置条件，未发起写入");
            blocks.add(target);
        }
        // 宿主的可替换判定包含高草等正常放置空间；旧箱体和不可替换方块仍由整组保留。
        if(survival){if(allSatisfied)return unchanged("安装组已经满足，未发起写入");if(!allAir)return unchanged("生存安装组包含不可替换方块，保留整组现场");}
        boolean mutated=false,accepted=false;
        for(int i=0;i<action.placements.size();i++){
            Placement member=action.placements.get(i);int[] p=positions.get(i);Actual before=at(member.target,p);
            // 前一个成员的宿主回调也可能改变后续格位；写入前再次核对可替换事实与观测凭证。
            if(survival&&(!before.replaceable||!same(before,member.expected)))return accepted||mutated?new Outcome(Disposition.UNKNOWN,false,Collections.emptyList(),Collections.emptyList(),"安装期间成员被改变，保留现场，已扣材料不退"):unchanged("写入前现场已变化，未发起写入");
            if(matches(before,member))continue;
            // 创造配置保留当前 TE 与库存；组合安装完全部成员后统一通知，保护床的完整组成。
            boolean written;
            if(!survival&&member.tileEntity&&before.identity.equals(member.identity)&&before.tileEntity)written=world.setBlockMetadataWithNotify(p[0],p[1],p[2],metadata[i],0);
            else written=world.setBlock(p[0],p[1],p[2],blocks.get(i),metadata[i],0);
            accepted|=written;mutated|=!same(before,at(member.target,p));
            if(written&&world.getBlock(p[0],p[1],p[2])==blocks.get(i)){
                world.setBlockMetadataWithNotify(p[0],p[1],p[2],metadata[i],0);
                if(member.tileEntity)ForgeBlockInstallation.configure(world.getTileEntity(p[0],p[1],p[2]),member.identity,member.state,metadata[i]);
            }
        }
        for(int i=0;i<action.placements.size();i++){int[] p=positions.get(i);world.markBlockForUpdate(p[0],p[1],p[2]);world.notifyBlocksOfNeighborChange(p[0],p[1],p[2],blocks.get(i));}
        boolean complete=true,unchanged=true;
        for(int i=0;i<action.placements.size();i++){Placement member=action.placements.get(i);Actual after=at(member.target,positions.get(i));complete&=matches(after,member);unchanged&=same(after,member.expected);}
        if(complete)return new Outcome(Disposition.APPLIED,true,action.materials,action.returned,"");
        if(!accepted&&!mutated&&unchanged)return unchanged("平台拒绝写入且现场保持原状");
        return new Outcome(Disposition.UNKNOWN,false,Collections.emptyList(),Collections.emptyList(),"安装组结果不明，保留现场，已扣材料不退");
    }
    @Override public void release(){if(Thread.currentThread()!=host)throw new IllegalStateException("区块释放必须在宿主线程");chunks.close();}
    @Override public void close(){release();closed=true;}
}
