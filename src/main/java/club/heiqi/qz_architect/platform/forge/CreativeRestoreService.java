package club.heiqi.qz_architect.platform.forge;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.function.Supplier;

import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.server.MinecraftServer;

import club.heiqi.qz_architect.core.capture.SnapshotBudget;
import club.heiqi.qz_architect.core.construction.ConstructionStatus;
import club.heiqi.qz_architect.core.construction.CreativeRestoreJob;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.job.JobScheduler;
import club.heiqi.qz_architect.core.library.BlueprintLibrary;
import club.heiqi.qz_architect.core.tool.SingleplayerSession;
import club.heiqi.qz_architect.platform.forge.construction.ForgeCreativeRestoreFactory;

/** 宿主裁决创造权限与作业归属，并发布复原状态；生存材料由实例 MaterialContainer 与内容扩展负责。 */
final class CreativeRestoreService {

    private final MinecraftServer server;
    private final SingleplayerSession session;
    private final Supplier<EntityPlayerMP> owner;
    private final ExecutorService worker;
    private final JobScheduler scheduler;
    private final SnapshotBudget budget;
    private final Map<UUID, CreativeRestoreJob> jobs = new LinkedHashMap<>();
    private UUID active;
    private boolean closing;
    private final List<CreativeRestoreJob> closingJobs = new ArrayList<>();
    private java.util.concurrent.CompletableFuture<Void> closedCompletion;
    private final Set<UUID> dirty = new LinkedHashSet<>();

    CreativeRestoreService(MinecraftServer server, SingleplayerSession session, Supplier<EntityPlayerMP> owner,
        ExecutorService worker, JobScheduler scheduler, SnapshotBudget budget) {
        this.server = server;
        this.session = session;
        this.owner = owner;
        this.worker = worker;
        this.scheduler = scheduler;
        this.budget = budget;
    }

    boolean busy(UUID instance) {
        CreativeRestoreJob job = jobs.get(instance);
        return job != null && job.state()
            .busy();
    }

    boolean busy() {
        return active != null && busy(active);
    }

    private EntityPlayerMP authorize(InstanceFacts facts, boolean creative) {
        EntityPlayerMP player = owner.get();
        if (!facts.owner.equals(player.getUniqueID())) throw new IllegalArgumentException("只能操作自己的蓝图实例");
        if (player.dimension != facts.dimension) throw new IllegalArgumentException("请回到实例所在维度操作");
        if (creative && !player.capabilities.isCreativeMode) throw new IllegalArgumentException("创造复原需要当前玩家处于创造模式");
        return player;
    }

    void restore(InstanceFacts facts, BlueprintLibrary library) {
        authorize(facts, true);
        if (active != null && busy(active)) throw new IllegalArgumentException("已有创造复原正在运行，请完成或停止后再开始");
        if (!facts.contentAvailable()) throw new IllegalArgumentException("实例蓝图不可用：" + facts.contentProblem);
        CreativeRestoreJob job = ForgeCreativeRestoreFactory.start(
            facts,
            server.worldServerForDimension(facts.dimension),
            library,
            worker,
            scheduler,
            budget,
            changed -> {
                if (closing) return;
                dirty.add(changed.instance);
                if (changed.settled()) reportResult(facts.id, changed);
            });
        // 同一世界串行运行覆盖作业，保护重叠实例；各实例保留最近一轮终态。
        jobs.put(facts.id, job);
        active = facts.id;
        scheduler.add(job);
        dirty.add(facts.id);
        publish();
    }

    void stop(InstanceFacts facts) {
        authorize(facts, false);
        CreativeRestoreJob job = jobs.get(facts.id);
        if (job == null || !job.state()
            .canStop()) throw new IllegalArgumentException("该实例没有正在运行的创造复原");
        job.stop();
        dirty.add(facts.id);
        publish();
    }

    void removed(UUID instance) {
        jobs.remove(instance);
        dirty.remove(instance);
        session.removeConstruction(instance, ConstructionStatus.Mode.CREATIVE);
        if (instance.equals(active)) active = null;
    }

    void pump() {
        if (active != null && busy(active)) {
            jobs.get(active)
                .refreshMeasurement();
            EntityPlayerMP player;
            try {
                player = owner.get();
            } catch (IllegalArgumentException absent) {
                jobs.get(active)
                    .stop();
                if (!dirty.isEmpty()) publish();
                return;
            }
            // 权限、模式或维度变化时停止作业，已完成部分保留在现场。
            InstanceFacts facts = session.instances()
                .find(active);
            if (facts == null || !player.capabilities.isCreativeMode
                || player.dimension != facts.dimension
                || !facts.owner.equals(player.getUniqueID()))
                jobs.get(active)
                    .stop();
        }
        if (!dirty.isEmpty()) publish();
    }

    private void publish() {
        // 只发布发生变化的作业；新一轮可在宿主回读之前开始，旧实例的终态仍须发布。
        for (UUID id : dirty) {
            CreativeRestoreJob job = jobs.get(id);
            if (job != null) session.publishConstruction(job.status());
        }
        dirty.clear();
    }

    private static void reportResult(UUID instance, CreativeRestoreJob job) {
        ServerRuntime.LOG.info(
            "[construction-result] instance=" + instance
                + " mode=CREATIVE state="
                + job.state()
                + " completed="
                + job.completed()
                + " total="
                + job.total()
                + " errors="
                + job.status().statistics.errors);
        if (job.failure() != null) ServerRuntime.LOG.error("创造复原失败 instance=" + instance, job.failure());
    }

    java.util.concurrent.CompletableFuture<Void> close() {
        return close(false);
    }

    java.util.concurrent.CompletableFuture<Void> shutdown() {
        return close(true);
    }

    boolean closeHost(long deadline) {
        java.util.Iterator<CreativeRestoreJob> iterator = closingJobs.iterator();
        while (iterator.hasNext()) {
            CreativeRestoreJob job = iterator.next();
            if (!job.closeHost(deadline)) return false;
            iterator.remove();
            if (System.nanoTime() >= deadline) return closingJobs.isEmpty();
        }
        return true;
    }

    private java.util.concurrent.CompletableFuture<Void> close(boolean finalShutdown) {
        if (closing) {
            if (finalShutdown) {
                for (CreativeRestoreJob job : closingJobs) job.shutdown();
                closingJobs.clear();
            }
            return closedCompletion;
        }
        closing = true;
        List<java.util.concurrent.CompletableFuture<Void>> futures = new ArrayList<>();
        for (Map.Entry<UUID, CreativeRestoreJob> entry : jobs.entrySet()) {
            CreativeRestoreJob job = entry.getValue();
            boolean unfinished = !job.settled();
            java.util.concurrent.CompletableFuture<Void> ended = finalShutdown ? job.shutdown() : job.close();
            if (!finalShutdown) closingJobs.add(job);
            if (unfinished) {
                UUID id = entry.getKey();
                ended.whenComplete((value, error) -> reportResult(id, job));
            }
            futures.add(ended);
        }
        jobs.clear();
        dirty.clear();
        active = null;
        closedCompletion = java.util.concurrent.CompletableFuture
            .allOf(futures.toArray(new java.util.concurrent.CompletableFuture<?>[0]));
        return closedCompletion;
    }
}
