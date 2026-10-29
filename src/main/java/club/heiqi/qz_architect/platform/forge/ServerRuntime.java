package club.heiqi.qz_architect.platform.forge;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.WorldServer;
import cpw.mods.fml.common.FMLCommonHandler;
import club.heiqi.qz_architect.core.capture.CaptureJob;
import club.heiqi.qz_architect.core.capture.CaptureRequest;
import club.heiqi.qz_architect.core.capture.SnapshotBudget;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.job.JobScheduler;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.library.BlueprintLibrary;
import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.qz_architect.core.material.MaterialDemandResolver;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.core.space.WorldInteraction;
import club.heiqi.qz_architect.core.tool.SingleplayerSession;
import club.heiqi.qz_architect.core.tool.SingleplayerSession.CaptureStatus;
import club.heiqi.qz_architect.core.tool.SingleplayerSession.LibraryPage;
import club.heiqi.qz_architect.core.tool.SingleplayerSession.Outcome;
import club.heiqi.qz_architect.platform.forge.content.GregTechCaptureAdapter;
import club.heiqi.qz_architect.platform.forge.content.VanillaCaptureAdapter;
import club.heiqi.qz_architect.storage.binary.BodyReader;
import club.heiqi.qz_architect.storage.binary.BodyWriter;
import club.heiqi.qz_architect.storage.png.PngCardReader;

/** 单人宿主裁决业务并调度世界捕获与建造；后台处理不可变输入与文件。 */
public final class ServerRuntime implements SingleplayerSession.Backend {
    public static final Logger LOG = LogManager.getLogger("QzArchitect");
    private final MinecraftServer server;
    private final Thread host = Thread.currentThread();
    private final BooleanSupplier privateSingleplayer;
    private final Path cards, temporary;
    private static final int MAX_MUTATIONS = 16, MAX_CAPTURE_JOBS = 8;
    // 元信息与保存、目录管理、捕获封装、建造和材料解算分别由独立后台工作者执行；队满时报告拒绝。
    private final AtomicInteger temporaryWorkers = new AtomicInteger(5);
    private final SessionWorker metadataWorker = new SessionWorker("qz-architect-metadata", "实例元信息与保存", 16, this::workerClosed);
    private final SessionWorker libraryWorker = new SessionWorker("qz-architect-library", "蓝图库", 8, this::workerClosed);
    // 捕获队列容纳每个作业的一份在途任务与停机收尾，并为 Future 完成到执行壳退出保留交接余量。
    // 建造由独立工作者执行，与整图封装并行推进。
    private final SessionWorker captureWorker = new SessionWorker("qz-architect-capture", "捕获", MAX_CAPTURE_JOBS * 2 + 1, this::workerClosed);
    private final SessionWorker constructionWorker = new SessionWorker("qz-architect-construction", "创造复原", 3, this::workerClosed);
    // 四个查询与失效交接共用六个在途位置；关闭尾任务另有预留位置。
    private final SessionWorker materialWorker = new SessionWorker("qz-architect-material", "材料查询", 6, this::workerClosed);
    private final ConcurrentLinkedQueue<Runnable> messages = new ConcurrentLinkedQueue<>();
    private final JobScheduler scheduler = new JobScheduler();
    private final SnapshotBudget snapshotBudget = new SnapshotBudget(scheduler, 8L * 1024 * 1024);
    private final ForgeJobDriver driver = new ForgeJobDriver(scheduler, this::pump);
    private final VanillaCaptureAdapter adapter = new VanillaCaptureAdapter();
    private final Map<UUID, CaptureJob> jobs = new LinkedHashMap<>();
    private final ArrayDeque<Runnable> mutations = new ArrayDeque<>();
    private final SingleplayerBlueprintStore store;
    private final SingleplayerSession session;
    private final CreativeRestoreService restores;
    private final MaterialDemandService materialDemands;
    private InstanceMaterialData materialData;
    private InstanceMaterialService materialSupply;
    private SurvivalBuildService survival;
    private List<InstanceFacts> instances = Collections.emptyList();
    private List<CaptureStatus> captureSnapshot = Collections.emptyList();
    private final java.util.concurrent.atomic.AtomicBoolean capturesDirty = new java.util.concurrent.atomic.AtomicBoolean();
    private BlueprintLibrary library;
    private BlueprintCatalog catalog;
    private final BlueprintManagement management;
    private boolean changing;
    private volatile boolean closed;
    private volatile int backgroundDelayMillis;

