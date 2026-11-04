package club.heiqi.qz_architect.client;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.IReloadableResourceManager;
import net.minecraft.client.resources.IResourceManagerReloadListener;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.util.ChatComponentText;
import net.minecraftforge.client.event.RenderWorldLastEvent;
import net.minecraftforge.common.MinecraftForge;

import club.heiqi.qz_architect.core.library.SharedContentAccess;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.core.tool.SingleplayerSession.Outcome;
import club.heiqi.qz_architect.platform.forge.ArchitectDiagnostics;
import club.heiqi.uilib.ui.reactive.ReactiveDomain;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import cpw.mods.fml.common.network.FMLNetworkEvent;

/** 客户端输入/准备/绘制装配。预览与配置各有有界工作者，平台材质与 GL 工作回客户端线程。 */
public final class ClientRuntime {

    private club.heiqi.qz_architect.core.tool.SingleplayerSession singleplayer;
    private final ToolController toolController = new ToolController(this);
    private final Map<java.util.UUID, Integer> worldPreviews = new LinkedHashMap<>();
    private final List<PreviewSession> visiblePreviews = new ArrayList<>();
    private List<club.heiqi.qz_architect.core.instance.InstanceFacts> instanceSnapshot = java.util.Collections
        .emptyList();
    private boolean worldDirty = true;
    private ClientInstanceWorkspace workspace;
    private PlacementAssist placementAssist;

    public ClientInstanceWorkspace workspace() {
        return workspace;
    }

    PreviewSession instancePreview(java.util.UUID instance) {
        Integer id = worldPreviews.get(instance);
        return id == null ? null : sessions.get(id);
    }
    private int worldDimension = Integer.MIN_VALUE;
    private long worldX = Long.MIN_VALUE, worldY, worldZ;
    private long nextContentPoll;
    private boolean pollingContent;

    public club.heiqi.qz_architect.core.tool.SingleplayerSession session() {
        return singleplayer;
    }

    public ToolController toolController() {
        return toolController;
    }

    /** 后台回执入队，UI 状态与节点由客户端状态域更新。 */
    public void post(Runnable action) {
        returned.add(action);
    }

    public ReadableSignal<Boolean> diagnosticsSaving() {
        return diagnosticsSaving;
    }

    /** 游戏级配置独立保存；后台写入配置事实源，回执在客户端域释放全局在途状态。 */
    public void configureDiagnostics(boolean debug, boolean efficiency, Consumer<Outcome<Void>> reply) {
        java.util.Objects.requireNonNull(reply, "诊断配置回执");
        if (diagnosticsSaving.get()) throw new IllegalStateException("诊断配置正在保存，请稍后重试");
        diagnosticsSaving.set(true);
        try {
            settingsWorker.execute(() -> {
                Outcome<Void> result;
                try {
                    ArchitectDiagnostics.save(debug, efficiency, () -> true);
                    result = Outcome.ok(null);
                } catch (IOException | RuntimeException error) {
                    org.apache.logging.log4j.LogManager.getLogger("Qz-Architect")
                        .error("诊断配置保存失败", error);
                    result = Outcome.failed(
                        error.getMessage() == null ? error.getClass()
                            .getSimpleName() : error.getMessage());
                }
                Outcome<Void> fixed = result;
                post(() -> {
                    diagnosticsSaving.set(false);
                    reply.accept(fixed);
                });
            });
        } catch (RejectedExecutionException error) {
            diagnosticsSaving.set(false);
            throw new IllegalStateException("后台工作队列繁忙，请稍后重试", error);
        }
    }

    private void clearWorldPreviews() {
        for (Integer id : new ArrayList<>(worldPreviews.values())) close(id);
        worldPreviews.clear();
        instanceSnapshot = java.util.Collections.emptyList();
        worldDimension = Integer.MIN_VALUE;
        worldDirty = true;
    }

