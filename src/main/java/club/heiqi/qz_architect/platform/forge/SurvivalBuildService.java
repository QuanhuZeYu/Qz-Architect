package club.heiqi.qz_architect.platform.forge;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.function.Supplier;

import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.server.MinecraftServer;

import club.heiqi.qz_architect.core.capture.SnapshotBudget;
import club.heiqi.qz_architect.core.construction.BuildJob;
import club.heiqi.qz_architect.core.construction.ConstructionStatus;
import club.heiqi.qz_architect.core.construction.RoundProgress;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.job.JobScheduler;
import club.heiqi.qz_architect.core.library.BlueprintLibrary;
import club.heiqi.qz_architect.core.tool.SingleplayerSession;
import club.heiqi.qz_architect.platform.forge.construction.ForgeConstructionFactory;

/** 服务端拥有生存作业；宿主结算世界与材料，后台解释内容并整理执行顺序。 */
final class SurvivalBuildService {

    private final MinecraftServer server;
    private final SingleplayerSession session;
    private final Supplier<EntityPlayerMP> owner;
    private final ExecutorService worker;
    private final JobScheduler scheduler;
    private final SnapshotBudget budget;
    private final InstanceMaterialData data;
    private final java.nio.file.Path progressRoot;
    private final Map<UUID, BuildJob> jobs = new LinkedHashMap<>();
    private UUID active;
    private final Set<UUID> dirty = new LinkedHashSet<>();

    SurvivalBuildService(MinecraftServer server, SingleplayerSession session, Supplier<EntityPlayerMP> owner,
        ExecutorService worker, JobScheduler scheduler, SnapshotBudget budget, InstanceMaterialData data,
        java.nio.file.Path progressRoot) {
        this.server = server;
        this.session = session;
        this.owner = owner;
        this.worker = worker;
        this.scheduler = scheduler;
        this.budget = budget;
        this.data = data;
        this.progressRoot = progressRoot;
    }

    boolean busy(UUID id) {
        BuildJob job = jobs.get(id);
        return job != null && job.state()
            .busy();
    }

    boolean busy() {
        return active != null && busy(active);
    }

    void start(InstanceFacts facts, BlueprintLibrary library) {
        EntityPlayerMP player = authorize(facts);
        net.minecraft.world.WorldServer world = server.worldServerForDimension(facts.dimension);
        if (busy()) throw new IllegalArgumentException("已有生存建造正在运行或收尾");
        if (!facts.contentAvailable()) throw new IllegalArgumentException("实例蓝图不可用：" + facts.contentProblem);
        BuildJob job = ForgeConstructionFactory.start(
            facts,
            world,
            library,
            progressRoot,
            data.container(facts.id),
            new RoundProgress(UUID.randomUUID(), false),
            worker,
            scheduler,
            budget,
            playerContext(facts, world, player),
            new BuildJob.Listener() {

                private boolean reported;
                private long completed;

                @Override
                public void changed(BuildJob changed) {
                    dirty.add(facts.id);
                    data.markDirty();
                    long confirmed = changed.progress.snapshot().completed;
                    if (facts.construction.tracking == club.heiqi.qz_architect.core.construction.ConstructionConfig.Tracking.STATIC
                        && confirmed != completed) {
                        completed = confirmed;
                        changed.checkpoint();
                    }
                    if (changed.settled() && !reported) {
                        reported = true;
                        reportResult(facts.id, changed);
                    }
                }

                @Override
                public void problem(BuildJob changed, BuildJob.Work item, Throwable error) {
                    ServerRuntime.LOG.error(
                        "[construction-problem] instance=" + facts.id
                            + " target="
                            + item.target.x
                            + ","
                            + item.target.y
                            + ","
                            + item.target.z
                            + " contract="
                            + item.content.contract,
                        error);
                }
            });
        jobs.put(facts.id, job);
        active = facts.id;
        job.build();
        scheduler.add(job);
        dirty.add(facts.id);
        publish();
    }

    private EntityPlayerMP authorize(InstanceFacts facts) {
        EntityPlayerMP player = owner.get();
        if (!owns(facts, player)) throw new IllegalArgumentException("请由实例所有者在同一维度操作");
        if (player.capabilities.isCreativeMode) throw new IllegalArgumentException("生存建造需要当前玩家处于生存模式");
        return player;
    }

