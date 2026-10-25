package club.heiqi.qz_architect.platform.forge.construction;

import java.nio.file.Path;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;
import net.minecraft.world.WorldServer;
import club.heiqi.qz_architect.content.vanilla.VanillaConstruction;
import club.heiqi.qz_architect.core.capture.SnapshotBudget;
import club.heiqi.qz_architect.core.construction.ScanJob;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.job.JobScheduler;
import club.heiqi.qz_architect.core.library.BlueprintLibrary;
import club.heiqi.qz_architect.storage.construction.ScanLedger;

/** 扫描与施工共享相同正式贡献者、固定变换及有界组现场端口。 */
public final class ForgeScanFactory {
    private ForgeScanFactory(){}
    public static ScanJob start(InstanceFacts fixed,WorldServer world,BlueprintLibrary library,Path resultsRoot,
        ExecutorService worker,JobScheduler scheduler,SnapshotBudget budget,Consumer<Runnable> mailbox,ScanJob.Listener listener){
        return new ScanJob(fixed,new ForgeConstructionWorld(fixed,world),
            new ScanLedger(fixed,library,resultsRoot,VanillaConstruction.registry(ForgeConstructionFactory.materials(),fixed.transform)),
            worker,scheduler,budget,mailbox,listener);
    }
}