    private void reconcileWorldPreviews(Minecraft mc) {
        club.heiqi.qz_architect.core.tool.SingleplayerSession available = mc.theWorld != null && mc.thePlayer != null
            && mc.isSingleplayer() ? club.heiqi.qz_architect.QzArchitect.proxy.session() : null;
        if (available != null && !available.active()) available = null;
        if (available != singleplayer) {
            clearWorldPreviews();
            closeAll();
            toolController.disconnected();
            singleplayer = available;
        }
        workspace.update(singleplayer, mc.theWorld, mc.thePlayer, mc.thePlayer == null ? Integer.MIN_VALUE : mc.thePlayer.dimension);
        if (singleplayer == null || !singleplayer.ready()) return;
        if (worldDimension != mc.thePlayer.dimension) {
            clearWorldPreviews();
            worldDimension = mc.thePlayer.dimension;
        }
        List<club.heiqi.qz_architect.core.instance.InstanceFacts> facts = singleplayer.instances();
        if (facts != instanceSnapshot) {
            instanceSnapshot = facts;
            worldDirty = true;
        }
        long x = (long) Math.floor(mc.thePlayer.posX), y = (long) Math.floor(mc.thePlayer.posY),
            z = (long) Math.floor(mc.thePlayer.posZ);
        if (x != worldX || y != worldY || z != worldZ) {
            worldX = x;
            worldY = y;
            worldZ = z;
            worldDirty = true;
        }
        if (!worldDirty) return;
        worldDirty = false;
        Map<java.util.UUID, club.heiqi.qz_architect.core.instance.InstanceFacts> visible = new LinkedHashMap<>();
        for (club.heiqi.qz_architect.core.instance.InstanceFacts fact : facts) {
            InstanceView view = workspace.view(fact.id);
            if (fact.dimension == worldDimension && fact.contentAvailable() && view != null && view.enabled && view.opacity > 0
                && (toolController.moving(fact.id) || PreviewSession.distanceSquared(
                    fact.transform,
                    fact.sizeX,
                    fact.sizeY,
                    fact.sizeZ,
                    mc.thePlayer.posX,
                    mc.thePlayer.posY,
                    mc.thePlayer.posZ) <= distance * distance))
                visible.put(fact.id, fact);
        }
        for (java.util.UUID id : new ArrayList<>(worldPreviews.keySet())) {
            Integer preview = worldPreviews.get(id);
            PreviewSession current = sessions.get(preview);
            club.heiqi.qz_architect.core.instance.InstanceFacts fact = visible.get(id);
            if (fact == null || current == null || !fact.content.equals(current.expectedContent)) {
                worldPreviews.remove(id);
                close(preview);
            }
        }
        for (club.heiqi.qz_architect.core.instance.InstanceFacts fact : visible.values()) {
            if (worldPreviews.containsKey(fact.id)) {
                PreviewSession preview = sessions.get(worldPreviews.get(fact.id));
                preview.construction = fact.construction;
                preview.configureView(workspace.view(fact.id));
                previewTransform(fact.id, toolController.moveTransform(fact.id, fact.transform));
                continue;
            }
            PreviewSession preview = new PreviewSession(++nextId, fact.dimension);
            preview.source = singleplayer.cardFile(fact.content);
            preview.expectedContent = fact.content;
            preview.sx = fact.sizeX;
            preview.sy = fact.sizeY;
            preview.sz = fact.sizeZ;
            preview.transform = toolController.moveTransform(fact.id, fact.transform);
            preview.configureView(workspace.view(fact.id));
            preview.instance = fact.id;
            preview.construction = fact.construction;
            sessions.put(preview.id, preview);
            worldPreviews.put(fact.id, preview.id);
        }
    }

    /** 更新本地预览变换；平移复用网格，姿态变化由预览会话使模型失效，实例事实归服务器。 */
    void previewTransform(java.util.UUID instance, SpatialTransform transform) {
        Integer id = worldPreviews.get(instance);
        PreviewSession preview = id == null ? null : sessions.get(id);
        if (preview != null) preview.transform = transform;
    }