    public ServerRuntime(Path root, Path libraryRoot, BooleanSupplier privateSingleplayer) throws IOException {
        server = MinecraftServer.getServer();
        if (server == null || !server.isSinglePlayer()) throw new IOException("只允许单人内置服务器建立会话");
        this.privateSingleplayer = java.util.Objects.requireNonNull(privateSingleplayer);
        cards = libraryRoot.toAbsolutePath().normalize();
        management=new BlueprintManagement(cards);
        temporary = root.toAbsolutePath().normalize().resolve("capture-temp").resolve(UUID.randomUUID().toString());
        store = new SingleplayerBlueprintStore(root);
        session = new SingleplayerSession(cards, this::post, this);
        restores = new CreativeRestoreService(server, session, this::owner, constructionWorker, scheduler, snapshotBudget);
        materialDemands = new MaterialDemandService(temporary.resolve("material-demand"), materialWorker, this::post, () -> !closed);
        GregTechCaptureAdapter.register(adapter.registry());
        club.heiqi.qz_architect.platform.forge.content.MalisisDoorsCaptureAdapter.register(adapter.registry());
        FMLCommonHandler.instance().bus().register(driver);
        metadataWorker.execute(() -> {
            try {
                BlueprintLibrary opened = new BlueprintLibrary(cards);
                Files.createDirectories(temporary);
                List<InstanceFacts> restored = Collections.unmodifiableList(new ArrayList<>(store.load()));
                post(() -> {
                    library = opened;
                    catalog = new BlueprintCatalog(cards, opened, () -> !closed);
                    instances = restored;
                    session.publishInstances(instances); session.ready(true);
                });
            } catch (IOException | RuntimeException e) {
                LOG.error("单人蓝图库或实例准备失败：" + root, e);
                post(() -> session.failed("蓝图库或实例文件读取失败：" + e.getMessage()));
            }
        });
    }

    public SingleplayerSession session() { return closed ? null : session; }
    private void post(Runnable action) { synchronized (messages) { if (!closed) messages.add(action); } }
    private <T> void execute(SessionWorker worker, Runnable task, Consumer<Outcome<T>> reply, boolean mutation) {
        try { worker.execute(() -> { if (!closed) task.run(); }); }
        catch (RejectedExecutionException busy) {
            try { reply.accept(Outcome.failed(worker.busyMessage())); }
            finally { if (mutation) nextMutation(); }
        }
    }
    private void host() {
        if (Thread.currentThread() != host) throw new IllegalStateException("业务只能在服务器宿主线程执行");
    }
    private boolean available() {
        host();
        if (closed) return false;
        if (!privateSingleplayer.getAsBoolean()) {
            LOG.info("内置服务器已开放局域网，关闭单人工具会话");
            session.failed("世界已开放局域网，单人工具会话已禁用"); close(); return false;
        }
        return true;
    }
    private void requireReady() {
        if (!available() || !session.ready()) throw new IllegalArgumentException("单人世界正在准备或会话已关闭");
    }
    private void pump(long deadline) {
        if (!available()) return;
        // 配置可从主菜单保存；统一诊断开关关闭时，宿主立即清零开发延迟。
        if (!ArchitectDiagnostics.debugEnabled()) backgroundDelayMillis=0;
        Runnable message;
        while (System.nanoTime() < deadline && available() && (message = messages.poll()) != null) message.run();
        if (!closed) for (CaptureJob job : jobs.values()) job.publishProgress();
        if (!closed && capturesDirty.getAndSet(false)) publishCaptures();
        if (!closed) restores.pump();
        if (!closed && survival!=null) survival.pump();
    }
    private void publishCaptures() {
        host();
        if (closed) return;
        List<CaptureStatus> changed = null;
        int index = 0;
        for (CaptureJob job : jobs.values()) {
            CaptureStatus previous = index < captureSnapshot.size() ? captureSnapshot.get(index) : null;
            // 工具快照携带用户可处理的失败原因；额度与批次诊断由开发入口提供。
            String detail = job.failureMessage();
            CaptureJob.State state = job.state();
            CaptureJob.Waiting waiting = job.waiting();
            long completedCells = job.completedCells(), totalCells = job.totalCells(), capturedEntities = job.capturedEntities();
            BlueprintIdentity content = job.identity();
            long completedUnits=job.completedUnits(),startedUnits=job.startedUnits();
            boolean same = previous != null && previous.id.equals(job.request.id)
                && java.util.Objects.equals(previous.name, job.request.name) && previous.state == state && previous.waiting == waiting
                && previous.completedCells == completedCells && previous.totalCells == totalCells && previous.capturedEntities == capturedEntities
                && previous.progress.completedUnits==completedUnits && previous.progress.startedUnits==startedUnits
                && previous.detail.equals(detail) && java.util.Objects.equals(previous.content, content);
            if (!same && changed == null) {
                changed = new ArrayList<>(jobs.size());
                changed.addAll(captureSnapshot.subList(0, index));
            }
            if (changed != null) changed.add(same ? previous : new CaptureStatus(job.request.id, job.request.name,
                state, waiting, detail, completedCells, totalCells, capturedEntities, content,
                new club.heiqi.qz_architect.core.capture.CaptureProgress(job.request,completedUnits,startedUnits)));
            if ((state == CaptureJob.State.COMPLETE || state == CaptureJob.State.CANCELLED || state == CaptureJob.State.FAILED)
                && (previous == null || previous.state != state)) LOG.info("[capture-efficiency] " + job.request.id + " " + job.status());
            index++;
        }
        // 状态与详情一致时复用快照身份，客户端按变化更新页面。
        if (changed == null && index != captureSnapshot.size()) changed = new ArrayList<>(captureSnapshot.subList(0, index));
        if (changed != null) {
            captureSnapshot = Collections.unmodifiableList(changed);
            session.publishCaptures(captureSnapshot);
        }
    }
    private WorldServer world(int dimension) {
        WorldServer world = server.worldServerForDimension(dimension);
        if (world == null) throw new IllegalArgumentException("目标维度不可用：" + dimension);
        return world;
    }
    private EntityPlayerMP owner() {
        for (Object value : server.getConfigurationManager().playerEntityList) {
            EntityPlayerMP player = (EntityPlayerMP) value;
            if (player.getCommandSenderName().equals(server.getServerOwner())) return player;
        }
        throw new IllegalArgumentException("单人宿主玩家尚未进入世界");
    }
    private static void point(long[] value) {
        if (value == null || value.length != 3) throw new IllegalArgumentException("需要三个坐标分量");
    }
    private static void bounds(WorldServer world, long x, long y, long z) {
        if (x < -29999999 || x > 29999999 || z < -29999999 || z > 29999999 || y < 0 || y >= world.getHeight())
            throw new IllegalArgumentException("目标超出世界坐标范围");
    }

