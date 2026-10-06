package club.heiqi.qz_architect.platform.forge.construction;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;
import net.minecraft.block.Block;
import net.minecraft.item.Item;
import net.minecraft.world.WorldServer;
import club.heiqi.qz_architect.content.vanilla.VanillaConstruction;
import club.heiqi.qz_architect.content.vanilla.VanillaContracts;
import club.heiqi.qz_architect.core.capture.SnapshotBudget;
import club.heiqi.qz_architect.core.construction.ScanJob;
import club.heiqi.qz_architect.core.construction.ScanJob.Actual;
import club.heiqi.qz_architect.core.construction.ScanJob.Material;
import club.heiqi.qz_architect.core.construction.ScanJob.Source;
import club.heiqi.qz_architect.core.construction.ScanJob.Target;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.job.JobScheduler;
import club.heiqi.qz_architect.core.library.BlueprintLibrary;
import club.heiqi.qz_architect.storage.construction.ScanLedger;

/** 宿主注入共享worker与预算，返回作业由宿主scheduler.add；不自建池、不读取客户端世界。 */
public final class ForgeScanFactory {
    private ForgeScanFactory(){}
    public static ScanJob start(InstanceFacts fixed,WorldServer world,BlueprintLibrary library,Path resultsRoot,
        ExecutorService worker,JobScheduler scheduler,SnapshotBudget budget,Consumer<Runnable> mailbox,ScanJob.Listener listener){
        if(world==null||world.provider.dimensionId!=fixed.dimension)throw new IllegalArgumentException("扫描实例世界不符");
        final Thread host=Thread.currentThread();
        Map<String,Material> materials=new HashMap<>();
        for(String identity:VanillaContracts.FULL_BLOCKS){
            if(identity.equals("minecraft:air"))continue;
            Block block=(Block)Block.blockRegistry.getObject(identity);if(block==null)continue;
            Item item=Item.getItemFromBlock(block);if(item==null)continue;
            String itemIdentity=(String)Item.itemRegistry.getNameForObject(item);
            if(itemIdentity!=null)materials.put(identity,new Material(itemIdentity,0,1));
        }
        Source source=new Source(){
            private boolean closed;
            @Override public Actual read(Target target)throws IOException{
                if(Thread.currentThread()!=host)throw new IllegalStateException("现场扫描必须在服务器宿主线程");
                if(closed)throw new IOException("现场扫描已关闭");
                long[] p=fixed.transform.cell(target.x,target.y,target.z);
                int x=Math.toIntExact(p[0]),y=Math.toIntExact(p[1]),z=Math.toIntExact(p[2]);
                if(y<0||y>=world.getHeight())throw new IOException("扫描世界高度越界");
                // 同步按需访问沿用当前平台能力；返回值只有独立身份和数值，没有World/TE逃逸。
                Block block=world.getBlock(x,y,z);String identity=(String)Block.blockRegistry.getNameForObject(block);
                if(identity==null)throw new IOException("现场方块缺少注册身份");
                return new Actual(target,identity,world.getBlockMetadata(x,y,z),world.getTileEntity(x,y,z)!=null);
            }
            @Override public void close(){if(Thread.currentThread()!=host)throw new IllegalStateException("现场关闭必须在宿主线程");closed=true;}
        };
        return new ScanJob(fixed,source,new ScanLedger(fixed,library,resultsRoot,VanillaConstruction.registry(materials)),
            worker,scheduler,budget,mailbox,listener);
    }
}