    double[] grabPoint(java.util.UUID instance, net.minecraft.util.Vec3 eye, net.minecraft.util.Vec3 look) {
        Integer id = worldPreviews.get(instance);
        PreviewSession preview = id == null ? null : sessions.get(id);
        return preview == null ? null : PreviewPicking.cell(preview, eye, look);
    }

    @SubscribeEvent(priority = cpw.mods.fml.common.eventhandler.EventPriority.LOWEST, receiveCanceled = true)
    public void moveMouse(net.minecraftforge.client.event.MouseEvent event) {
        // 先观察本方释放，再仅接纳未取消的新输入；同步进入状态域决定消费，避免跨域读 Signal。
        uiDomain.execute(() -> handleMouse(event));
    }

    private void handleMouse(net.minecraftforge.client.event.MouseEvent event) {
        // 释放先于取消状态与滚轮早退归还本方按下；上游取消仍阻止一切新输入接纳。
        if (event.button >= 0 && !event.buttonstate && placementAssist.mouseInput(event.button, false)) {
            event.setCanceled(true);
        }
        if (event.isCanceled()) return;
        if (event.dwheel != 0 && toolController.moveScroll(event.dwheel)) {
            event.setCanceled(true);
            return;
        }
        if (event.button == 1 && event.buttonstate && toolController.moveSubmit()) {
            event.setCanceled(true);
            return;
        }
        if (event.button >= 0 && event.buttonstate && placementAssist.mouseInput(event.button, true)) event.setCanceled(true);
    }

    @SubscribeEvent(priority = cpw.mods.fml.common.eventhandler.EventPriority.LOWEST)
    public void assistKey(cpw.mods.fml.common.gameevent.InputEvent.KeyInputEvent event) {
        // 键盘保留原版 KeyBinding 接纳后的入口，与 Forge 鼠标共用按下归属和单次意图生命周期。
        uiDomain.execute(placementAssist::keyInput);
    }

    @SubscribeEvent
    public void moveScreen(net.minecraftforge.client.event.GuiOpenEvent event) {
        if (event.gui != null) uiDomain.execute(() -> {
            toolController.cancelMove();
            placementAssist.cancel();
        });
    }

    /** 文件事件与 stamp 校验由后台处理，回执在客户端帧释放查询状态。 */
    private void pollContentChanges() {
        long now = System.nanoTime();
        if (pollingContent || now < nextContentPoll) return;
        pollingContent = true;
        nextContentPoll = now + 250_000_000L;
        try {
            worker.execute(() -> {
                try {
                    content.pollChanges();
                } finally {
                    returned.add(() -> pollingContent = false);
                }
            });
        } catch (RejectedExecutionException error) {
            pollingContent = false;
        }
    }

    private final SharedContentAccess content;
    private final ThreadPoolExecutor worker;
    // 配置保存使用独立队列，及时响应关闭探针；守护工作者随客户端进程结束。
    private final ThreadPoolExecutor settingsWorker = new ThreadPoolExecutor(
        1,
        1,
        0,
        TimeUnit.MILLISECONDS,
        new ArrayBlockingQueue<>(1),
        r -> {
            Thread thread = new Thread(r, "Qz-Architect settings writer");
            thread.setDaemon(true);
            return thread;
        });
    private final ConcurrentLinkedQueue<Runnable> returned = new ConcurrentLinkedQueue<>();
    private final Map<Integer, PreviewSession> sessions = new LinkedHashMap<>();
    private final PreviewPlanner planner = new PreviewPlanner();
    private final PreviewBackend backend = new PreviewBackend();
    private final ReactiveDomain uiDomain = ReactiveDomain.direct();
    private club.heiqi.uilib.ui.reactive.Signal<Integer> resourceRevision;
    private club.heiqi.uilib.ui.reactive.Signal<Integer> previewRevision;
    private Signal<Boolean> diagnosticsSaving;
    private long appearanceRevision;
    private final IResourceManagerReloadListener reload = manager -> returned.add(() -> {
        resourceRevision.set(resourceRevision.get() + 1);
        invalidatePreviews();
    });

