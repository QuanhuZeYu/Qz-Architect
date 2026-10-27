package club.heiqi.qz_architect.platform.forge;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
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
import club.heiqi.qz_architect.storage.binary.BodyWriter;
import club.heiqi.qz_architect.storage.png.CardValidator;
import club.heiqi.qz_architect.storage.png.PngCardReader;

/** 单人宿主裁决；后台只处理不可变输入与文件，世界捕获和创造复原都由宿主调度。 */
public final class ServerRuntime implements SingleplayerSession.Backend {
    public static final Logger LOG = LogManager.getLogger("QzArchitect");
    private final MinecraftServer server;
    private final Thread host = Thread.currentThread();
    private final BooleanSupplier privateSingleplayer;
    private final Path cards, temporary;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "qz-architect-singleplayer"); thread.setDaemon(false); return thread;
    });
    // 配置不排在大蓝图的准备/读写后面，关闭探针只等待自身的小文件保存。
    private final ExecutorService settingsExecutor=new java.util.concurrent.ThreadPoolExecutor(1,1,0,java.util.concurrent.TimeUnit.MILLISECONDS,
        new java.util.concurrent.ArrayBlockingQueue<>(1),runnable -> {Thread thread=new Thread(runnable,"qz-architect-settings");thread.setDaemon(true);return thread;});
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
        restores = new CreativeRestoreService(server, session, this::owner, executor, scheduler, snapshotBudget);
        materialDemands = new MaterialDemandService(temporary.resolve("material-demand"), executor, this::post, () -> !closed);
        GregTechCaptureAdapter.register(adapter.registry());
        FMLCommonHandler.instance().bus().register(driver);
        executor.execute(() -> {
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
    private void post(Runnable action) { if (!closed) messages.add(action); }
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
        // 配置也可从主菜单保存，开发延迟随统一开关清零，不依赖旧会话的保存回执。
        if (!ArchitectDiagnostics.debugEnabled()) backgroundDelayMillis=0;
        Runnable message;
        while (System.nanoTime() < deadline && available() && (message = messages.poll()) != null) message.run();
        if (!closed && capturesDirty.getAndSet(false)) publishCaptures();
        if (!closed) restores.pump();
    }
    private void publishCaptures() {
        host();
        if (closed) return;
        List<CaptureStatus> changed = null;
        int index = 0;
        for (CaptureJob job : jobs.values()) {
            CaptureStatus previous = index < captureSnapshot.size() ? captureSnapshot.get(index) : null;
            // 工具快照只携带用户可处理的失败原因；完整额度与批次诊断仍由开发入口读取。
            String detail = job.failureMessage();
            boolean same = previous != null && previous.id.equals(job.request.id)
                && java.util.Objects.equals(previous.name, job.request.name) && previous.state == job.state()
                && previous.detail.equals(detail) && java.util.Objects.equals(previous.content, job.identity());
            if (!same && changed == null) {
                changed = new ArrayList<>(jobs.size());
                changed.addAll(captureSnapshot.subList(0, index));
            }
            if (changed != null) changed.add(same ? previous : new CaptureStatus(job.request.id, job.request.name,
                job.state(), detail, job.identity()));
            index++;
        }
        // 完成后详情不变时保留快照身份，避免客户端每 tick 重建页面。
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
        executor.execute(() -> {
            Outcome<LibraryPage> result;
            try { result = Outcome.ok(catalog.readPage(search, cursor)); }
            catch (IOException | RuntimeException e) {
                LOG.error("单人蓝图库页读取失败 query=" + search + " cursor=" + cursor, e);
                result = Outcome.failed("蓝图库页读取失败：" + e.getMessage());
            }
            Outcome<LibraryPage> fixed = result; post(() -> reply.accept(fixed));
        });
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
            for(InstanceFacts facts:instances)if(facts.content.id.equals(content.id)&&restores.running(facts.id)){
                try{reply.accept(Outcome.failed("请先停止引用该蓝图的复原作业再重命名"));}finally{nextMutation();}return;
            }
            executor.execute(() -> {
            Outcome<BlueprintIdentity> result;
            try { result=Outcome.ok(management.rename(content,fixed)); materialDemands.invalidate(content.id); }
            catch(IOException | RuntimeException error){LOG.error("蓝图重命名失败 card="+content.id,error);result=Outcome.failed("蓝图重命名失败："+error.getMessage());}
            Outcome<BlueprintIdentity> fixedResult=result;
            post(() -> {try{reply.accept(fixedResult);}finally{nextMutation();}});
        });});
    }
    @Override public void deleteBlueprint(BlueprintIdentity content, Consumer<Outcome<UUID>> reply) {
        requireReady();
        if(content==null)throw new IllegalArgumentException("未选择蓝图");
        mutate(() -> {
            for(InstanceFacts facts:instances)if(facts.content.id.equals(content.id)) {
                try{reply.accept(Outcome.failed("当前世界仍有实例引用该蓝图，请先移除实例"));}finally{nextMutation();}return;
            }
            executor.execute(() -> {
                Outcome<UUID> result;
                try {
                    management.delete(content);materialDemands.invalidate(content.id);result=Outcome.ok(content.id);
                }catch(IOException | RuntimeException error){LOG.error("删除蓝图失败 card="+content.id,error);result=Outcome.failed("删除蓝图失败："+error.getMessage());}
                Outcome<UUID> fixed=result;
                post(() -> {try{reply.accept(fixed);}finally{nextMutation();}});
            });
        });
    }
    @Override public void configureConstruction(UUID id, club.heiqi.qz_architect.core.construction.ConstructionConfig config, Consumer<Outcome<UUID>> reply) {
        requireReady(); java.util.Objects.requireNonNull(config);
        mutate(() -> {
            try {
                InstanceFacts facts=instance(id);authorize(facts);
                if(restores.running(id)||constructionBusy(facts))throw new IllegalArgumentException("请先停止实例建造再修改顺序");
                List<InstanceFacts> candidate=new ArrayList<>(instances);
                candidate.set(candidate.indexOf(facts),facts.construction(config,facts.buildOn,facts.buildStopping,facts.containerLocked,facts.round,facts.resultRevision,facts.discoveredRows,facts.completedRows,facts.buildProblem));
                save(candidate,id,reply);
            }catch(IllegalArgumentException error){try{reply.accept(Outcome.failed(error.getMessage()));}finally{nextMutation();}}
        });
    }
    private static boolean constructionBusy(InstanceFacts facts) {
        return facts.buildOn||facts.buildStopping||facts.containerLocked||facts.scan==InstanceFacts.Scan.RUNNING||facts.scan==InstanceFacts.Scan.STOPPING;
    }
    private void authorize(InstanceFacts facts) {
        EntityPlayerMP player=owner();
        if(!facts.owner.equals(player.getUniqueID())||facts.dimension!=player.dimension)throw new IllegalArgumentException("请在实例所在维度操作自己的实例");
    }
    @Override public void configureDiagnostics(boolean debug, boolean efficiency, Consumer<Outcome<UUID>> reply) {
        requireReady(); owner();
        try { settingsExecutor.execute(() -> {
            Outcome<UUID> result;
            try{ArchitectDiagnostics.save(debug,efficiency,()->!closed);result=Outcome.ok(null);}
            catch(IOException | RuntimeException error){LOG.error("诊断配置保存失败",error);result=Outcome.failed("诊断配置保存失败："+error.getMessage());}
            Outcome<UUID> fixed=result;
            post(() -> {if(fixed.success()&&!debug)backgroundDelayMillis=0;reply.accept(fixed);});
        }); } catch(java.util.concurrent.RejectedExecutionException busy) { reply.accept(Outcome.failed("诊断配置正在保存，请稍后重试")); }
    }

    // 每次变更持有队首直到保存结果回宿主；下一候选只能基于已成功发布的事实生成。
    private void mutate(Runnable action) {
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
        executor.execute(() -> {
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
        });
    }
    @Override public void place(BlueprintIdentity content, int dimension, long[] target, double[] look,
                                Consumer<Outcome<InstanceFacts>> reply) {
        requireReady(); point(target);
        if (content == null || content.id == null || look == null || look.length != 3) throw new IllegalArgumentException("放置参数无效");
        long[] fixedTarget = target.clone(); double[] fixedLook = look.clone();
        EntityPlayerMP player = owner(); UUID owner = player.getUniqueID();
        InstanceFacts.Type type = player.capabilities.isCreativeMode ? InstanceFacts.Type.CREATIVE : InstanceFacts.Type.SURVIVAL;
        mutate(() -> executor.execute(() -> {
            try {
                Path file = library.file(content.id);
                if (!CardValidator.validate(file).equals(content)) throw new IOException("蓝图 UUID 或本体哈希已变化");
                PngCardReader.Summary summary = PngCardReader.summary(file);
                if (!summary.identity.equals(content)) throw new IOException("蓝图摘要与已验证身份不一致");
                post(() -> {
                    try {
                        WorldServer world = world(dimension);
                        long[] anchor = WorldInteraction.placementAnchor(summary.sizeX, summary.sizeY, summary.sizeZ, fixedTarget, fixedLook);
                        SpatialTransform transform = SpatialTransform.identity(summary.sizeX, summary.sizeY, summary.sizeZ)
                            .move(anchor[0], anchor[1], anchor[2]);
                        long[] min = transform.cell(0, 0, 0);
                        long[] max = transform.cell(summary.sizeX - 1, summary.sizeY - 1, summary.sizeZ - 1);
                        bounds(world, min[0], min[1], min[2]); bounds(world, max[0], max[1], max[2]);
                        InstanceFacts facts = new InstanceFacts(UUID.randomUUID(), owner, content, dimension,
                            summary.sizeX, summary.sizeY, summary.sizeZ, 1, type, InstanceFacts.Phase.ADJUSTING,
                            InstanceFacts.Scan.NOT_REQUESTED, transform, InstanceFacts.Display.TERRAIN, 0.5f, null);
                        List<InstanceFacts> candidate = new ArrayList<>(instances); candidate.add(facts);
                        save(candidate, facts, reply);
                    } catch (IllegalArgumentException | ArithmeticException e) {
                        try { reply.accept(Outcome.failed("放置失败：" + e.getMessage())); } finally { nextMutation(); }
                    }
                });
            } catch (IOException | RuntimeException e) {
                LOG.error("单人放置校验失败 card=" + content.id, e);
                post(() -> { try { reply.accept(Outcome.failed("蓝图完整校验失败：" + e.getMessage())); } finally { nextMutation(); } });
            }
        }));
    }
    @Override public void move(UUID id, long expectedRevision, long[] anchor, Consumer<Outcome<UUID>> reply) {
        requireReady(); point(anchor);
        long[] target=anchor.clone();
        mutate(() -> {
            try {
                InstanceFacts facts=instance(id);authorize(facts);
                // 以队首事实裁决来源版本，覆盖客户端检查之后和异步保存排队期间的变化。
                if(facts.revision!=expectedRevision)throw new IllegalArgumentException("实例已变化，请重新调整位置");
                if(restores.running(id)||constructionBusy(facts))throw new IllegalArgumentException("请先停止该实例的建造作业再调整位置");
                SpatialTransform transform=facts.transform.move(target[0],target[1],target[2]);
                WorldServer world=world(facts.dimension);
                long[] first=transform.cell(0,0,0),last=transform.cell(facts.sizeX-1,facts.sizeY-1,facts.sizeZ-1);
                bounds(world,first[0],first[1],first[2]);bounds(world,last[0],last[1],last[2]);
                boolean same=true;
                for(SpatialTransform.Axis axis:SpatialTransform.Axis.values())if(facts.transform.anchor(axis)!=target[axis.ordinal()])same=false;
                if(same){try{reply.accept(Outcome.ok(id));}finally{nextMutation();}return;}
                List<InstanceFacts> candidate=new ArrayList<>(instances);
                candidate.set(candidate.indexOf(facts),facts.move(target[0],target[1],target[2]));
                save(candidate,id,result -> {
                    if(result.success())restores.removed(id);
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
                if(restores.running(instance)||constructionBusy(facts))throw new IllegalArgumentException("请先停止该实例的建造作业");
                List<InstanceFacts> candidate=new ArrayList<>(instances);candidate.remove(facts);
                save(candidate,instance,result -> {
                    if(result.success())restores.removed(instance);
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
        // 未发布的删除候选不能与覆盖作业交错；保存回执之后再允许开始。
        if (changing) throw new IllegalArgumentException("实例正在保存，请稍后重试");
        restores.restore(instance(id), library);
        reply.accept(Outcome.ok(id));
    }
    @Override public void stopRestore(UUID id, Consumer<Outcome<UUID>> reply) {
        requireReady(); restores.stop(instance(id)); reply.accept(Outcome.ok(id));
    }

    public BlueprintLibrary library() { requireReady(); return library; }
    public CaptureJob job(UUID id) { requireReady(); return jobs.get(id); }
    public CaptureJob capture(WorldServer world, CaptureRequest request) throws IOException {
        requireReady();
        // 先公开前一轮终态，再移除旧作业；合并通知不能让新捕获抢先覆盖未发布的完成事实。
        if(capturesDirty.getAndSet(false))publishCaptures();
        jobs.entrySet().removeIf(entry -> entry.getValue().terminal());
        Path directory = temporary.resolve(request.id.toString());
        CaptureJob job = new CaptureJob(request, new ForgeCaptureSource(world, request), (batch, assembler) -> {
            int delay = backgroundDelayMillis;
            if (delay != 0) try { Thread.sleep(delay); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IOException("后台开发延迟被中断", e); }
            adapter.accept(batch, assembler);
        }, () -> {
            Files.createDirectories(directory);
            return new BodyWriter(directory, request.sizeX(), request.sizeY(), request.sizeZ());
        }, library, directory, executor, scheduler, snapshotBudget, (changed, failure) -> {
            if (failure != null) LOG.error("捕获回调失败：" + changed.request.id, failure);
            // 普通状态通知合并标脏；创建和清理边界显式发布，不为每个通知重复扫描作业。
            capturesDirty.set(true);
        });
        jobs.put(request.id, job); scheduler.add(job); publishCaptures();
        return job;
    }
    public void inspect(Path file, String[] args, net.minecraft.command.ICommandSender sender) {
        requireReady(); String[] fixed = args.clone();
        executor.execute(() -> {
            String result;
            try { result = club.heiqi.qz_architect.platform.forge.dev.CardInspectCommand.inspect(file, fixed); }
            catch (IOException | RuntimeException e) { LOG.error("卡片检查失败：" + file, e); result = "卡片检查失败：" + e.getMessage(); }
            String message = result; post(() -> sender.addChatMessage(new net.minecraft.util.ChatComponentText(message)));
        });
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
        closed = true; session.close(); store.close(); management.close(); messages.clear(); mutations.clear();
        restores.close(); materialDemands.close();
        FMLCommonHandler.instance().bus().unregister(driver);
        for (CaptureJob job : jobs.values()) {
            try { job.stop(); } catch (IOException | RuntimeException e) { LOG.error("停机清理捕获失败：" + job.request.id, e); }
        }
        // 尾任务只清理本 Runtime 的 UUID 临时目录，绝不再次保存实例或接触新世界目录。
        executor.execute(() -> {
            try { CaptureJob.deleteTemporary(temporary); }
            catch (IOException | RuntimeException e) { LOG.error("停机清理捕获目录失败：" + temporary, e); }
        });
        executor.shutdown(); settingsExecutor.shutdown();
    }
}
