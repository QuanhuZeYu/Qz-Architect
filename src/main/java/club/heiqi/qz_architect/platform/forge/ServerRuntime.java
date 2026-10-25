package club.heiqi.qz_architect.platform.forge;

import java.io.IOException;
import club.heiqi.qz_architect.core.instance.ScanResults;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.instance.InstanceWireCodec.Request;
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
    private final Map<UUID,club.heiqi.qz_architect.core.construction.BuildJob> scans=new LinkedHashMap<>();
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
    private final java.util.Set<UUID> resultReads=new java.util.HashSet<>();
    private final Map<UUID,Long> scanStarted=new LinkedHashMap<>();
    private final Map<UUID, CaptureJob> jobs = new LinkedHashMap<>();
    private final Path temporary;
    private final BlueprintLibrary library;
    private final BlueprintLibrary singleplayerLibrary;
    private final club.heiqi.qz_architect.platform.forge.instance.ForgeInstanceService instances;
    private final VanillaCaptureAdapter adapter = new VanillaCaptureAdapter();
    /** 实例及作业数据随世界，蓝图库显式注入游戏根；远端与专用服不自动留本地副本。 */
    public ServerRuntime(Path root,Path libraryRoot,BlueprintLibrary singleplayerLibrary) throws IOException {
        club.heiqi.qz_architect.platform.forge.content.GregTechCaptureAdapter.register(adapter.registry());
        library = new BlueprintLibrary(libraryRoot);
        this.singleplayerLibrary=singleplayerLibrary;
        if(singleplayerLibrary!=null&&Files.isSameFile(singleplayerLibrary.file(new UUID(0,0)).getParent(),library.file(new UUID(0,0)).getParent()))throw new IOException("服务端与本地蓝图库必须独立");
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
        instances.materials().scheduler(scheduler::add,resultReads);
        instances.onBuildChanged(facts->{
            club.heiqi.qz_architect.core.construction.BuildJob job=scans.get(facts.id);
            if(job==null||job.settled()){if(!facts.buildOn){instances.modelBuildOff(facts.id);return;}startConstruction(facts,true);job=scans.get(facts.id);}
            if(!facts.buildOn&&job.scanComplete())job.stop(false);else job.build(facts.buildOn,facts.construction.force);
        });
        instances.onScanStopped(id->{club.heiqi.qz_architect.core.construction.BuildJob job=scans.get(id);if(job!=null)job.stop(!job.scanComplete());});
        instances.onInstanceRemoved(id->{club.heiqi.qz_architect.core.construction.BuildJob job=scans.remove(id);if(job!=null)job.stop(true);});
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
    private void startScan(club.heiqi.qz_architect.core.instance.InstanceFacts facts){startConstruction(instances.freshRound(facts),false);}
    private void startConstruction(club.heiqi.qz_architect.core.instance.InstanceFacts facts,boolean restored){
        if(closed)throw new IllegalStateException("运行时已关闭");club.heiqi.qz_architect.core.construction.BuildJob old=scans.get(facts.id);if(old!=null&&!old.settled())throw new IllegalStateException("旧实例作业尚未收尾");
        WorldServer world=net.minecraft.server.MinecraftServer.getServer().worldServerForDimension(facts.dimension);
        club.heiqi.qz_architect.core.construction.RoundProgress progress=instances.constructionProgress(facts.id);if(progress==null)throw new IllegalStateException("实例缺少完成轮记录");
        final long began=System.nanoTime();final String[] lastState={""};
        club.heiqi.qz_architect.core.construction.BuildJob job=club.heiqi.qz_architect.platform.forge.construction.ForgeConstructionFactory.start(facts,world,library,scanResults,instances.constructionContainer(facts.id),progress,restored?instances.completedScan(facts.id):null,executor,scheduler,snapshotBudget,messages::add,changed->{
            if(scans.get(facts.id)!=changed||closed)return;instances.constructionState(changed);
            String summary=changed.state()+":"+changed.scanComplete()+":"+changed.buildOn()+":"+changed.locked()+":"+changed.reason();if(!summary.equals(lastState[0])){lastState[0]=summary;club.heiqi.qz_architect.core.construction.RoundProgress.Snapshot snapshot=progress.snapshot();LOG.info("construction state instance={} round={} state={} scan_complete={} build_on={} locked={} discovered={} completed={} material_used={} material_returned={} reason={} elapsed_ms={}",facts.id,snapshot.round,changed.state(),changed.scanComplete(),changed.buildOn(),changed.locked(),snapshot.rows,snapshot.completed,changed.usedMaterials(),changed.returnedMaterials(),changed.reason(),(System.nanoTime()-began)/1000000);}
            if(changed.failure()!=null)LOG.error("实例建造关闭 instance="+facts.id,changed.failure());
        });scans.put(facts.id,job);instances.constructionJob(facts.id,job);scheduler.add(job);
    }
    /** 服务端卡片删除成功后才使引用失效；在途建造沿原作业收尾，不移除实例或返还库存。 */
    public void libraryDeleted(club.heiqi.qz_architect.core.library.BlueprintIdentity identity){
        if(closed||!instances.ready())return;
        for(club.heiqi.qz_architect.core.instance.InstanceDirectory.Entry entry:instances.directory()){
            club.heiqi.qz_architect.core.instance.InstanceDirectory.Detail detail=instances.detail(entry.id);
            if(detail==null||!identity.equals(detail.facts.content))continue;
            instances.libraryContentUnavailable(entry.id);
            club.heiqi.qz_architect.core.construction.BuildJob job=scans.get(entry.id);
            if(job!=null&&!job.settled())job.stop(!job.scanComplete());else instances.modelBuildOff(entry.id);
            LOG.info("library.deleted_reference card={} instance={} settling={}",identity.id,entry.id,job!=null&&!job.settled());
        }
    }

    private static UUID artifactId(Path path){
        if(path==null)return null;String name=path.getFileName().toString();
        if(!name.endsWith(".scan"))throw new IllegalArgumentException("扫描产物身份无效");return UUID.fromString(name.substring(0,name.length()-5));
    }
    private final java.util.Set<UUID> previewReads=new java.util.HashSet<>();
    // 同一完成revision的局部请求共享COW快照，避免每个4³局部复制整个完成页目录。
    private final java.util.Map<UUID,club.heiqi.qz_architect.core.construction.RoundProgress.Snapshot> previewSnapshots=new java.util.LinkedHashMap<UUID,club.heiqi.qz_architect.core.construction.RoundProgress.Snapshot>(16,.75f,true){
        @Override protected boolean removeEldestEntry(java.util.Map.Entry<UUID,club.heiqi.qz_architect.core.construction.RoundProgress.Snapshot> entry){return size()>128;}
    };
    /** 宿主冻结轮次/完成索引，后台只读局部；客户端坐标不能声明完成，也不触发世界读取。 */
    private void queryPreviewCompletions(Request request,java.util.concurrent.atomic.AtomicBoolean active,java.util.function.Consumer<club.heiqi.qz_architect.core.instance.PreviewCompletions.Page> reply){
        club.heiqi.qz_architect.core.instance.InstanceDirectory.Detail detail=instances.detail(request.instance);
        java.util.function.BiConsumer<ScanResults.Availability,String> fail=(availability,reason)->reply.accept(club.heiqi.qz_architect.core.instance.PreviewCompletions.unavailable(request.instance,request.artifact,request.revision,request.x,request.y,request.z,availability,reason));
        if(closed||detail==null){fail.accept(ScanResults.Availability.NOT_FOUND,"实例已移除");return;}
        InstanceFacts facts=detail.facts;Path path=instances.completedScan(request.instance);
        if(facts.scan!=InstanceFacts.Scan.COMPLETE||path==null){fail.accept(ScanResults.Availability.UNAVAILABLE,"当前没有完整扫描账本");return;}
        club.heiqi.qz_architect.core.construction.RoundProgress owner=instances.constructionProgress(request.instance);
        club.heiqi.qz_architect.core.construction.RoundProgress.Snapshot cached=previewSnapshots.get(request.instance);
        if(owner!=null&&(cached==null||cached.revision!=facts.resultRevision||!java.util.Objects.equals(cached.round,facts.round))){cached=owner.snapshot();previewSnapshots.put(request.instance,cached);}
        final club.heiqi.qz_architect.core.construction.RoundProgress.Snapshot progress=owner==null?null:cached;
        if(progress==null||!java.util.Objects.equals(request.artifact,progress.round)||request.revision!=progress.revision){fail.accept(ScanResults.Availability.STALE,"完成事实已变化，请按当前轮次重新查询");return;}
        if(request.x>(facts.sizeX-1)/4||request.y>(facts.sizeY-1)/4||request.z>(facts.sizeZ-1)/4){fail.accept(ScanResults.Availability.FAILED,"局部完成范围越界");return;}
        if(previewReads.size()>=128){fail.accept(ScanResults.Availability.FAILED,"局部完成读取尚在收尾或后台已满，请显式重试");return;}
        previewReads.add(request.request);
        try{executor.execute(()->{
            club.heiqi.qz_architect.core.instance.PreviewCompletions.Page page;
            try{page=club.heiqi.qz_architect.storage.construction.PreviewCompletionIndex.read(path,facts,progress,request.x,request.y,request.z,request.cursor,()->active.get()&&!closed);}
            catch(IOException|RuntimeException e){LOG.warn("preview_completion instance="+request.instance+" request="+request.request,e);page=club.heiqi.qz_architect.core.instance.PreviewCompletions.unavailable(request.instance,progress.round,progress.revision,request.x,request.y,request.z,ScanResults.Availability.FAILED,"局部索引缺失、损坏或读取失败，请显式重试");}
            final club.heiqi.qz_architect.core.instance.PreviewCompletions.Page result=page;
            messages.add(()->{previewReads.remove(request.request);if(closed||!active.get())return;
                club.heiqi.qz_architect.core.instance.InstanceDirectory.Detail now=instances.detail(request.instance);
                if(now==null){fail.accept(ScanResults.Availability.NOT_FOUND,"实例已移除");return;}
                club.heiqi.qz_architect.core.construction.RoundProgress current=instances.constructionProgress(request.instance);
                if(current!=owner||now.facts.resultRevision!=progress.revision||!java.util.Objects.equals(now.facts.round,progress.round)||!path.equals(instances.completedScan(request.instance))){fail.accept(ScanResults.Availability.STALE,"完成事实已变化，请重新查询");return;}
                reply.accept(result);
            });
        });}catch(RuntimeException e){previewReads.remove(request.request);fail.accept(ScanResults.Availability.FAILED,"后台没有接管局部完成读取，请显式重试");}
    }
    private void queryScanResults(Request request,java.util.concurrent.atomic.AtomicBoolean active,java.util.function.Consumer<ScanResults.Page> reply){
        long started=System.nanoTime();
        LOG.info("scan_results start instance={} request={} connection={} artifact={} filter={} cursor={}",request.instance,request.request,request.epoch,request.artifact,request.filter,request.cursor);
        java.util.function.Consumer<ScanResults.Page> finish=page->{
            LOG.info("scan_results result instance={} request={} artifact={} status={} filter={} cursor={} rows={} counts={} elapsed_ms={} reason={}",request.instance,request.request,page.artifact,page.availability,request.filter,request.cursor,page.rows.size(),java.util.Arrays.toString(page.counts),(System.nanoTime()-started)/1000000,page.message);
            reply.accept(page);
        };
        club.heiqi.qz_architect.core.instance.InstanceDirectory.Detail detail=instances.detail(request.instance);
        if(closed||detail==null){finish.accept(ScanResults.unavailable(request.instance,null,ScanResults.Availability.NOT_FOUND,request.cursor,"实例已不存在"));return;}
        if(detail.facts.scan==InstanceFacts.Scan.RUNNING||detail.facts.scan==InstanceFacts.Scan.STOPPING){finish.accept(ScanResults.unavailable(request.instance,null,ScanResults.Availability.RUNNING,request.cursor,"扫描尚在进行或收尾，完成后可查询本轮结果"));return;}
        Path path=instances.completedScan(request.instance);UUID artifact=artifactId(path);
        if(detail.facts.scan!=InstanceFacts.Scan.COMPLETE||path==null){finish.accept(ScanResults.unavailable(request.instance,null,detail.facts.scan==InstanceFacts.Scan.FAILED?ScanResults.Availability.FAILED:ScanResults.Availability.UNAVAILABLE,request.cursor,"当前没有已完成的扫描账本"));return;}
        if((request.artifact==null&&request.cursor!=0)||(request.artifact!=null&&!request.artifact.equals(artifact))){finish.accept(ScanResults.unavailable(request.instance,artifact,ScanResults.Availability.STALE,request.cursor,"本轮扫描结果已变化，请从首页刷新"));return;}
        if(resultReads.contains(request.epoch)||resultReads.size()>=128){finish.accept(ScanResults.unavailable(request.instance,artifact,ScanResults.Availability.FAILED,request.cursor,"结果读取正在收尾或后台查询已满，请稍后显式查询"));return;}
        InstanceFacts fixed=detail.facts;club.heiqi.qz_architect.core.construction.RoundProgress liveProgress=instances.constructionProgress(request.instance);final club.heiqi.qz_architect.core.construction.RoundProgress.Snapshot progress=liveProgress==null?null:liveProgress.snapshot();resultReads.add(request.epoch);
        try{executor.execute(()->{
            ScanResults.Page page;
            try{
                if(!active.get()||closed)page=ScanResults.unavailable(request.instance,artifact,ScanResults.Availability.STALE,request.cursor,"结果用途已结束");
                else page=club.heiqi.qz_architect.storage.construction.ScanResultReader.read(path,artifact,fixed,request.cursor,request.filter,active::get,progress);
            }catch(IOException|RuntimeException failure){
                LOG.warn("scan_results failure instance="+request.instance+" request="+request.request+" artifact="+artifact+" filter="+request.filter+" cursor="+request.cursor+" elapsed_ms="+(System.nanoTime()-started)/1000000,failure);
                page=ScanResults.unavailable(request.instance,artifact,ScanResults.Availability.FAILED,request.cursor,"扫描结果读取或完整性校验失败");
            }
            final ScanResults.Page result=page;
            messages.add(()->{
                resultReads.remove(request.epoch);
                if(closed||!active.get()){
                    LOG.info("scan_results late_drop instance={} request={} artifact={} filter={} cursor={} elapsed_ms={}",request.instance,request.request,artifact,request.filter,request.cursor,(System.nanoTime()-started)/1000000);return;
                }
                club.heiqi.qz_architect.core.instance.InstanceDirectory.Detail now=instances.detail(request.instance);
                if(now==null){finish.accept(ScanResults.unavailable(request.instance,null,ScanResults.Availability.NOT_FOUND,request.cursor,"实例已移除"));return;}
                if(now.facts.scan!=InstanceFacts.Scan.COMPLETE||!path.equals(instances.completedScan(request.instance))||progress!=null&&(instances.constructionProgress(request.instance)==null||instances.constructionProgress(request.instance).snapshot().revision!=progress.revision)){finish.accept(ScanResults.unavailable(request.instance,null,ScanResults.Availability.STALE,request.cursor,"扫描结果已失效，请刷新本轮结果"));return;}
                finish.accept(result);
            });
        });}catch(RuntimeException rejected){LOG.warn("scan_results rejected instance="+request.instance+" request="+request.request+" artifact="+artifact+" filter="+request.filter+" cursor="+request.cursor+" elapsed_ms="+(System.nanoTime()-started)/1000000,rejected);resultReads.remove(request.epoch);finish.accept(ScanResults.unavailable(request.instance,artifact,ScanResults.Availability.FAILED,request.cursor,"后台未接管结果读取，请稍后查询"));}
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
        instanceNetwork = network;
        network.previewHandler(this::queryPreviewCompletions);network.scanResultsHandler(this::queryScanResults); instances.onChanged(network::changed);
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
        final boolean[] localCopyScheduled={false};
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
                // stage与收尾回调都可报告COMPLETE；同一次捕获只受理一个本地副本。
                if(changed.state()==CaptureJob.State.COMPLETE&&changed.identity()!=null&&singleplayerLibrary!=null&&!localCopyScheduled[0]){localCopyScheduled[0]=true;copySingleplayerCapture(changed.identity(),changed.request.owner);}
            });
        jobs.put(request.id, job); scheduler.add(job);
        LOG.info("捕获 {} 已接管 世界={} 范围=({},{},{})..({},{},{})", request.id, request.world,
            request.minX, request.minY, request.minZ, request.maxX, request.maxY, request.maxZ);
        return job;
    }
    private void copySingleplayerCapture(club.heiqi.qz_architect.core.library.BlueprintIdentity identity,UUID owner){
        try{executor.execute(()->{
            String result;
            try{library.copyTo(identity,singleplayerLibrary);result="捕获已发布到全局蓝图库，并已保留独立本地副本";LOG.info("capture local_copy_complete card={} owner={}",identity.id,owner);}
            catch(IOException|RuntimeException failure){result="捕获已发布到全局蓝图库；本地副本失败，可在服务端蓝图库手动下载";LOG.warn("capture local_copy_failed card="+identity.id+" owner="+owner,failure);}
            String message=result;messages.add(()->{if(closed)return;for(Object candidate:net.minecraft.server.MinecraftServer.getServer().getConfigurationManager().playerEntityList){net.minecraft.entity.player.EntityPlayerMP player=(net.minecraft.entity.player.EntityPlayerMP)candidate;if(owner.equals(player.getUniqueID()))player.addChatMessage(new net.minecraft.util.ChatComponentText(message));}});
        });}catch(java.util.concurrent.RejectedExecutionException failure){LOG.warn("捕获已全局发布，本地副本未受理，可手动下载 card="+identity.id,failure);}
    }
    public void close() {
        if (closed) return; closed = true;previewSnapshots.clear();previewReads.clear();
        try {
            networkMessages.clear();
            if (toolNetwork != null) toolNetwork.serverStopped();
            if (toolService != null) toolService.close();
            if (instanceNetwork != null) instanceNetwork.serverStopped();
            if (contentNetwork != null) contentNetwork.serverStopped();
            if (contentService != null) contentService.close();
            instances.close();scans.clear();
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
