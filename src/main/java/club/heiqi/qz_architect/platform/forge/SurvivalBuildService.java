package club.heiqi.qz_architect.platform.forge;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;
import java.util.function.Supplier;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.server.MinecraftServer;
import club.heiqi.qz_architect.core.capture.SnapshotBudget;
import club.heiqi.qz_architect.core.construction.BuildJob;
import club.heiqi.qz_architect.core.construction.RoundProgress;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.job.JobScheduler;
import club.heiqi.qz_architect.core.library.BlueprintLibrary;
import club.heiqi.qz_architect.core.tool.SingleplayerSession;
import club.heiqi.qz_architect.core.tool.SingleplayerSession.RestoreStatus;
import club.heiqi.qz_architect.platform.forge.construction.ForgeConstructionFactory;

/** 服务端生存作业拥有者；世界与材料在宿主结算，后台仅解释正式内容并整理顺序。 */
final class SurvivalBuildService {
    private final MinecraftServer server;private final SingleplayerSession session;private final Supplier<EntityPlayerMP> owner;
    private final ExecutorService worker;private final JobScheduler scheduler;private final SnapshotBudget budget;
    private final Consumer<Runnable> mailbox;private final InstanceMaterialData data;private final Path root;
    private final Map<UUID,BuildJob> jobs=new LinkedHashMap<>();
    private List<RestoreStatus> snapshot=Collections.emptyList();private UUID active;private boolean dirty;
    SurvivalBuildService(MinecraftServer server,SingleplayerSession session,Supplier<EntityPlayerMP> owner,ExecutorService worker,
        JobScheduler scheduler,SnapshotBudget budget,Consumer<Runnable> mailbox,InstanceMaterialData data,Path root){
        this.server=server;this.session=session;this.owner=owner;this.worker=worker;this.scheduler=scheduler;
        this.budget=budget;this.mailbox=mailbox;this.data=data;this.root=root;
    }
    boolean running(UUID id){BuildJob job=jobs.get(id);return job!=null&&!job.settled();}
    boolean busy(){return active!=null&&running(active);}
    void start(InstanceFacts facts,BlueprintLibrary library){
        authorize(facts);
        if(busy())throw new IllegalArgumentException("已有生存建造正在运行或收尾");
        if(!facts.contentAvailable())throw new IllegalArgumentException("实例蓝图不可用："+facts.contentProblem);
        InstanceFacts survival=new InstanceFacts(facts.id,facts.owner,facts.content,facts.dimension,facts.sizeX,facts.sizeY,facts.sizeZ,
            facts.revision,InstanceFacts.Type.SURVIVAL,facts.phase,facts.scan,facts.transform,facts.display,facts.opacity,facts.contentProblem,
            facts.construction,false,false,false,null,0,0,0,"");
        BuildJob job=ForgeConstructionFactory.start(survival,server.worldServerForDimension(facts.dimension),library,
            root.resolve(UUID.randomUUID().toString()),data.container(facts.id),new RoundProgress(UUID.randomUUID()),null,worker,scheduler,budget,mailbox,
            changed->{dirty=true;data.markDirty();if(changed.state()==BuildJob.State.FAILED)ServerRuntime.LOG.error("生存建造失败 instance="+facts.id,changed.failure());});
        jobs.put(facts.id,job);active=facts.id;job.build(true,false);scheduler.add(job);dirty=true;publish();
    }
    private void authorize(InstanceFacts facts){
        EntityPlayerMP player=owner.get();
        if(!player.getUniqueID().equals(facts.owner)||player.dimension!=facts.dimension)throw new IllegalArgumentException("请由实例所有者在同一维度操作");
        if(player.capabilities.isCreativeMode)throw new IllegalArgumentException("生存建造需要当前玩家处于生存模式");
    }
    void stop(InstanceFacts facts){
        EntityPlayerMP player=owner.get();
        if(!player.getUniqueID().equals(facts.owner)||player.dimension!=facts.dimension)throw new IllegalArgumentException("请由实例所有者在同一维度操作");
        BuildJob job=jobs.get(facts.id);if(job==null||!running(facts.id))throw new IllegalArgumentException("实例没有运行中的生存建造");
        job.stop(false);dirty=true;publish();
    }
    void removed(UUID id){jobs.remove(id);dirty=true;publish();}
    void pump(){
        if(busy()){
            BuildJob job=jobs.get(active);InstanceFacts facts=null;
            for(InstanceFacts value:session.instances())if(value.id.equals(active)){facts=value;break;}
            try{if(facts==null)job.stop(false);else authorize(facts);}
            catch(IllegalArgumentException absent){job.stop(false);}
        }
        if(dirty)publish();
    }
    private void publish(){
        dirty=false;List<RestoreStatus> values=new ArrayList<>();
        for(Map.Entry<UUID,BuildJob> entry:jobs.entrySet()){
            BuildJob job=entry.getValue();RoundProgress.Snapshot progress=job.progress.snapshot();
            String reason=job.reason();if(job.failure()!=null)reason=job.failure().getMessage();
            if(reason==null)reason="";
            values.add(new RestoreStatus(entry.getKey(),job.state().name(),reason,progress.completed,progress.rows));
        }
        boolean same=values.size()==snapshot.size();
        if(same)for(int i=0;i<values.size();i++){
            RestoreStatus a=values.get(i),b=snapshot.get(i);
            if(!a.instance.equals(b.instance)||!a.state.equals(b.state)||!a.detail.equals(b.detail)||a.completed!=b.completed||a.total!=b.total){same=false;break;}
        }
        if(!same){snapshot=Collections.unmodifiableList(values);session.publishBuilds(snapshot);}
    }
    CompletableFuture<Void> close(){
        List<CompletableFuture<Void>> closing=new ArrayList<>();
        for(BuildJob job:jobs.values())closing.add(job.shutdown());
        data.markDirty();jobs.clear();active=null;snapshot=Collections.emptyList();
        return CompletableFuture.allOf(closing.toArray(new CompletableFuture<?>[0]));
    }
}