    @Override public void capture(int dimension, long[] first, long[] second, String name, Consumer<Outcome<UUID>> reply) {
        requireReady(); point(first); point(second);
        WorldServer world = world(dimension);
        bounds(world, first[0], first[1], first[2]); bounds(world, second[0], second[1], second[2]);
        if (name == null || name.trim().isEmpty() || name.length() > 4096) throw new IllegalArgumentException("捕获名称为空或过长");
        CaptureRequest request = new CaptureRequest(owner().getUniqueID(), "dimension:" + dimension, name.trim(),
            first[0], first[1], first[2], second[0], second[1], second[2]);
        try { capture(world, request); reply.accept(Outcome.ok(request.id)); }
        catch (IOException | RuntimeException e) {
            LOG.error("捕获接管失败：" + request.id, e); reply.accept(Outcome.failed("捕获接管失败：" + e.getMessage()));
        }
    }

    @Override public void library(String query, UUID cursor, Consumer<Outcome<LibraryPage>> reply) {
        requireReady();
        String search = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        execute(libraryWorker, () -> {
            Outcome<LibraryPage> result;
            try { result = Outcome.ok(catalog.readPage(search, cursor)); }
            catch (IOException | RuntimeException e) {
                LOG.error("单人蓝图库页读取失败 query=" + search + " cursor=" + cursor, e);
                result = Outcome.failed("蓝图库页读取失败：" + e.getMessage());
            }
            Outcome<LibraryPage> fixed = result; post(() -> reply.accept(fixed));
        }, reply, false);
    }

    /** 内容贡献者经同一材料职责注册；每次替换使在途解算和缓存版本失效。 */
    public MaterialDemandResolver materialDemandResolver() { requireReady(); return materialDemands.resolver(); }
    @Override public void materialDemand(UUID id, String query, String cursor, Consumer<Outcome<MaterialDemand.Page>> reply) {
        requireReady(); InstanceFacts fixed = instance(id); authorize(fixed);
        if (fixed.contentProblem != null && !fixed.contentProblem.isEmpty())
            throw new IllegalArgumentException("实例内容不可用：" + fixed.contentProblem);
        materialDemands.page(library.file(fixed.content.id), fixed.content, query, cursor, result -> {
            Outcome<MaterialDemand.Page> checked = result;
            try {
                requireReady(); InstanceFacts current = instance(id); authorize(current);
                if (!fixed.content.equals(current.content)) throw new IllegalArgumentException("实例内容已变化，请刷新材料需求");
                if (current.contentProblem != null && !current.contentProblem.isEmpty())
                    throw new IllegalArgumentException("实例内容不可用：" + current.contentProblem);
            } catch (IllegalArgumentException failure) { checked = Outcome.failed(failure.getMessage()); }
            reply.accept(checked);
        });
    }