    /** stitch 完成后再淘汰旧 UV；资源 reload 的通知可能早于图集重排。 */
    @SubscribeEvent
    public void texturesStitched(net.minecraftforge.client.event.TextureStitchEvent.Post event) {
        if (event.map.getTextureType() == 0) invalidatePreviews();
    }

    private void invalidatePreviews() {
        for (PreviewSession preview : sessions.values()) preview.invalidate();
    }

    /** 注册版本是变化信号；每个客户端机会只比较标量，变化时统一释放旧网格。 */
    private void refreshAppearanceCapabilities() {
        club.heiqi.qz_architect.client.appearance.MalisisDoorsResources.publish();
        long revision = backend.appearanceRevision();
        if (revision == appearanceRevision) return;
        appearanceRevision = revision;
        invalidatePreviews();
    }

    public club.heiqi.uilib.ui.reactive.ReadableSignal<Integer> resourcesRevision() {
        return resourceRevision;
    }

    public club.heiqi.uilib.ui.reactive.ReadableSignal<Integer> previewRevision() {
        return previewRevision;
    }

    public String previewProblem(java.util.UUID instance) {
        previewRevision.get();
        Integer id = worldPreviews.get(instance);
        PreviewSession preview = id == null ? null : sessions.get(id);
        if (preview == null) return "";
        if (preview.failed) return preview.status;
        StringBuilder text = new StringBuilder();
        if (preview.workset.limited()) text.append("图形工作集已达容量，已保留近处结果");
        java.util.Set<String> seen = new java.util.LinkedHashSet<>();
        for (PreviewBackend.Mesh mesh : preview.meshes.values())
            for (PreviewBackend.Problem issue : mesh.reasons.values()) {
                String line = issue.identity + "：" + issue.reason;
                if (!seen.add(line)) continue;
                if (text.length() > 0) text.append("\n");
                text.append(line);
                if (seen.size() >= 3) return text.toString();
            }
        return text.toString();
    }

    public boolean previewFailed(java.util.UUID instance) {
        previewRevision.get();
        Integer id = worldPreviews.get(instance);
        PreviewSession preview = id == null ? null : sessions.get(id);
        return preview != null && preview.failed;
    }

    private void previewChanged() {
        previewRevision.set(previewRevision.get() + 1);
    }

    public void retryPreview(java.util.UUID instance) {
        if (singleplayer == null || !singleplayer.ready()) throw new IllegalStateException("单人会话已关闭");
        Integer id = worldPreviews.get(instance);
        PreviewSession preview = id == null ? null : sessions.get(id);
        if (preview == null || preview.closed) return;
        preview.invalidate();
        if (preview.lease != null) {
            retireLease(preview.lease);
            preview.lease = null;
        }
        preview.failed = false;
        preview.status = "等待准备";
        previewRevision.set(previewRevision.get() + 1);
    }

    private void previewFailed(PreviewSession preview, String reason) {
        preview.failed = true;
        preview.status = reason;
        previewRevision.set(previewRevision.get() + 1);
        tell("预览 " + preview.id + " " + reason);
    }

    private final ConcurrentLinkedQueue<Runnable> uiActions = new ConcurrentLinkedQueue<>();

    public ReactiveDomain uiDomain() {
        return uiDomain;
    }

    /** 延后切页，保持原开页资格核验，并让输入事件先完成自身结算。 */
    public void enqueueUi(Runnable action) {
        uiActions.add(action);
    }

    private int nextId, roundRobin;
    private boolean cacheClearPending;
    private PreviewPreparation preparation;
    private static final int ACQUIRE_LIMIT = 16;
    // 新租约受在途上限与关闭积压背压；可见用途独立保留，关闭积压来自既有租约和已提交任务。
    private int acquiringLeases, retiringLeaseCount;
    private boolean closingLeases;
    private final java.util.ArrayDeque<SharedContentAccess.Lease> retiringLeases = new java.util.ArrayDeque<>();
    // 全客户端共享几何容量；各活跃用途公平分配，避免每个实例各自无限扩容。
    private static final int RESIDENT_SECTIONS = 256, RESIDENT_FACES = 262144;
    private double distance = 96;
    private long budgetNanos = 2_000_000;
    public final Path imports;