    private static boolean owns(InstanceFacts facts, EntityPlayerMP player) {
        return player != null && player.getUniqueID().equals(facts.owner) && player.dimension == facts.dimension;
    }

    private club.heiqi.qz_architect.platform.forge.construction.ForgeConstructionWorld.PlayerContext playerContext(InstanceFacts facts,
        net.minecraft.world.WorldServer world, EntityPlayerMP player) {
        // profile与授权活性属于同一施工人；Join等同步回调后即时重核，不等下一轮pump才停写。
        return new club.heiqi.qz_architect.platform.forge.construction.ForgeConstructionWorld.PlayerContext(
            player.getGameProfile(),
            () -> owner.get() == player && owns(facts, player) && player.worldObj == world && !player.capabilities.isCreativeMode);
    }

    void stop(InstanceFacts facts) {
        EntityPlayerMP player = owner.get();
        if (!player.getUniqueID()
            .equals(facts.owner) || player.dimension != facts.dimension)
            throw new IllegalArgumentException("请由实例所有者在同一维度操作");
        BuildJob job = jobs.get(facts.id);
        if (job == null || !job.state()
            .canStop()) throw new IllegalArgumentException("实例没有运行中的生存建造");
        job.stop();
        dirty.add(facts.id);
        publish();
    }

    void removed(UUID id) {
        jobs.remove(id);
        dirty.remove(id);
        session.removeConstruction(id, ConstructionStatus.Mode.SURVIVAL);
        if (id.equals(active)) active = null;
    }

    void pump() {
        if (busy()) {
            BuildJob job = jobs.get(active);
            job.refreshMeasurement();
            InstanceFacts facts = session.instances()
                .find(active);
            try {
                if (facts == null) job.stop();
                else authorize(facts);
            } catch (IllegalArgumentException absent) {
                job.stop();
            }
        }
        if (!dirty.isEmpty()) publish();
    }

    private void publish() {
        for (UUID id : dirty) {
            BuildJob job = jobs.get(id);
            if (job != null) session.publishConstruction(job.status());
        }
        dirty.clear();
    }

    private static void reportResult(UUID instance, BuildJob job) {
        ServerRuntime.LOG.info(
            "[construction-result] instance=" + instance
                + " round="
                + job.progress.snapshot().round
                + " "
                + job.resultSummary());
        for (club.heiqi.qz_architect.core.construction.ConstructionIssue issue : job.blockedIssues())
            ServerRuntime.LOG.info(
                "[construction-blocked] instance=" + instance
                    + " round="
                    + job.progress.snapshot().round
                    + " status="
                    + issue.status
                    + " identity="
                    + issue.identity
                    + " count="
                    + issue.count
                    + " first="
                    + issue.x
                    + ","
                    + issue.y
                    + ","
                    + issue.z
                    + " reason="
                    + issue.reason);
        if (job.otherBlocked() > 0)
            ServerRuntime.LOG.info("[construction-blocked] instance=" + instance + " other=" + job.otherBlocked());
        if (job.failure() != null) ServerRuntime.LOG.error("生存建造失败 instance=" + instance, job.failure());
    }

    void checkpoint(net.minecraft.world.WorldServer world) {
        for (BuildJob job : jobs.values()) if (!job.settled() && job.facts.dimension == world.provider.dimensionId
            && job.facts.construction.tracking == club.heiqi.qz_architect.core.construction.ConstructionConfig.Tracking.STATIC)
            job.checkpoint();
    }

    CompletableFuture<Void> close() {
        List<CompletableFuture<Void>> closing = new ArrayList<>();
        for (Map.Entry<UUID, BuildJob> entry : jobs.entrySet()) {
            BuildJob job = entry.getValue();
            boolean unfinished = !job.settled();
            CompletableFuture<Void> ended = job.shutdown();
            // 退出后的后台排尾只发布日志，UI 与世界数据仍由宿主关闭流程维护。
            if (unfinished) {
                UUID id = entry.getKey();
                ended.whenComplete((value, error) -> reportResult(id, job));
            }
            closing.add(ended);
        }
        data.markDirty();
        jobs.clear();
        dirty.clear();
        active = null;
        return CompletableFuture.allOf(closing.toArray(new CompletableFuture<?>[0]));
    }
}