    @Override public void renameBlueprint(BlueprintIdentity content, String name, Consumer<Outcome<BlueprintIdentity>> reply) {
        requireReady();
        if(content==null || name==null || name.trim().isEmpty() || name.length()>4096)throw new IllegalArgumentException("蓝图名称为空或过长");
        String fixed=name.trim();
        mutate(() -> {
            for(InstanceFacts facts:instances)if(facts.content.id.equals(content.id)&&constructionBusy(facts.id)){
                try{reply.accept(Outcome.failed("请先停止引用该蓝图的复原作业再重命名"));}finally{nextMutation();}return;
            }
            execute(libraryWorker, () -> {
            Outcome<BlueprintIdentity> result;
            try { result=Outcome.ok(management.rename(content,fixed)); materialDemands.invalidate(content.id); }
            catch(IOException | RuntimeException error){LOG.error("蓝图重命名失败 card="+content.id,error);result=Outcome.failed("蓝图重命名失败："+error.getMessage());}
            Outcome<BlueprintIdentity> fixedResult=result;
            post(() -> {try{reply.accept(fixedResult);}finally{nextMutation();}});
        }, reply, true);});
    }
    @Override public void deleteBlueprint(BlueprintIdentity content, Consumer<Outcome<UUID>> reply) {
        requireReady();
        if(content==null)throw new IllegalArgumentException("未选择蓝图");
        mutate(() -> {
            for(InstanceFacts facts:instances)if(facts.content.id.equals(content.id)) {
                try{reply.accept(Outcome.failed("当前世界仍有实例引用该蓝图，请先移除实例"));}finally{nextMutation();}return;
            }
            execute(libraryWorker, () -> {
                Outcome<UUID> result;
                try {
                    management.delete(content);materialDemands.invalidate(content.id);result=Outcome.ok(content.id);
                }catch(IOException | RuntimeException error){LOG.error("删除蓝图失败 card="+content.id,error);result=Outcome.failed("删除蓝图失败："+error.getMessage());}
                Outcome<UUID> fixed=result;
                post(() -> {try{reply.accept(fixed);}finally{nextMutation();}});
            }, reply, true);
        });
    }
    @Override public void configureConstruction(UUID id, club.heiqi.qz_architect.core.construction.ConstructionConfig config, Consumer<Outcome<UUID>> reply) {
        requireReady(); java.util.Objects.requireNonNull(config);
        mutate(() -> {
            try {
                InstanceFacts facts=instance(id);authorize(facts);
                if(constructionBusy(id)||facts.constructionBusy())throw new IllegalArgumentException("请先停止实例建造再修改顺序");
                List<InstanceFacts> candidate=new ArrayList<>(instances);
                candidate.set(candidate.indexOf(facts),facts.construction(config));
                save(candidate,id,reply);
            }catch(IllegalArgumentException error){try{reply.accept(Outcome.failed(error.getMessage()));}finally{nextMutation();}}
        });
    }
    private void authorize(InstanceFacts facts) {
        EntityPlayerMP player=owner();
        if(!facts.owner.equals(player.getUniqueID())||facts.dimension!=player.dimension)throw new IllegalArgumentException("请在实例所在维度操作自己的实例");
    }

