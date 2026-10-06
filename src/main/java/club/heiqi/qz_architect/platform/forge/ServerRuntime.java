package club.heiqi.qz_architect.platform.forge;

import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Files;
import java.nio.file.DirectoryStream;
import java.util.UUID;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import net.minecraft.world.WorldServer;
import cpw.mods.fml.common.FMLCommonHandler;
import club.heiqi.qz_architect.core.capture.CaptureRequest;
import club.heiqi.qz_architect.core.capture.CaptureJob;
import club.heiqi.qz_architect.core.job.JobScheduler;
import club.heiqi.qz_architect.core.library.BlueprintLibrary;
import club.heiqi.qz_architect.platform.forge.content.VanillaCaptureAdapter;
import club.heiqi.qz_architect.storage.binary.BodyWriter;

/** 服务端装配只依赖公共与平台类；开发入口关闭时不会触及客户端。 */
public final class ServerRuntime {
    public static final Logger LOG = LogManager.getLogger("QzArchitect");
    // 同进程重启时旧 Runtime 的后台可能仍在收尾；构造新 Runtime 不删除它使用的根。
    private static final Map<Path, ExecutorService> ACTIVE_TEMP_ROOTS = new LinkedHashMap<>();
    private volatile boolean closed;
    private final java.util.concurrent.ArrayBlockingQueue<Runnable> networkMessages = new java.util.concurrent.ArrayBlockingQueue<>(128);
    private club.heiqi.qz_architect.platform.forge.network.InstanceNetwork instanceNetwork;
    private volatile club.heiqi.qz_architect.platform.forge.network.ContentService contentService;
    private club.heiqi.qz_architect.platform.forge.network.ContentNetwork contentNetwork;
    private final Path contentResumes, scanResults;
    private club.heiqi.qz_architect.platform.forge.network.ToolNetwork toolNetwork;
    private club.heiqi.qz_architect.platform.forge.network.ToolService toolService;
    private final Map<UUID,club.heiqi.qz_architect.core.construction.ScanJob> scans=new LinkedHashMap<>();
    private final ExecutorService executor = new java.util.concurrent.ThreadPoolExecutor(1, 1, 0,
        java.util.concurrent.TimeUnit.MILLISECONDS, new java.util.concurrent.LinkedBlockingQueue<>(), runnable -> {
            Thread thread = new Thread(runnable, "qz-architect-content"); thread.setDaemon(false); return thread;
        }) {
        @Override protected void afterExecute(Runnable task, Throwable failure) {
            super.afterExecute(task, failure);
            club.heiqi.qz_architect.platform.forge.network.ContentService current = contentService;
            if (current != null) current.finishCloseOnWorker();
        }
    };
    private final JobScheduler scheduler = new JobScheduler();
    private final club.heiqi.qz_architect.core.capture.SnapshotBudget snapshotBudget =
        new club.heiqi.qz_architect.core.capture.SnapshotBudget(scheduler, 8L * 1024 * 1024);
    private volatile int backgroundDelayMillis;
    private final java.util.concurrent.ConcurrentLinkedQueue<Runnable> messages = new java.util.concurrent.ConcurrentLinkedQueue<>();
    private final ForgeJobDriver driver = new ForgeJobDriver(scheduler, () -> {
        Runnable result; while ((result = messages.poll()) != null) result.run();
        for (int n = 0; n < 32 && !closed && (result = networkMessages.poll()) != null; n++) {
            try { result.run(); } catch (RuntimeException e) { LOG.error("实例网络请求执行失败", e); }
        }
        if (!closed && contentService != null) contentService.pump();
        if (!closed && contentNetwork != null) contentNetwork.pump();
        if (!closed && toolNetwork != null) toolNetwork.pump();
    });
    private final Map<UUID, CaptureJob> jobs = new LinkedHashMap<>();
    private final Path temporary;
    private final BlueprintLibrary library;
    private final club.heiqi.qz_architect.platform.forge.instance.ForgeInstanceService instances;
    private final VanillaCaptureAdapter adapter = new VanillaCaptureAdapter();
    public ServerRuntime(Path root) throws IOException {
        club.heiqi.qz_architect.platform.forge.content.GregTechCaptureAdapter.register(adapter.registry());
        library = new BlueprintLibrary(root.resolve("cards"));
        contentResumes = root.resolve("content-resumes");
        scanResults = root.resolve("scan-results");
        Path parent = root.resolve("capture-temp").toAbsolutePath().normalize();
        synchronized (ACTIVE_TEMP_ROOTS) {
            Files.createDirectories(parent);
            try (DirectoryStream<Path> children = Files.newDirectoryStream(parent)) {
                for (Path child : children) {
                    ExecutorService owner = ACTIVE_TEMP_ROOTS.get(child);
                    if (owner != null && !owner.isTerminated()) continue;
                    if (Files.isDirectory(child)) CaptureJob.deleteTemporary(child); else Files.delete(child);
                    ACTIVE_TEMP_ROOTS.remove(child);
                }
            }
            temporary = parent.resolve(UUID.randomUUID().toString()); Files.createDirectory(temporary);
            ACTIVE_TEMP_ROOTS.put(temporary, executor);
        }
        instances = new club.heiqi.qz_architect.platform.forge.instance.ForgeInstanceService(root, library, executor, messages::add);
        instances.onScanStarted(this::startScan);
        instances.onScanStopped(id -> {
            club.heiqi.qz_architect.core.construction.ScanJob job=scans.get(id);
            if(job!=null)job.stop();
        });
        instances.onInstanceRemoved(id -> {
            club.heiqi.qz_architect.core.construction.ScanJob job=scans.remove(id);
            if(job!=null)job.stop();
        });
        try {
            FMLCommonHandler.instance().bus().register(driver);
            FMLCommonHandler.instance().bus().register(this);
            net.minecraftforge.common.MinecraftForge.EVENT_BUS.register(this);
        }
        catch (RuntimeException e) {
            instances.close();
            FMLCommonHandler.instance().bus().unregister(driver);
            FMLCommonHandler.instance().bus().unregister(this);
            net.minecraftforge.common.MinecraftForge.EVENT_BUS.unregister(this);
            executor.shutdown();
            synchronized (ACTIVE_TEMP_ROOTS) { ACTIVE_TEMP_ROOTS.remove(temporary); }
            try { CaptureJob.deleteTemporary(temporary); } catch (IOException cleanup) { e.addSuppressed(cleanup); }
            throw e;
        }
    }
    private void startScan(club.heiqi.qz_architect.core.instance.InstanceFacts facts) {
        if(closed)throw new IllegalStateException("运行时已关闭");
        if(scans.containsKey(facts.id))throw new IllegalStateException("旧扫描尚未收尾");
        WorldServer world=net.minecraft.server.MinecraftServer.getServer().worldServerForDimension(facts.dimension);
        club.heiqi.qz_architect.core.construction.ScanJob job=
            club.heiqi.qz_architect.platform.forge.construction.ForgeScanFactory.start(
                facts,world,library,scanResults,executor,scheduler,snapshotBudget,messages::add, changed -> {
                    if(closed||scans.get(facts.id)!=changed)return;
                    if(changed.state()==club.heiqi.qz_architect.core.construction.ScanJob.State.RUNNING)return;
                    club.heiqi.qz_architect.core.instance.InstanceDirectory.Detail current=instances.detail(facts.id);
                    if(current==null){scans.remove(facts.id);return;}
                    // 后台已完成但宿主尚未消费终态时仍可先收到停止；不能让 STOPPING 永久等待已退出的作业。
                    boolean stopping=current.facts.scan==club.heiqi.qz_architect.core.instance.InstanceFacts.Scan.STOPPING;
                    scans.remove(facts.id);
                    club.heiqi.qz_architect.core.instance.InstanceFacts.Scan state=
                        changed.state()==club.heiqi.qz_architect.core.construction.ScanJob.State.COMPLETE
                        ?(stopping?club.heiqi.qz_architect.core.instance.InstanceFacts.Scan.STOPPED
                            :club.heiqi.qz_architect.core.instance.InstanceFacts.Scan.COMPLETE)
                        :changed.state()==club.heiqi.qz_architect.core.construction.ScanJob.State.STOPPED
                        ?club.heiqi.qz_architect.core.instance.InstanceFacts.Scan.STOPPED
                        :club.heiqi.qz_architect.core.instance.InstanceFacts.Scan.FAILED;
                    instances.scanState(facts.id,state);
                    if(state==club.heiqi.qz_architect.core.instance.InstanceFacts.Scan.COMPLETE){
                        instances.completedScan(facts.id,changed.artifact());
                        LOG.info("实例 {} 扫描完成：分类 {}，结果 {}",facts.id,java.util.Arrays.toString(changed.counts()),changed.artifact());
                    }else if(changed.failure()!=null)LOG.error("实例 "+facts.id+" 扫描失败",changed.failure());
                });
        scans.put(facts.id,job);
        try{scheduler.add(job);}catch(RuntimeException e){scans.remove(facts.id);job.stop();throw e;}
    }
    public void inspect(Path file, String[] args, net.minecraft.command.ICommandSender sender) {
        String[] fixedArgs = args.clone();
        executor.submit(() -> {
            String result;
            try { result = club.heiqi.qz_architect.platform.forge.dev.CardInspectCommand.inspect(file, fixedArgs); }
            catch (IOException | RuntimeException e) { LOG.error("卡片检查失败：" + file, e); result = "卡片检查失败：" + e.getMessage(); }
            final String message = result;
            LOG.info("卡片检查：{}", message);
            messages.add(() -> sender.addChatMessage(new net.minecraft.util.ChatComponentText(message)));
        });
    }
    public void configureCapture(long bytes, int delayMillis) {
        if (delayMillis < 0 || delayMillis > 5000) throw new IllegalArgumentException("后台延迟范围为0..5000ms");
        snapshotBudget.setLimit(bytes); backgroundDelayMillis = delayMillis;
    }
    public String captureConfiguration() {
        return "快照额度bytes=" + snapshotBudget.limit() + "，共享预留bytes=" + snapshotBudget.used()
            + "，共享预留峰值bytes=" + snapshotBudget.peak() + "，后台延迟ms=" + backgroundDelayMillis;
    }
    /** 满载请求不重放；客户端通过显式查询确定当前事实。 */
    public void postNetwork(Runnable request) { if (!closed) networkMessages.offer(request); }
    public club.heiqi.qz_architect.platform.forge.network.ContentService contents() { return contentService; }
    public void attachContentNetwork(club.heiqi.qz_architect.platform.forge.network.ContentNetwork network) {
        contentNetwork = network;
        contentService = new club.heiqi.qz_architect.platform.forge.network.ContentService(
            library, contentResumes, executor, messages::add, network::send);
    }
    public void attachNetwork(club.heiqi.qz_architect.platform.forge.network.InstanceNetwork network) {
        instanceNetwork = network; instances.onChanged(network::changed);
    }
    public club.heiqi.qz_architect.platform.forge.network.ToolService tools() { return toolService; }
    public void attachToolNetwork(club.heiqi.qz_architect.platform.forge.network.ToolNetwork network) {
        toolNetwork=network;toolService=new club.heiqi.qz_architect.platform.forge.network.ToolService(this,library.file(new UUID(0,0)).getParent(),executor,messages::add);
    }
    /** 宿主只读活动作业快照，不保存完成历史、不允许页面操作作业。 */
    public java.util.List<CaptureJob> activeCaptures() {
        java.util.List<CaptureJob> result=new java.util.ArrayList<>();for(CaptureJob job:jobs.values())if(!job.terminal())result.add(job);return result;
    }
    public BlueprintLibrary library() { return library; }
    public club.heiqi.qz_architect.platform.forge.instance.ForgeInstanceService instances() { return instances; }
    @cpw.mods.fml.common.eventhandler.SubscribeEvent
    public void disconnected(cpw.mods.fml.common.gameevent.PlayerEvent.PlayerLoggedOutEvent event) {
        if (!closed && event.player instanceof net.minecraft.entity.player.EntityPlayerMP)
            instances.playerDisconnected((net.minecraft.entity.player.EntityPlayerMP) event.player);
        if (!closed && instanceNetwork != null && event.player instanceof net.minecraft.entity.player.EntityPlayerMP)
            instanceNetwork.disconnected((net.minecraft.entity.player.EntityPlayerMP) event.player);
        if (!closed && contentNetwork != null && event.player instanceof net.minecraft.entity.player.EntityPlayerMP)
            contentNetwork.disconnected((net.minecraft.entity.player.EntityPlayerMP) event.player);
        if (!closed && toolNetwork != null && event.player instanceof net.minecraft.entity.player.EntityPlayerMP)
            toolNetwork.disconnected((net.minecraft.entity.player.EntityPlayerMP) event.player);
    }
    @cpw.mods.fml.common.eventhandler.SubscribeEvent
    public void saving(net.minecraftforge.event.world.WorldEvent.Save event) {
        if (!closed && event.world instanceof WorldServer && event.world.provider.dimensionId == 0 && instances.ready()) instances.save();
    }
    public CaptureJob job(UUID id) { return jobs.get(id); }
    public CaptureJob capture(WorldServer world, CaptureRequest request) throws IOException {
        if (closed) throw new IOException("服务端运行已关闭");
        // 各作业共享一个后台线程与字节额度；没有每玩家或全服务端单活跃捕获限制。
        jobs.entrySet().removeIf(entry -> entry.getValue().terminal());
        Path directory = temporary.resolve(request.id.toString()); Files.createDirectory(directory);
        CaptureJob job = new CaptureJob(request, new ForgeCaptureSource(world, request), (batch, assembler) -> {
                // 仅 dev 命令可调：在真正共享后台上延迟，额度仍被持有，便于人工观察积压。
                int delay = backgroundDelayMillis;
                if (delay != 0) try { Thread.sleep(delay); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IOException("后台开发延迟被中断", e); }
                adapter.accept(batch, assembler);
            },
            () -> new BodyWriter(directory, request.sizeX(), request.sizeY(), request.sizeZ()),
            library, directory, executor, scheduler, snapshotBudget, (changed, failure) -> {
                if (failure == null) LOG.info("捕获 {} 阶段={} 批次={} 本体={}", changed.request.id, changed.state(), changed.batches(), changed.identity());
                else if (changed.identity() != null) LOG.warn("捕获 " + changed.request.id + " 已发布，临时清理失败", failure);
                else LOG.error("捕获 " + changed.request.id + " 失败", failure);
            });
        jobs.put(request.id, job); scheduler.add(job);
        LOG.info("捕获 {} 已接管 世界={} 范围=({},{},{})..({},{},{})", request.id, request.world,
            request.minX, request.minY, request.minZ, request.maxX, request.maxY, request.maxZ);
        return job;
    }
    public void close() {
        if (closed) return; closed = true;
        try {
            networkMessages.clear();
            if (toolNetwork != null) toolNetwork.serverStopped();
            if (toolService != null) toolService.close();
            if (instanceNetwork != null) instanceNetwork.serverStopped();
            if (contentNetwork != null) contentNetwork.serverStopped();
            if (contentService != null) contentService.close();
            for(club.heiqi.qz_architect.core.construction.ScanJob job:scans.values())job.stop();
            scans.clear();instances.close();
            FMLCommonHandler.instance().bus().unregister(this);
            net.minecraftforge.common.MinecraftForge.EVENT_BUS.unregister(this);
            try { FMLCommonHandler.instance().bus().unregister(driver); }
            catch (RuntimeException e) { LOG.error("停机注销作业驱动失败", e); }
            for (CaptureJob job : jobs.values()) {
                try { job.stop(); } catch (IOException | RuntimeException e) { LOG.error("停机清理捕获 " + job.request.id + " 失败", e); }
            }
            // 单线程尾任务排在全部 stop 后；只有旧会话均关闭才删除本 Runtime 的根。
            try { executor.execute(() -> {
                try {
                    CaptureJob.deleteTemporary(temporary);
                    synchronized (ACTIVE_TEMP_ROOTS) { ACTIVE_TEMP_ROOTS.remove(temporary); }
                } catch (IOException | RuntimeException e) { LOG.error("停机清理捕获目录失败", e); }
            }); } catch (java.util.concurrent.RejectedExecutionException e) {
                // 保留登记直到 executor 终止，下次 Runtime 构造再清残留，不能误删在途资料。
                LOG.error("停机清理目录任务被拒绝", e);
            }
        } finally { executor.shutdown(); jobs.clear(); messages.clear(); }
    }
}