    public ClientRuntime(Path directory) throws IOException {
        club.heiqi.qz_architect.client.appearance.VanillaBlockAppearance.installTextures();
        uiDomain.execute(() -> {
            resourceRevision = uiDomain.signal(0);
            previewRevision = uiDomain.signal(0);
            diagnosticsSaving = uiDomain.signal(false);
            workspace = new ClientInstanceWorkspace(uiDomain, () -> worldDirty = true);
        });
        Files.createDirectories(directory);
        imports = directory.resolve("qz-architect/imports");
        Files.createDirectories(imports);
        content = new SharedContentAccess(directory.resolve("qz-architect/cards"));
        worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(16), r -> {
            Thread thread = new Thread(r, "Qz-Architect preview reader");
            thread.setDaemon(true);
            return thread;
        });
        preparation = new PreviewPreparation(
            worker,
            this::post,
            planner,
            backend,
            this::previewFailed,
            this::previewChanged);
        placementAssist = new PlacementAssist(this, worker);
        appearanceRevision = backend.appearanceRevision();
        club.heiqi.qz_architect.client.ui.ToolText.install(resourcesRevision());
        ((IReloadableResourceManager) Minecraft.getMinecraft()
            .getResourceManager()).registerReloadListener(reload);
        MinecraftForge.EVENT_BUS.register(this);
        FMLCommonHandler.instance()
            .bus()
            .register(this);
    }

    public int open(Path file) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.theWorld == null || mc.thePlayer == null) throw new IllegalStateException("需要进入客户端世界");
        if (sessions.size() >= 16) throw new IllegalStateException("开发会话上限16，请先关闭会话");
        PreviewSession s = new PreviewSession(++nextId, mc.thePlayer.dimension);
        s.source = file.toAbsolutePath()
            .normalize();
        sessions.put(s.id, s);
        long x = (long) Math.floor(mc.thePlayer.posX), y = (long) Math.floor(mc.thePlayer.posY),
            z = (long) Math.floor(mc.thePlayer.posZ);
        s.openingAnchor = new long[] { x, y, z };
        acquire(s, x, y, z);
        return s.id;
    }

    private void acquire(PreviewSession s, long x, long y, long z) {
        if (s.opening || acquiringLeases >= ACQUIRE_LIMIT || retiringLeaseCount != 0) return;
        s.opening = true;
        acquiringLeases++;
        Path acquiredSource = s.source;
        try {
            worker.execute(() -> {
                SharedContentAccess.Lease lease = null;
                try {
                    lease = content.acquire(acquiredSource);
                    long[] size = lease.read(r -> new long[] { r.sizeX(), r.sizeY(), r.sizeZ() });
                    if (s.expectedContent != null && (!s.expectedContent.equals(lease.identity()) || size[0] != s.sx
                        || size[1] != s.sy
                        || size[2] != s.sz)) throw new IOException("本体身份或尺寸与实例事实不一致");
                    SharedContentAccess.Lease result = lease;
                    lease = null;
                    returned.add(() -> {
                        acquiringLeases--;
                        s.opening = false;
                        // 文件租约归用途与来源路径所有，mode/reload 改变外观代次后仍可接收同一来源的租约。
                        if (s.closed || sessions.get(s.id) != s || !acquiredSource.equals(s.source)) {
                            retireLease(result);
                            return;
                        }
                        if (!result.valid()) {
                            retireLease(result);
                            previewFailed(s, "取得期间文件变化，请在蓝图浏览器重新读取预览");
                            return;
                        }
                        if (s.transform == null) s.opened(result, size, x, y, z);
                        else {
                            s.lease = result;
                            s.status = "局部准备中";
                        }
                        debugTell(
                            "预览 " + s.id + "：" + result.identity() + "，范围 " + size[0] + "×" + size[1] + "×" + size[2]);
                    });
                } catch (Exception e) {
                    if (lease != null) {
                        closeLeaseNow(lease);
                        lease = null;
                    }
                    String reason = e.getMessage();
                    org.apache.logging.log4j.LogManager.getLogger("Qz-Architect")
                        .error("预览本体打开失败 session=" + s.id + " source=" + acquiredSource, e);
                    returned.add(() -> {
                        acquiringLeases--;
                        s.opening = false;
                        if (!s.closed && sessions.get(s.id) == s) previewFailed(s, "失败：" + reason);
                    });
                } finally {
                    if (lease != null) closeLeaseNow(lease);
                }
            });
        } catch (RejectedExecutionException e) {
            acquiringLeases--;
            s.opening = false;
            s.status = "等待准备";
        }
    }

    public PreviewSession session(int id) {
        PreviewSession s = sessions.get(id);
        if (s == null) throw new IllegalArgumentException("不存在的预览会话");
        return s;
    }

    public void close(int id) {
        worldDirty = true;
        PreviewSession s = sessions.remove(id);
        if (s != null) {
            visiblePreviews.remove(s);
            s.closed = true;
            s.invalidate();
            if (s.lease != null) {
                retireLease(s.lease);
                s.lease = null;
            }
            preparation.discardObsolete();
        }
        if (sessions.isEmpty()) {
            backend.close();
            cacheClearPending = true;
            submitCacheClear();
        }
    }

    private void closeAll() {
        for (Integer id : new ArrayList<>(sessions.keySet())) close(id);
        preparation.discardObsolete();
    }

    private void submitCacheClear() {
        if (!cacheClearPending) return;
        try {
            worker.execute(planner::clear);
            cacheClearPending = false;
        } catch (RejectedExecutionException e) {/* 保留清理需求，下个客户端帧重新提交后台缓存清理。 */}
    }

    public void configureDistance(double value) {
        if (!Double.isFinite(value) || value <= 0 || value > 512) throw new IllegalArgumentException("展示距离需在(0,512]内");
        distance = value;
        worldDirty = true;
    }

    public void configureBudget(double ms) {
        if (!Double.isFinite(ms) || ms <= 0 || ms > 50) throw new IllegalArgumentException("准备预算需在(0,50]毫秒内");
        budgetNanos = (long) (ms * 1_000_000);
    }

    @SubscribeEvent
    public void disconnect(FMLNetworkEvent.ClientDisconnectionFromServerEvent event) {
        returned.add(() -> {
            clearWorldPreviews();
            closeAll();
            singleplayer = null;
            workspace.update(null, null, null, Integer.MIN_VALUE);
            placementAssist.cancel();
            toolController.disconnected();
            backend.clearSelection();
        });
    }

    @SubscribeEvent
    public void tick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        // 切屏位于状态域外：旧页 close 的顶层清理必须完成，才能同步 initGui 取得下一页原生输入桥。
        // 本轮消费起点已有动作；切页或状态回调追加的动作在下一 tick 执行。
        for (int count = uiActions.size(); count > 0; count--) {
            Runnable action = uiActions.poll();
            if (action != null) action.run();
        }
        uiDomain.execute(this::advanceClient);
    }

    private void advanceClient() {
        long deadline = System.nanoTime() + budgetNanos;
        submitLeaseClosures();
        submitCacheClear();
        pollContentChanges();
        Runnable next;
        while (System.nanoTime() < deadline && (next = returned.poll()) != null) next.run();
        refreshAppearanceCapabilities();
        Minecraft mc = Minecraft.getMinecraft();
        reconcileWorldPreviews(mc);
        toolController.tick();
        placementAssist.tick();
        prepareCaptureSelection(mc);
        if (mc.theWorld == null || mc.thePlayer == null) {
            clearWorldPreviews();
            if (!sessions.isEmpty()) closeAll();
            return;
        }
        for (PreviewSession s : new ArrayList<>(sessions.values())) {
            if (s.dimension != mc.thePlayer.dimension) {
                close(s.id);
                continue;
            }
            if (s.lease != null && !s.lease.valid()) {
                s.invalidate();
                retireLease(s.lease);
                s.lease = null;
                // 名称更新会原子替换外层文件；实例身份仍须经后台重新验证，再恢复同一预览。
                if (s.expectedContent != null) {
                    s.failed = false;
                    s.status = "蓝图文件变化，正在重新验证";
                } else previewFailed(s, "蓝图文件已变化，请在蓝图浏览器重新读取预览");
                s.active = false;
                continue;
            }
            s.active = s.distanceSquared(mc.thePlayer.posX, mc.thePlayer.posY, mc.thePlayer.posZ)
                <= distance * distance;
            if (!s.active && s.lease != null) {
                s.invalidate();
                retireLease(s.lease);
                s.lease = null;
                s.status = "展示距离外";
            }
        }
        List<PreviewSession> list = new ArrayList<>(sessions.values());
        int active = 0;
        for (PreviewSession s : list) if (s.active && !s.failed && s.transform != null) active++;
        int index = 0;
        EntityLivingBase eye = mc.renderViewEntity;
        visiblePreviews.clear();
        if (active > 0 && eye != null) for (PreviewSession s : list) if (s.active && !s.failed && s.transform != null) {
            s.transformChanged();
            int slots = RESIDENT_SECTIONS / active + (index++ < RESIDENT_SECTIONS % active ? 1 : 0);
            int previous = s.meshes.size();
            boolean wasLimited = s.workset.limited();
            s.workset.update(
                s,
                backend,
                eye.posX,
                eye.posY,
                eye.posZ,
                eye.rotationYaw,
                eye.rotationPitch,
                Math.min(distance, mc.gameSettings.renderDistanceChunks * 16.0),
                slots,
                RESIDENT_FACES / Math.min(active, RESIDENT_SECTIONS),
                deadline);
            if (slots > 0) visiblePreviews.add(s);
            else if (s.lease != null) {
                retireLease(s.lease);
                s.lease = null;
                s.status = "预览容量已分配给其他用途";
            }
            if (previous != s.meshes.size() || wasLimited != s.workset.limited()) previewChanged();
        }
        preparation.discardObsolete();
        if (System.nanoTime() >= deadline) return;
        if (!list.isEmpty()) java.util.Collections.rotate(list, -Math.floorMod(roundRobin++, list.size()));
        fillPreparation(list, deadline);
        preparation.advance(deadline, () -> {
            // 外观生成期间接收已完成的读取，在当前预算内继续流水。
            Runnable ready;
            while (System.nanoTime() < deadline && (ready = returned.poll()) != null) ready.run();
            fillPreparation(list, deadline);
        });
    }

    private void fillPreparation(List<PreviewSession> list, long deadline) {
        // 在途租约和局部槽位各自背压，在当前预算内按空位补充。
        for (PreviewSession s : list) {
            if (System.nanoTime() >= deadline) break;
            if (s.closed || !s.active
                || s.lease != null
                || s.failed
                || s.opening
                || (s.transform != null && !s.workset.enabled())
                || (s.transform == null && s.openingAnchor == null)) continue;
            if (s.transform == null) acquire(s, s.openingAnchor[0], s.openingAnchor[1], s.openingAnchor[2]);
            else acquire(
                s,
                s.transform.anchor(SpatialTransform.Axis.X),
                s.transform.anchor(SpatialTransform.Axis.Y),
                s.transform.anchor(SpatialTransform.Axis.Z));
        }
        // 每轮每用途先取一个，再轮转填满有限前瞻；后台可与当前外观生成重叠。
        boolean added;
        do {
            added = false;
            for (PreviewSession s : list) {
                if (!preparation.hasRoom() || System.nanoTime() >= deadline) break;
                if (s.closed || !s.active || s.failed || s.lease == null || !s.lease.valid()) continue;
                PreviewPart.Key key = s.nextPart();
                if (key != null) {
                    boolean requested = preparation.request(s, key);
                    s.partRequested();
                    if (requested) added = true;
                }
            }
        } while (added && preparation.hasRoom() && System.nanoTime() < deadline);
        preparation.dispatch();
    }

    private void prepareCaptureSelection(Minecraft mc) {
        EntityLivingBase eye = mc.renderViewEntity;
        if (mc.theWorld == null || mc.thePlayer == null || eye == null) {
            backend.clearSelection();
            return;
        }
        net.minecraft.item.ItemStack held = mc.thePlayer.getHeldItem();
        boolean selecting = held != null
            && held.getItem() == club.heiqi.qz_architect.platform.forge.ArchitectTools.CAPTURE;
        if (!selecting && toolController.captureState() == ToolController.CaptureState.EDITING) {
            backend.clearSelection();
            return;
        }
        club.heiqi.qz_architect.core.capture.CaptureProgress progress = null;
        java.util.UUID captureId = toolController.captureId();
        if (singleplayer != null && captureId != null)
            for (club.heiqi.qz_architect.core.tool.SingleplayerSession.CaptureStatus status : singleplayer.captures())
                if (captureId.equals(status.id)) {
                    progress = status.progress;
                    break;
                }
        // 格网窗口跟随预览配置与宿主可视距离；已处理前缀的区域轮廓保持完整。
        int range = (int) Math.max(16, Math.min(distance, mc.gameSettings.renderDistanceChunks * 16L));
        backend.prepareSelection(toolController.previewSelection(), progress, eye.posX, eye.posY, eye.posZ, range);
    }

    @SubscribeEvent
    public void render(RenderWorldLastEvent event) {
        EntityLivingBase eye = Minecraft.getMinecraft().renderViewEntity;
        if (eye == null) return;
        double t = event.partialTicks;
        backend.selection(
            eye.lastTickPosX + (eye.posX - eye.lastTickPosX) * t,
            eye.lastTickPosY + (eye.posY - eye.lastTickPosY) * t,
            eye.lastTickPosZ + (eye.posZ - eye.lastTickPosZ) * t);
        backend.render(
            visiblePreviews,
            eye.lastTickPosX + (eye.posX - eye.lastTickPosX) * t,
            eye.lastTickPosY + (eye.posY - eye.lastTickPosY) * t,
            eye.lastTickPosZ + (eye.posZ - eye.lastTickPosZ) * t,
            budgetNanos);
    }

    public String inspect(int id) {
        PreviewSession s = session(id);
        return s.id + " "
            + s.status
            + " mode="
            + s.mode
            + " opacity="
            + s.opacity
            + "，"
            + preparation.inspect()
            + "，"
            + backend.inspect();
    }

    private void retireLease(SharedContentAccess.Lease lease) {
        retiringLeases.addLast(lease);
        retiringLeaseCount++;
        submitLeaseClosures();
    }

    private void submitLeaseClosures() {
        if (closingLeases || retiringLeases.isEmpty()) return;
        List<SharedContentAccess.Lease> closing = new ArrayList<>(retiringLeases);
        try {
            worker.execute(() -> {
                try {
                    for (SharedContentAccess.Lease lease : closing) closeLeaseNow(lease);
                } finally {
                    post(() -> {
                        retiringLeaseCount -= closing.size();
                        closingLeases = false;
                        submitLeaseClosures();
                    });
                }
            });
            closingLeases = true;
            retiringLeases.clear();
        } catch (RejectedExecutionException error) {/* 保留租约所有权，下轮重试关闭；关闭回执归还后恢复取得新租约。 */}
    }

    private static void closeLeaseNow(SharedContentAccess.Lease lease) {
        try {
            lease.close();
        } catch (IOException | RuntimeException e) {
            org.apache.logging.log4j.LogManager.getLogger("Qz-Architect")
                .error("关闭蓝图读取失败", e);
        }
    }

    private static void debugTell(String text) {
        if (club.heiqi.qz_architect.platform.forge.ArchitectDiagnostics.debugEnabled()) tell(text);
    }

    static void tell(String text) {
        if (Minecraft.getMinecraft().thePlayer != null)
            Minecraft.getMinecraft().thePlayer.addChatMessage(new ChatComponentText(text));
    }
}