    // 变更持有队首直到保存结果回到宿主；下一候选基于成功发布的事实生成。
    // 重命名、删除与后续放置共用提交顺序。
    private void mutate(Runnable action) {
        if (mutations.size() + (changing ? 1 : 0) >= MAX_MUTATIONS)
            throw new IllegalArgumentException("实例变更队列已满，请稍后重试");
        mutations.add(action);
        if (!changing) nextMutation();
    }
    private void nextMutation() {
        host();
        if (closed) return;
        Runnable next = mutations.poll(); changing = next != null;
        if (next != null) next.run();
    }
    private <T> void save(List<InstanceFacts> candidate, T value, Consumer<Outcome<T>> reply) {
        List<InstanceFacts> snapshot = Collections.unmodifiableList(new ArrayList<>(candidate));
        execute(metadataWorker, () -> {
            Outcome<T> result;
            try { store.save(snapshot); result = Outcome.ok(value); }
            catch (IOException | RuntimeException e) {
                LOG.error("单人实例保存失败", e); result = Outcome.failed("实例保存失败：" + e.getMessage());
            }
            Outcome<T> fixed = result;
            post(() -> {
                if (fixed.success()) { instances = snapshot; session.publishInstances(snapshot); }
                try { reply.accept(fixed); } finally { nextMutation(); }
            });
        }, reply, true);
    }
    @Override public void place(BlueprintIdentity content, int dimension, long[] target, double[] look,
                                Consumer<Outcome<InstanceFacts>> reply) {
        requireReady(); point(target);
        if (content == null || content.id == null || look == null || look.length != 3) throw new IllegalArgumentException("放置参数无效");
        long[] fixedTarget = target.clone(); double[] fixedLook = look.clone();
        EntityPlayerMP player = owner(); UUID owner = player.getUniqueID();
        InstanceFacts.Type type = player.capabilities.isCreativeMode ? InstanceFacts.Type.CREATIVE : InstanceFacts.Type.SURVIVAL;
        mutate(() -> execute(metadataWorker, () -> {
            try {
                Path file = library.file(content.id);
                final long sx, sy, sz;
                BasicFileAttributes before = stamp(file);
                // 实例框从流式头取得来源身份与尺寸，完整性校验随正文消费推进。
                try (PngCardReader card = PngCardReader.openStreaming(file, () -> !closed);
                     BodyReader body = new BodyReader(card, 0, () -> !closed)) {
                    if (!content.equals(card.identity())) throw new IOException("蓝图 UUID 或本体身份已变化，请刷新列表");
                    sx = body.sizeX(); sy = body.sizeY(); sz = body.sizeZ();
                }
                BasicFileAttributes after = stamp(file);
                if (before.size() != after.size() || !before.lastModifiedTime().equals(after.lastModifiedTime())
                    || !before.creationTime().equals(after.creationTime()) || !java.util.Objects.equals(before.fileKey(), after.fileKey()))
                    throw new IOException("读取实例尺寸期间蓝图来源已变化，请刷新列表");
                post(() -> {
                    try {
                        WorldServer world = world(dimension);
                        long[] anchor = WorldInteraction.placementAnchor(sx, sy, sz, fixedTarget, fixedLook);
                        SpatialTransform transform = SpatialTransform.identity(sx, sy, sz)
                            .move(anchor[0], anchor[1], anchor[2]);
                        long[] min = transform.cell(0, 0, 0);
                        long[] max = transform.cell(sx - 1, sy - 1, sz - 1);
                        bounds(world, min[0], min[1], min[2]); bounds(world, max[0], max[1], max[2]);
                        InstanceFacts facts = new InstanceFacts(UUID.randomUUID(), owner, content, dimension,
                            sx, sy, sz, 1, type, InstanceFacts.Phase.ADJUSTING,
                            InstanceFacts.Scan.NOT_REQUESTED, transform, InstanceFacts.Display.TERRAIN, 0.5f, null);
                        List<InstanceFacts> candidate = new ArrayList<>(instances); candidate.add(facts);
                        save(candidate, facts, reply);
                    } catch (IllegalArgumentException | ArithmeticException e) {
                        try { reply.accept(Outcome.failed("放置失败：" + e.getMessage())); } finally { nextMutation(); }
                    }
                });
            } catch (IOException | RuntimeException e) {
                LOG.error("单人放置头读取失败 card=" + content.id, e);
                post(() -> { try { reply.accept(Outcome.failed("蓝图头读取失败：" + e.getMessage())); } finally { nextMutation(); } });
            }
        }, reply, true));
    }
    private static BasicFileAttributes stamp(Path file) throws IOException {
        BasicFileAttributes attributes = Files.readAttributes(file, BasicFileAttributes.class);
        if (!attributes.isRegularFile()) throw new IOException("蓝图内容文件不可用");
        return attributes;
    }
    @Override public void transform(UUID id, long expectedRevision, SpatialTransform requested, Consumer<Outcome<UUID>> reply) {
        requireReady(); java.util.Objects.requireNonNull(requested);
        mutate(() -> {
            try {
                InstanceFacts facts=instance(id);authorize(facts);
                // 以队首事实裁决来源版本，覆盖客户端检查之后和异步保存排队期间的变化。
                if(facts.revision!=expectedRevision)throw new IllegalArgumentException("实例已变化，请重新调整变换");
                if(constructionBusy(id)||facts.constructionBusy())throw new IllegalArgumentException("请先停止该实例的建造作业再调整变换");
                // 局部锚点始终由实例尺寸决定，客户端只提交世界锚点与轴映射。
                SpatialTransform transform=SpatialTransform.restore(facts.sizeX,facts.sizeY,facts.sizeZ,
                    requested.anchor(SpatialTransform.Axis.X),requested.anchor(SpatialTransform.Axis.Y),requested.anchor(SpatialTransform.Axis.Z),requested.basis());
                WorldServer world=world(facts.dimension);
                long[] first=transform.cell(0,0,0),last=transform.cell(facts.sizeX-1,facts.sizeY-1,facts.sizeZ-1);
                bounds(world,first[0],first[1],first[2]);bounds(world,last[0],last[1],last[2]);
                boolean same=java.util.Arrays.equals(facts.transform.basis(),transform.basis());
                for(SpatialTransform.Axis axis:SpatialTransform.Axis.values())if(facts.transform.anchor(axis)!=transform.anchor(axis))same=false;
                if(same){try{reply.accept(Outcome.ok(id));}finally{nextMutation();}return;}
                List<InstanceFacts> candidate=new ArrayList<>(instances);
                candidate.set(candidate.indexOf(facts),facts.transform(transform));
                save(candidate,id,result -> {
                    if(result.success()){restores.removed(id);if(survival!=null)survival.removed(id);}
                    reply.accept(result);
                });
            }catch(IllegalArgumentException | ArithmeticException error){try{reply.accept(Outcome.failed(error.getMessage()));}finally{nextMutation();}}
        });
    }
    @Override public void remove(UUID instance, Consumer<Outcome<UUID>> reply) {
        requireReady();
        mutate(() -> {
            try {
                // 排队期间实例和玩家可能变化，执行队首动作时重新裁决。
                InstanceFacts facts=instance(instance);authorize(facts);
                if(constructionBusy(instance)||facts.constructionBusy())throw new IllegalArgumentException("请先停止该实例的建造作业");
                ensureMaterials();
                if(!materialData.container(instance).empty())throw new IllegalArgumentException("请先取回实例余料再移除实例");
                List<InstanceFacts> candidate=new ArrayList<>(instances);candidate.remove(facts);
                save(candidate,instance,result -> {
                    if(result.success()){restores.removed(instance);if(survival!=null)survival.removed(instance);}
                    reply.accept(result);
                });
            }catch(IllegalArgumentException error){try{reply.accept(Outcome.failed(error.getMessage()));}finally{nextMutation();}}
        });
    }

