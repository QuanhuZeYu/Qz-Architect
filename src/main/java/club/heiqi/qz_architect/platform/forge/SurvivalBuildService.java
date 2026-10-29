package club.heiqi.qz_architect.platform.forge;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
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

/** 服务端拥有生存作业；宿主结算世界与材料，后台解释内容并整理执行顺序。 */
final class SurvivalBuildService {
    private final MinecraftServer server;private final SingleplayerSession session;private final Supplier<EntityPlayerMP> owner;
    private final ExecutorService worker;private final JobScheduler scheduler;private final SnapshotBudget budget;
    private final InstanceMaterialData data;
    private final Map<UUID,BuildJob> jobs=new LinkedHashMap<>();
    private List<RestoreStatus> snapshot=Collections.emptyList();private UUID active;private boolean dirty;
    SurvivalBuildService(MinecraftServer server,SingleplayerSession session,Supplier<EntityPlayerMP> owner,ExecutorService worker,
        JobScheduler scheduler,SnapshotBudget budget,InstanceMaterialData data){
        this.server=server;this.session=session;this.owner=owner;this.worker=worker;this.scheduler=scheduler;
        this.budget=budget;this.data=data;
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
            data.container(facts.id),new RoundProgress(UUID.randomUUID()),worker,scheduler,budget,
            new BuildJob.Listener(){
                private boolean reported;
                @Override public void changed(BuildJob changed){
                    dirty=true;data.markDirty();
                    if(changed.settled()&&!reported){
                        reported=true;reportResult(facts.id,changed);
                    }
                }
                @Override public void problem(BuildJob changed,BuildJob.Work item,Throwable error){
                    ServerRuntime.LOG.error("[construction-problem] instance="+facts.id+" target="+item.target.x+","+item.target.y+","+item.target.z+" contract="+item.content.contract,error);
                }
            });
        jobs.put(facts.id,job);active=facts.id;job.build();scheduler.add(job);dirty=true;publish();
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
        job.stop();dirty=true;publish();
    }
    void removed(UUID id){jobs.remove(id);dirty=true;publish();}
    void pump(){
        if(busy()){
            BuildJob job=jobs.get(active);job.refreshMeasurement();InstanceFacts facts=null;
            for(InstanceFacts value:session.instances())if(value.id.equals(active)){facts=value;break;}
            try{if(facts==null)job.stop();else authorize(facts);}
            catch(IllegalArgumentException absent){job.stop();}
        }
        if(dirty)publish();
    }
    private void publish(){
        dirty=false;List<RestoreStatus> values=new ArrayList<>();
        for(Map.Entry<UUID,BuildJob> entry:jobs.entrySet()){
            BuildJob job=entry.getValue();RoundProgress.Snapshot progress=job.progress.snapshot();
            String reason=job.reason();if(job.failure()!=null)reason+="；作业错误："+job.failure().getMessage();
            if(reason==null)reason="";
            values.add(new RestoreStatus(entry.getKey(),job.state().name(),reason,job.processed(),progress.rows));
        }
        boolean same=values.size()==snapshot.size();
        if(same)for(int i=0;i<values.size();i++){
            RestoreStatus a=values.get(i),b=snapshot.get(i);
            if(!a.instance.equals(b.instance)||!a.state.equals(b.state)||!a.detail.equals(b.detail)||a.completed!=b.completed||a.total!=b.total){same=false;break;}
        }
        if(!same){snapshot=Collections.unmodifiableList(values);session.publishBuilds(snapshot);}
    }
    private static void reportResult(UUID instance,BuildJob job){
        ServerRuntime.LOG.info("[construction-result] instance="+instance+" round="+job.progress.snapshot().round+" "+job.resultSummary());
        if(job.failure()!=null)ServerRuntime.LOG.error("生存建造失败 instance="+instance,job.failure());
    }
    CompletableFuture<Void> close(){
        List<CompletableFuture<Void>> closing=new ArrayList<>();
        for(Map.Entry<UUID,BuildJob> entry:jobs.entrySet()){
            BuildJob job=entry.getValue();boolean unfinished=!job.settled();CompletableFuture<Void> ended=job.shutdown();
            // 退出后的后台排尾只发布日志，UI 与世界数据仍由宿主关闭流程维护。
            if(unfinished){UUID id=entry.getKey();ended.whenComplete((value,error)->reportResult(id,job));}
            closing.add(ended);
        }
        data.markDirty();jobs.clear();active=null;snapshot=Collections.emptyList();
        return CompletableFuture.allOf(closing.toArray(new CompletableFuture<?>[0]));
    }
}
