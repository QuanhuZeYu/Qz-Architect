package club.heiqi.qz_architect.platform.forge;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.function.Supplier;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.server.MinecraftServer;
import club.heiqi.qz_architect.core.capture.SnapshotBudget;
import club.heiqi.qz_architect.core.construction.CreativeRestoreJob;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.job.JobScheduler;
import club.heiqi.qz_architect.core.library.BlueprintLibrary;
import club.heiqi.qz_architect.core.tool.SingleplayerSession;
import club.heiqi.qz_architect.core.tool.SingleplayerSession.RestoreStatus;
import club.heiqi.qz_architect.platform.forge.construction.ForgeCreativeRestoreFactory;

/** 宿主决定创造权限与作业归属；生存材料仍由实例 MaterialContainer 与原版解释能力提供。 */
final class CreativeRestoreService {
    private final MinecraftServer server;
    private final SingleplayerSession session;
    private final Supplier<EntityPlayerMP> owner;
    private final ExecutorService worker;
    private final JobScheduler scheduler;
    private final SnapshotBudget budget;
    private final Map<UUID, CreativeRestoreJob> jobs = new LinkedHashMap<>();
    private List<RestoreStatus> snapshot = Collections.emptyList();
    private UUID active;
    private boolean dirty;

    CreativeRestoreService(MinecraftServer server, SingleplayerSession session, Supplier<EntityPlayerMP> owner,
                           ExecutorService worker, JobScheduler scheduler, SnapshotBudget budget) {
        this.server=server; this.session=session; this.owner=owner; this.worker=worker; this.scheduler=scheduler; this.budget=budget;
    }
    boolean running(UUID instance) {
        CreativeRestoreJob job=jobs.get(instance);
        return job!=null && job.state()==CreativeRestoreJob.State.RUNNING;
    }
    boolean busy(){return active!=null&&running(active);}
    private EntityPlayerMP authorize(InstanceFacts facts, boolean creative) {
        EntityPlayerMP player=owner.get();
        if(!facts.owner.equals(player.getUniqueID()))throw new IllegalArgumentException("只能操作自己的蓝图实例");
        if(player.dimension!=facts.dimension)throw new IllegalArgumentException("请回到实例所在维度操作");
        if(creative && !player.capabilities.isCreativeMode)throw new IllegalArgumentException("创造复原需要当前玩家处于创造模式");
        return player;
    }
    void restore(InstanceFacts facts, BlueprintLibrary library) {
        authorize(facts,true);
        if(active!=null && running(active))throw new IllegalArgumentException("已有创造复原正在运行，请完成或停止后再开始");
        if(!facts.contentAvailable())throw new IllegalArgumentException("实例蓝图不可用："+facts.contentProblem);
        CreativeRestoreJob job=ForgeCreativeRestoreFactory.start(facts,server.worldServerForDimension(facts.dimension),library,
            worker,scheduler,budget,changed->{
                dirty=true;
                if(changed.state()==CreativeRestoreJob.State.FAILED)
                    ServerRuntime.LOG.error("创造复原失败 instance="+facts.id,changed.failure());
            });
        // 同一世界只运行一个覆盖作业，避免重叠实例互相破坏；终态只保留各实例最近一轮。
        jobs.put(facts.id,job); active=facts.id; scheduler.add(job); dirty=true; publish();
    }
    void stop(InstanceFacts facts) {
        authorize(facts,false);
        CreativeRestoreJob job=jobs.get(facts.id);
        if(job==null || job.state()!=CreativeRestoreJob.State.RUNNING)throw new IllegalArgumentException("该实例没有正在运行的创造复原");
        job.stop(); dirty=true; publish();
    }
    void removed(UUID instance) { jobs.remove(instance); dirty=true; publish(); }
    void pump() {
        if(active!=null && running(active)) {
            jobs.get(active).refreshMeasurement();
            EntityPlayerMP player;
            try { player=owner.get(); }
            catch(IllegalArgumentException absent) { jobs.get(active).stop(); if(dirty)publish(); return; }
            // 切换模式或维度后不得继续写世界，已完成部分保持现场，不声称回滚。
            InstanceFacts facts=null;
            for(InstanceFacts candidate:session.instances())if(candidate.id.equals(active)){facts=candidate;break;}
            if(facts==null || !player.capabilities.isCreativeMode || player.dimension!=facts.dimension
                || !facts.owner.equals(player.getUniqueID()))jobs.get(active).stop();
        }
        if(dirty)publish();
    }
    private void publish() {
        dirty=false;
        List<RestoreStatus> values=new ArrayList<>(jobs.size());
        for(Map.Entry<UUID,CreativeRestoreJob> entry:jobs.entrySet()) {
            CreativeRestoreJob job=entry.getValue();
            values.add(new RestoreStatus(entry.getKey(),job.state().name(),job.detail(),job.completed(),job.total()));
        }
        boolean same=values.size()==snapshot.size();
        if(same)for(int i=0;i<values.size();i++) {
            RestoreStatus a=values.get(i),b=snapshot.get(i);
            if(!a.instance.equals(b.instance)||!a.state.equals(b.state)||!a.detail.equals(b.detail)||a.completed!=b.completed||a.total!=b.total){same=false;break;}
        }
        if(!same){snapshot=Collections.unmodifiableList(values);session.publishRestores(snapshot);}
    }
    java.util.concurrent.CompletableFuture<Void> close() {
        List<java.util.concurrent.CompletableFuture<Void>> closing=new ArrayList<>();
        for(CreativeRestoreJob job:jobs.values())closing.add(job.close());
        jobs.clear(); snapshot=Collections.emptyList(); active=null;
        return java.util.concurrent.CompletableFuture.allOf(closing.toArray(new java.util.concurrent.CompletableFuture<?>[0]));
    }
}