    private InstanceFacts instance(UUID id) {
        for (InstanceFacts facts : instances) if (facts.id.equals(id)) return facts;
        throw new IllegalArgumentException("实例不存在");
    }
    @Override public void restore(UUID id, Consumer<Outcome<UUID>> reply) {
        requireReady();
        // 实例变更收到保存回执后，覆盖作业才可开始。
        if (changing) throw new IllegalArgumentException("实例正在保存，请稍后重试");
        if(survival!=null&&survival.busy())throw new IllegalArgumentException("请先停止生存建造并等待收尾");
        restores.restore(instance(id), library);
        if(survival!=null)survival.removed(id);
        reply.accept(Outcome.ok(id));
    }
    @Override public void stopRestore(UUID id, Consumer<Outcome<UUID>> reply) {
        requireReady();
        if(survival!=null&&survival.running(id))survival.stop(instance(id));else restores.stop(instance(id));
        reply.accept(Outcome.ok(id));
    }

    private void ensureMaterials() {
        if(materialData!=null)return;
        WorldServer world=server.worldServerForDimension(0);
        if(world==null)throw new IllegalArgumentException("世界材料数据正在准备");
        materialData=InstanceMaterialData.open(world);materialSupply=new InstanceMaterialService(materialData);
        survival=new SurvivalBuildService(server,session,this::owner,constructionWorker,scheduler,snapshotBudget,this::post,materialData,temporary.resolve("survival"));
    }
    private boolean constructionBusy(UUID id) { return restores.running(id)||survival!=null&&survival.running(id); }
    @Override public void build(UUID id,Consumer<Outcome<UUID>> reply) {
        requireReady();
        if(changing)throw new IllegalArgumentException("实例正在保存，请稍后重试");
        if(restores.busy())throw new IllegalArgumentException("请先停止创造复原并等待收尾");
        ensureMaterials();InstanceFacts facts=instance(id);authorize(facts);
        survival.start(facts,library);restores.removed(id);reply.accept(Outcome.ok(id));
    }
    @Override public void materialPreparation(UUID id,String query,club.heiqi.qz_architect.core.material.MaterialPreparation.Filter filter,String cursor,
            Consumer<Outcome<club.heiqi.qz_architect.core.material.MaterialPreparation.Page>> reply) {
        requireReady();InstanceFacts fixed=instance(id);authorize(fixed);ensureMaterials();
        new MaterialPreparationQuery(materialDemands,materialSupply,()->{requireReady();InstanceFacts facts=instance(id);authorize(facts);return facts;},
            owner(),library.file(fixed.content.id),()->changing||constructionBusy(id)).read(query,filter,cursor,reply);
    }
    @Override public void materials(UUID id,String cursor,Consumer<Outcome<club.heiqi.qz_architect.core.instance.Materials.Page>> reply) {
        requireReady();InstanceFacts facts=instance(id);authorize(facts);ensureMaterials();
        try { reply.accept(Outcome.ok(materialSupply.page(facts,owner(),cursor,changing||constructionBusy(id)))); }
        catch(IOException failure){LOG.error("实例材料读取失败 instance="+id,failure);reply.accept(Outcome.failed("实例材料读取失败："+failure.getMessage()));}
    }
    @Override public void fillMaterial(UUID id,int slot,String key,long revision,Consumer<Outcome<club.heiqi.qz_architect.core.instance.Materials.Result>> reply) {
        requireReady();InstanceFacts facts=instance(id);authorize(facts);ensureMaterials();
        try { reply.accept(Outcome.ok(materialSupply.fill(facts,owner(),slot,key,revision,changing||constructionBusy(id)))); }
        catch(IOException failure){LOG.error("实例装填失败 instance="+id,failure);reply.accept(Outcome.failed("实例装填失败："+failure.getMessage()));}
    }
    @Override public void createMaterials(UUID id,String key,long amount,long revision,Consumer<Outcome<club.heiqi.qz_architect.core.instance.Materials.Result>> reply) {
        if(key!=null&&(key.isEmpty()||key.length()>4096)||amount<=0)throw new IllegalArgumentException("创造补料的材料或数量无效");
        requireReady();InstanceFacts fixed=instance(id);authorize(fixed);ensureMaterials();
        new CreativeMaterialSupply(materialDemands,materialData,scheduler,()->{
            requireReady();InstanceFacts current=instance(id);authorize(current);
            if(!owner().capabilities.isCreativeMode)throw new IllegalArgumentException("创造补料需要当前玩家处于创造模式");
            if(changing||constructionBusy(id)||current.constructionBusy())throw new IllegalArgumentException("请先停止实例建造并等待收尾再存取材料");
            return current;
        },library.file(fixed.content.id),key,amount,revision,reply).start();
    }
    @Override public void replenishMaterials(UUID id,long revision,Consumer<Outcome<club.heiqi.qz_architect.core.instance.Materials.Result>> reply) {
        replenish(id,null,Long.MAX_VALUE,revision,reply);
    }
    @Override public void replenishMaterial(UUID id,String key,long amount,long revision,Consumer<Outcome<club.heiqi.qz_architect.core.instance.Materials.Result>> reply) {
        if(key==null||key.isEmpty()||key.length()>4096||amount<=0)throw new IllegalArgumentException("补充材料或数量无效");
        replenish(id,key,amount,revision,reply);
    }
    private void replenish(UUID id,String key,long amount,long revision,Consumer<Outcome<club.heiqi.qz_architect.core.instance.Materials.Result>> reply) {
        requireReady();InstanceFacts fixed=instance(id);authorize(fixed);ensureMaterials();
        if(changing||constructionBusy(id))throw new IllegalArgumentException("请先停止实例建造并等待收尾再存取材料");
        if(!fixed.contentAvailable())throw new IllegalArgumentException("实例内容不可用："+fixed.contentProblem);
        try {
            java.util.List<MaterialDemand.Row> candidates=materialSupply.candidates(owner());
            materialDemands.matching(library.file(fixed.content.id),fixed.content,candidates,outcome->{
                if(!outcome.success()){reply.accept(Outcome.failed(outcome.error));return;}
                try {
                    requireReady();InstanceFacts current=instance(id);authorize(current);
                    if(current.revision!=fixed.revision||!current.content.equals(fixed.content)||!current.contentAvailable())
                        throw new IllegalArgumentException("实例已变化，请刷新后补充材料");
                    reply.accept(Outcome.ok(materialSupply.replenish(current,owner(),revision,changing||constructionBusy(id),outcome.value,key,amount)));
                } catch(IOException failure){LOG.error("实例自动补充失败 instance="+id,failure);reply.accept(Outcome.failed("实例自动补充失败："+failure.getMessage()));}
                catch(IllegalArgumentException failure){reply.accept(Outcome.failed(failure.getMessage()));}
            });
        } catch(IOException failure){LOG.error("背包材料读取失败 instance="+id,failure);reply.accept(Outcome.failed("背包材料读取失败："+failure.getMessage()));}
    }
    @Override public void withdrawMaterial(UUID id,String key,long amount,long revision,Consumer<Outcome<club.heiqi.qz_architect.core.instance.Materials.Result>> reply) {
        requireReady();InstanceFacts facts=instance(id);authorize(facts);ensureMaterials();
        try { reply.accept(Outcome.ok(materialSupply.withdraw(facts,owner(),key,amount,revision,changing||constructionBusy(id)))); }
        catch(IOException failure){LOG.error("实例材料取回失败 instance="+id,failure);reply.accept(Outcome.failed("实例材料取回失败："+failure.getMessage()));}
    }
    @Override public void withdrawMaterial(UUID id,String key,long revision,Consumer<Outcome<club.heiqi.qz_architect.core.instance.Materials.Result>> reply) {
        requireReady();InstanceFacts facts=instance(id);authorize(facts);ensureMaterials();
        try { reply.accept(Outcome.ok(materialSupply.withdraw(facts,owner(),key,revision,changing||constructionBusy(id)))); }
        catch(IOException failure){LOG.error("实例材料取回失败 instance="+id,failure);reply.accept(Outcome.failed("实例材料取回失败："+failure.getMessage()));}
    }

    public BlueprintLibrary library() { requireReady(); return library; }
    public CaptureJob job(UUID id) { requireReady(); return jobs.get(id); }
    public CaptureJob capture(WorldServer world, CaptureRequest request) throws IOException {
        requireReady();
        // 先发布前一轮终态，再移除已结束作业并接纳新捕获，保持完成事实的发布顺序。
        if(capturesDirty.getAndSet(false))publishCaptures();
        jobs.entrySet().removeIf(entry -> entry.getValue().terminal());
        if (jobs.size() >= MAX_CAPTURE_JOBS) throw new IllegalArgumentException("捕获作业队列已满，请完成或取消现有作业后重试");
        Path directory = temporary.resolve(request.id.toString());
        CaptureJob job = new CaptureJob(request, new ForgeCaptureSource(world, request), (batch, assembler) -> {
            int delay = backgroundDelayMillis;
            if (delay != 0) try { Thread.sleep(delay); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IOException("后台开发延迟被中断", e); }
            adapter.accept(batch, assembler);
        }, () -> {
            Files.createDirectories(directory);
            return new BodyWriter(directory, request.sizeX(), request.sizeY(), request.sizeZ());
        }, library, directory, captureWorker, scheduler, snapshotBudget, (changed, failure) -> {
            if (failure != null) LOG.error("捕获回调失败：" + changed.request.id, failure);
            // 普通状态通知合并标脏，统一扫描发布；创建和清理边界立即发布。
            capturesDirty.set(true);
        });
        jobs.put(request.id, job); scheduler.add(job); publishCaptures();
        return job;
    }
    public void inspect(Path file, String[] args, net.minecraft.command.ICommandSender sender) {
        requireReady(); String[] fixed = args.clone();
        try { libraryWorker.execute(() -> {
            if (closed) return;
            String result;
            try { result = club.heiqi.qz_architect.platform.forge.dev.CardInspectCommand.inspect(file, fixed); }
            catch (IOException | RuntimeException e) { LOG.error("卡片检查失败：" + file, e); result = "卡片检查失败：" + e.getMessage(); }
            String message = result; post(() -> sender.addChatMessage(new net.minecraft.util.ChatComponentText(message)));
        }); } catch (RejectedExecutionException busy) {
            sender.addChatMessage(new net.minecraft.util.ChatComponentText(libraryWorker.busyMessage()));
        }
    }
    public void configureCapture(long bytes, int delayMillis) {
        requireReady();
        if (delayMillis < 0 || delayMillis > 5000) throw new IllegalArgumentException("后台延迟范围为0..5000ms");
        snapshotBudget.setLimit(bytes); backgroundDelayMillis = delayMillis;
    }
    public String captureConfiguration() {
        requireReady();
        return "快照额度bytes=" + snapshotBudget.limit() + "，共享预留bytes=" + snapshotBudget.used()
            + "，共享预留峰值bytes=" + snapshotBudget.peak() + "，后台延迟ms=" + backgroundDelayMillis + "，" + scheduler.describe() + "，" + driver.describe();
    }
    public void close() {
        host();
        if (closed) return;
        closed = true; session.close(); store.close(); management.close();
        synchronized (messages) { messages.clear(); }
        mutations.clear();
        java.util.concurrent.CompletableFuture<Void> restoresClosed = restores.close();
        java.util.concurrent.CompletableFuture<Void> survivalClosed = survival==null?java.util.concurrent.CompletableFuture.completedFuture(null):survival.close();
        materialDemands.close();
        FMLCommonHandler.instance().bus().unregister(driver);
        java.util.List<java.util.concurrent.CompletableFuture<Void>> capturesClosed=new java.util.ArrayList<>();
        for (CaptureJob job : jobs.values()) {
            try { job.stop(); } catch (IOException | RuntimeException e) { LOG.error("停机清理捕获失败：" + job.request.id, e); }
            capturesClosed.add(job.closedCompletion());
        }
        // 各作业由所属后台工作者排尾收尾并关闭队列，宿主投递后返回。
        metadataWorker.shutdown(); libraryWorker.shutdown();
        // 入队被拒时，清理移交公共线程池；Runtime 目录在作业收尾后删除。
        java.util.concurrent.CompletableFuture.allOf(capturesClosed.toArray(new java.util.concurrent.CompletableFuture<?>[0]))
            .whenComplete((ignored,failure)->captureWorker.shutdown());
        // 复原与建造作业可在在途 Future 完成时投递收尾；收尾完成后关闭所属工作者。
        java.util.concurrent.CompletableFuture.allOf(restoresClosed,survivalClosed).whenComplete((ignored, failure) -> constructionWorker.shutdown());
    }
    private void workerClosed() {
        if (temporaryWorkers.decrementAndGet() != 0) return;
        // 全部工作者完成关闭尾任务（含材料 cache.close）后，最后一个后台尾任务删除本 Runtime 的 UUID 目录。
        try { CaptureJob.deleteTemporary(temporary); }
        catch (IOException | RuntimeException e) { LOG.error("停机清理捕获目录失败：" + temporary, e); }
    }
}
