package club.heiqi.qz_architect.client;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;

import org.lwjgl.input.Keyboard;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.blueprint.capture.DenseBlueprintCellSource;
import club.heiqi.qz_architect.integration.minecraft.MinecraftContentRules;
import club.heiqi.qz_architect.integration.minecraft.MinecraftContributions;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.BlueprintNameRules;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.CellSource;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.client.capture.AtomicBlueprintStore;
import club.heiqi.qz_architect.client.capture.CapturePreview;
import club.heiqi.qz_architect.client.capture.CaptureNoticeSink;
import club.heiqi.qz_architect.client.capture.CapturePreviewSession;
import club.heiqi.qz_architect.client.capture.CaptureRegion;
import club.heiqi.qz_architect.client.capture.CaptureSupplyReadout;
import club.heiqi.qz_architect.client.placement.WorldModeWheelGesture;
import club.heiqi.qz_architect.client.config.QzArchitectClientConfig;
import club.heiqi.qz_architect.client.screen.BlueprintNameScreen;
import club.heiqi.qz_architect.integration.minecraft.MinecraftTileEntityDataAdapter;
import club.heiqi.qz_architect.integration.minecraft.MinecraftWorldCaptureSource;
import club.heiqi.qz_architect.network.BlueprintCaptureNetwork.CaptureCall;
import club.heiqi.qz_architect.network.BlueprintCaptureNetwork;
import club.heiqi.qz_architect.network.BlueprintCaptureProtocol.ResultDetail;
import club.heiqi.qz_architect.network.BlueprintCaptureProtocol.Status;
import club.heiqi.qz_architect.network.BlueprintCaptureProtocol.SupplyProgress;
import club.heiqi.qz_architect.network.BlueprintCaptureProtocol;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.qz_architect.client.ui.ClientState;
import club.heiqi.qz_architect.client.ui.ArchitectClientRuntime;
import cpw.mods.fml.client.registry.ClientRegistry;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.EventPriority;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ChunkProviderClient;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.util.MovingObjectPosition;
import net.minecraft.world.chunk.Chunk;
import net.minecraftforge.client.event.MouseEvent;
import net.minecraftforge.common.MinecraftForge;

/** 客户端选区与捕获生命周期；服务端下载结果的原子保存独立于客户端线程。 */
public final class ClientBlueprintCaptureController {

    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS", Locale.ROOT)
        .withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter DISPLAY_TIME = DateTimeFormatter
        .ofPattern("yyyy-MM-dd HH:mm:ss 'UTC'", Locale.ROOT)
        .withZone(ZoneOffset.UTC);

    /** 单后台写入、最多等待一份；已受理的原子写不因选区取消而中断。空闲后线程自行退出。 */
    private static final ThreadPoolExecutor CAPTURE_SAVE_IO = new ThreadPoolExecutor(
        0, 1, 30L, TimeUnit.SECONDS, new ArrayBlockingQueue<Runnable>(1), runnable -> {
            Thread thread = new Thread(runnable, "Qz-Architect capture saver");
            thread.setDaemon(true);
            return thread;
        });

    private final Minecraft minecraft;
    private HudFocusController hudFocusController;
    /**
     * 唯一的捕获键：按一次设第一角 → 再按进入预览（设第二角）→ 再按保存；潜行 + 同键取消。
     *
     * <p>Q1 裁定「三键合并为一键」：绑定数从 3 降到 1 是冲突面最小的形态。</p>
     *
     * <p><b>默认不绑定</b>（2026-09-16 用户裁定）：GTNH 键位表拥挤，任何默认键都可能与整合包冲突，
     * 交给玩家自己在「选项 → 控制 → Qz Architect」里指定。代价是「装完就有入口」不能靠热键达成，
     * 因此入口由两条不依赖键位的路径兜底：建筑师工具物品（右键，可合成）与进入世界时的一次性提示
     * （见 {@link #announceOnce()}，未绑定时给专门的改键指引）。</p>
     */
    private static final KeyBinding ADVANCE_KEY = new KeyBinding(
        "key.qz_architect.capture.advance",
        Keyboard.KEY_NONE,
        "key.categories.qz_architect");
    private static boolean advanceKeyRegistered;
    /** 队列上限：只排队元数据，16 个足够覆盖一次连续取材；满了拒绝比悄悄丢更清楚。 */
    private static final int MAX_QUEUED_TASKS = 16;
    private final KeyBinding advanceKey = ADVANCE_KEY;
    private boolean closed;
    private String statusKey;
    private Object[] statusArguments = new Object[0];
    private SupplyProgress lastSupplyProgress;
    private final AtomicBlueprintStore store;
    /** 捕获过程状态行（HUD 用）：空串表示没有进行中的选区，HUD 随之隐藏。 */
    private final ClientState<String> statusLine = ClientState.create("");
    private boolean captureHudActive;
    private final ClientState<HudContentModel.State> captureHudState = ClientState.create(HudContentModel.State.RUNNING);
    /**
     * 服务端供给读数行（HUD 用）：空串表示没有读数，HUD 的那一段随之隐藏。
     *
     * <p>与 {@link #statusLine} 分开两条信号，是因为两者的写入者与生命周期都不同：状态行由本控制器
     * 在状态迁移点写，供给读数由服务端每秒推来的观测帧写。合成一条会让「提交后选区已清、下载还没开始」
     * 那段时间（正是最长的供给阶段）没有地方放读数。</p>
     */
    private final ClientState<String> supplyLine = ClientState.create("");

    private WorldClient selectionWorld;
    private int selectionDimension;
    private int firstX;
    private int firstY;
    private int firstZ;
    private final CapturePreviewSession previewSession = new CapturePreviewSession();
    private boolean advanceKeyWasPressed;
    /** 预览态滚轮：逐事件累积，每 tick 取一步（与放置模式同一手势语义）。 */
    private final WorldModeWheelGesture previewWheel = new WorldModeWheelGesture();
    /** 微调轴与端：默认 Y 正端，对应"往上长一层"最常见的调整。 */
    private WheelAxis previewAxis = WheelAxis.Y;
    private boolean previewPositiveEnd = true;
    /** 第一角实时跟随的尺寸缓存：同尺寸不重写 HUD 文案。 */
    private int liveSizeX = -1;
    private int liveSizeY = -1;
    private int liveSizeZ = -1;
    private long nextRequestId = 1L;
    private long nextTaskId = 1L;
    /**
     * 已确认的捕获任务：草稿清空后仍在后台排队／执行，不阻塞下一次选区。
     *
     * <p>同一时刻至多一个任务在跑——服务端本身就是单 activeJob，客户端串行提交与之天然对齐；
     * 队列只保留元数据（名称、范围、原点、身份），不缓存方块数据。</p>
     */
    private final ArrayDeque<CaptureTask> captureQueue = new ArrayDeque<CaptureTask>();
    private CaptureTask activeTask;
    /** 队列变更信号：任务页据此重算，不轮询控制器内部状态。 */
    private final ClientState<Long> taskRevision = ClientState.create(Long.valueOf(0L));
    /** 世界内完成通知出口；未接时只保留聊天栏回执。 */
    private CaptureNoticeSink noticeSink;
    /** 档案变更出口：新蓝图落盘后让开着的档案页重扫。 */
    private Runnable libraryInvalidator;

    public ClientBlueprintCaptureController(Minecraft minecraft) {
        this.minecraft = Objects.requireNonNull(minecraft, "minecraft");
        store = new AtomicBlueprintStore(minecraft.mcDataDir);
    }

    public void attachHudFocusController(HudFocusController controller) {
        hudFocusController = controller;
    }

    /** 接上世界内通知出口（HUD）；传 null 表示退回只发聊天栏。 */
    public void attachNoticeSink(CaptureNoticeSink sink) {
        noticeSink = sink;
    }

    /** 接上档案变更出口；实现方自行判断页面是否在屏。 */
    public void attachLibraryInvalidator(Runnable invalidator) {
        libraryInvalidator = invalidator;
    }

    public String getAdvanceKeyName() {
        return keyName();
    }

    public int getAdvanceKeyCode() { return advanceKey.getKeyCode(); }

    public void register() {
        closed = false;
        if (!advanceKeyRegistered) {
            ClientRegistry.registerKeyBinding(ADVANCE_KEY);
            advanceKeyRegistered = true;
        }
        FMLCommonHandler.instance().bus().register(this);
        // 滚轮事件在 Forge 总线：预览态接管它，避免一次微调顺带切了快捷栏。
        MinecraftForge.EVENT_BUS.register(this);
    }

    public void unregister() {
        closed = true;
        try {
            cancelActiveTask();
            captureQueue.clear();
        } finally {
            clearSelection();
            MinecraftForge.EVENT_BUS.unregister(this);
            FMLCommonHandler.instance().bus().unregister(this);
        }
    }

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (closed || event.phase != TickEvent.Phase.END) {
            return;
        }

        WorldClient world = minecraft.theWorld;
        // 先丢弃不属于当前世界的任务，再推进恢复：顺序反了会让旧世界任务在丢弃前逐个以"世界已变"失败。
        dropTasksOutside(world);
        advanceLocalRecovery(world);
        if (selectionWorld != null
            && (selectionWorld != world || world == null || selectionDimension != world.provider.dimensionId)) {
            clearSelection();
        }

        boolean pressed = advanceKey.getIsKeyPressed();
        boolean advanceEdge = pressed && !advanceKeyWasPressed;
        advanceKeyWasPressed = pressed;

        if (world == null || minecraft.thePlayer == null) {
            return;
        }
        // 预览态先吃掉本 tick 的滚轮微调；第一角态刷新实时跟随尺寸。两者都不影响捕获键。
        if (minecraft.currentScreen == null) {
            if (previewSession.isActive()) {
                applyPreviewWheel();
            } else if (selectionWorld != null) {
                refreshLiveSelection();
            }
        }
        announceOnce();
        if (minecraft.currentScreen != null || !advanceEdge) {
            return;
        }
        // 潜行 + 捕获键 = 唯一的中止入口，取代原先「第一角键在预览态兼任取消」的双义键位。
        if (minecraft.thePlayer.isSneaking()) {
            cancelSelection();
        } else {
            advanceCapture(world);
        }
    }

    /**
     * 捕获杖瞄准方块时的入口：与捕获键**共用同一套状态机**——潜行 = 取消，否则推进。
     *
     * <p>工具拆分后这里不再需要判定"这次右键归谁"：世界内放置模式只属于管理工具，
     * 捕获杖的右键只有一个含义。约束与键位路径一致：不在世界里、界面在屏时都不参与。</p>
     */
    public void advanceFromTool(WorldClient world) {
        if (world == null || minecraft.thePlayer == null || minecraft.currentScreen != null) {
            return;
        }
        if (minecraft.thePlayer.isSneaking()) {
            cancelSelection();
        } else {
            advanceCapture(world);
        }
    }

    /**
     * 预览态接管滚轮：滚轮扩缩当前轴，Ctrl 换轴，Alt 换端。
     *
     * <p>取消事件与放置模式同一理由：不取消的话，每一次微调都会顺带切换快捷栏物品。
     * 只在预览态、界面在屏外接管，其余情况滚轮保持原版语义。</p>
     */
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void onMouseWheel(MouseEvent event) {
        if (closed || event == null) {
            return;
        }
        if (!previewSession.isActive() || minecraft.currentScreen != null
            || minecraft.theWorld == null || minecraft.thePlayer == null) {
            return;
        }
        event.setCanceled(true);
        previewWheel.add(event.dwheel);
    }

    /** 取走本 tick 的滚轮步进并落到预览范围。 */
    private void applyPreviewWheel() {
        int step = previewWheel.takeStep();
        if (step == 0) {
            return;
        }
        if (isDown(Keyboard.KEY_LCONTROL) || isDown(Keyboard.KEY_RCONTROL)) {
            previewAxis = previewAxis.next();
            refreshPreviewStatus();
            return;
        }
        if (isDown(Keyboard.KEY_LMENU) || isDown(Keyboard.KEY_RMENU)) {
            previewPositiveEnd = !previewPositiveEnd;
            refreshPreviewStatus();
            return;
        }
        CapturePreview preview = previewSession.getPreview();
        if (preview == null) {
            return;
        }
        CaptureRegion region = preview.getRegion();
        int minX = region.minX();
        int minY = region.minY();
        int minZ = region.minZ();
        int maxX = region.maxX();
        int maxY = region.maxY();
        int maxZ = region.maxZ();
        switch (previewAxis) {
            case X:
                if (previewPositiveEnd) maxX = growPositive(maxX, step, minX);
                else minX = growNegative(minX, step, maxX);
                break;
            case Y:
                if (previewPositiveEnd) maxY = growPositive(maxY, step, minY);
                else minY = growNegative(minY, step, maxY);
                break;
            case Z:
                if (previewPositiveEnd) maxZ = growPositive(maxZ, step, minZ);
                else minZ = growNegative(minZ, step, maxZ);
                break;
            default:
                return;
        }
        previewSession.resize(CaptureRegion.between(minX, minY, minZ, maxX, maxY, maxZ));
        refreshPreviewStatus();
    }

    /** 正端向外扩（step &gt; 0）或向内收（step &lt; 0），不越过对端。 */
    private static int growPositive(int value, int step, int opposite) {
        long next = (long) value + step;
        if (next < opposite) {
            next = opposite;
        }
        if (next > Integer.MAX_VALUE) {
            next = Integer.MAX_VALUE;
        }
        return (int) next;
    }

    /** 负端向外扩（step &gt; 0）或向内收（step &lt; 0），不越过对端。 */
    private static int growNegative(int value, int step, int opposite) {
        long next = (long) value - step;
        if (next > opposite) {
            next = opposite;
        }
        if (next < Integer.MIN_VALUE) {
            next = Integer.MIN_VALUE;
        }
        return (int) next;
    }

    private void refreshPreviewStatus() {
        CapturePreview preview = previewSession.getPreview();
        if (preview == null) {
            return;
        }
        CaptureRegion region = preview.getRegion();
        setStatusKey("qz_architect.hud.preview", region.sizeX(), region.sizeY(), region.sizeZ(),
            axisLabel(), endLabel(), keyName(), keyName());
    }

    /** 第一角后的实时跟随尺寸：准星换格才重写 HUD。 */
    private void refreshLiveSelection() {
        MovingObjectPosition hit = targetedBlock();
        if (hit == null) {
            return;
        }
        int sizeX = Math.abs(hit.blockX - firstX) + 1;
        int sizeY = Math.abs(hit.blockY - firstY) + 1;
        int sizeZ = Math.abs(hit.blockZ - firstZ) + 1;
        if (sizeX == liveSizeX && sizeY == liveSizeY && sizeZ == liveSizeZ) {
            return;
        }
        liveSizeX = sizeX;
        liveSizeY = sizeY;
        liveSizeZ = sizeZ;
        setStatusKey("qz_architect.hud.corner1", firstX, firstY, firstZ, sizeX, sizeY, sizeZ, keyName());
    }

    /** 第一角已设、尚未锁定预览时的实时范围；没有瞄准目标时为 null。 */
    public CaptureRegion getLiveRegion(WorldClient world) {
        if (!hasLiveSelectionFor(world)) {
            return null;
        }
        MovingObjectPosition hit = targetedBlock();
        if (hit == null) {
            return null;
        }
        return CaptureRegion.between(firstX, firstY, firstZ, hit.blockX, hit.blockY, hit.blockZ);
    }

    /** 第一角态（尚未锁定）才画实时跟随框。 */
    public boolean hasLiveSelectionFor(WorldClient world) {
        return selectionWorld != null && selectionWorld == world && !previewSession.isActive();
    }

    private static boolean isDown(int keyCode) {
        return Keyboard.isKeyDown(keyCode);
    }

    private String axisLabel() {
        return previewAxis.name();
    }

    private String endLabel() {
        return previewPositiveEnd ? "+" : "-";
    }

    /** 微调轴：与人类习惯的 X→Y→Z 顺序一致。 */
    private enum WheelAxis {
        X, Y, Z;

        WheelAxis next() {
            return values()[(ordinal() + 1) % values().length];
        }
    }

    /** 单键状态机：无选区 → 设第一角；已有第一角 → 进入预览；预览中 → 确认保存。 */
    private void advanceCapture(WorldClient world) {
        // 草稿推进不受后台队列影响：在跑的任务属于后台，与"现在再框一个"互不阻塞。
        if (previewSession.isActive()) {
            confirmPreview(world);
            return;
        }
        if (selectionWorld == null) {
            setFirstCorner(world);
            return;
        }
        enterPreview(world);
    }

    /** 潜行 + 捕获键：取消预览或清除已设的第一角。 */
    private void cancelSelection() {
        if (previewSession.isActive()) {
            cancelPreview();
            return;
        }
        if (selectionWorld != null) {
            clearSelection();
            notifyPlayer("qz_architect.capture.selection_cleared");
        } else if (captureHudActive) {
            clearSelection();
        }
    }

    /**
     * 一次性可发现性提示（真正只提示一次，跨启动持久化）。
     *
     * <p>Q1 的兜底可发现性：装完模组不按任何键，也要知道「模组装上了、当前键是哪个、在哪改」。</p>
     *
     * <p>标记落在客户端偏好文件 {@code client.welcomeShown}（配置界面层 Q8 的产物），因此不再像本批之前那样
     * 「每次启动提示一次」。写盘失败只让下次启动再提示一次：调用点在 tick 内，{@code markWelcomeShown} 内部
     * 吞掉异常并先把进程内快照置为已提示，同一会话不会重复刷屏。玩家想再看一次时，在配置页取消勾选该键即可。</p>
     */
    private void announceOnce() {
        if (QzArchitectClientConfig.welcomeShown()) {
            return;
        }
        QzArchitectClientConfig.markWelcomeShown();
        int keyCode = advanceKey.getKeyCode();
        if (keyCode == Keyboard.KEY_NONE) {
            notifyPlayer("qz_architect.capture.welcome_unbound");
            return;
        }
        notifyPlayer("qz_architect.capture.welcome", keyName());
    }

    /**
     * 捕获过程状态行（只读）。
     *
     * <p>HUD 是纯展示层，状态文本由本控制器在状态迁移点写入，读侧不做任何推断。</p>
     */
    public ReadableSignal<String> getStatusLine() {
        return statusLine;
    }

    /** 任务队列的只读变更信号。 */
    public ReadableSignal<Long> getTaskRevision() {
        return taskRevision;
    }

    /** 任务只读快照：在跑的一行 + 排队中的各一行；没有任务时为空列表。 */
    public java.util.List<String> taskLines() {
        java.util.List<String> lines = new java.util.ArrayList<String>();
        CaptureTask active = activeTask;
        if (active != null) {
            lines.add(ClientFeedback.describe("qz_architect.management.task_running",
                displayName(active), active.region.sizeX(), active.region.sizeY(), active.region.sizeZ()));
        }
        for (CaptureTask queued : captureQueue) {
            lines.add(ClientFeedback.describe("qz_architect.management.task_queued",
                displayName(queued), queued.region.sizeX(), queued.region.sizeY(), queued.region.sizeZ()));
        }
        return lines;
    }

    private void bumpTaskRevision() {
        taskRevision.set(Long.valueOf(taskRevision.get().longValue() + 1L));
    }

    private static String displayName(CaptureTask task) {
        return task.name == null || task.name.trim().isEmpty()
            ? BlueprintNameRules.defaultName(task.identity.displayTime)
            : task.name;
    }

    public HudContentModel buildHudContentSnapshot() {
        String draft = statusLine.get();
        if (draft == null) {
            draft = "";
        }
        // 草稿优先：正在框选时玩家看的是当前选区；后台任务行只在没有草稿时占据同一张卡。
        String detail = draft.isEmpty() ? taskLine() : draft;
        HudContentModel.State state = captureHudState.get();
        return HudContentModel.builder().kind(HudContentModel.Kind.CAPTURE).state(state)
            .title(ClientFeedback.describe("qz_architect.hud.task.capture"))
            .detail(detail).progressText(supplyLine.get())
            .blocker(state == HudContentModel.State.FAILED ? draft : "")
            .visible(!detail.trim().isEmpty()).build();
    }

    /** 后台任务行：当前任务名 + 排队数；没有任务时返回空串。 */
    private String taskLine() {
        CaptureTask task = activeTask;
        int queued = captureQueue.size();
        if (task == null) {
            return queued == 0 ? "" : ClientFeedback.describe("qz_architect.hud.capture_queued", queued);
        }
        String name = displayName(task);
        return queued == 0
            ? ClientFeedback.describe("qz_architect.hud.capture_running", name)
            : ClientFeedback.describe("qz_architect.hud.capture_running_queued", name, queued);
    }

    /**
     * 服务端供给读数行（只读，HUD 消费）。
     *
     * @return 读数行信号；空串表示没有读数
     */
    public ReadableSignal<String> getSupplyLine() {
        return supplyLine;
    }

    /**
     * 服务端推来的供给读数（S2C realtime，可丢弃）。
     *
     * <p><b>只接受本次作业的帧</b>：{@code requestId} 对不上就丢弃——上一次捕获的迟到帧会把「已读 4096/4096」
     * 画到新一次捕获的 HUD 上，而 realtime 通道本身允许乱序与丢弃（这正是它便宜的原因）。</p>
     *
     * <p>预计剩余按「本控制器记下的提交时刻」算，不用帧里的时间戳：服务端时钟与客户端时钟不保证同源，
     * 而提交时刻是本机自己记的，不受时钟漂移影响。</p>
     *
     * <p><b>本地化走 {@link ClientFeedback#describe}</b>而不是直接 {@code I18n::format}：后者在语言表
     * 不可用时抛 NPE（1.7.10 的 {@code I18n.format} 直接解引用 {@code i18nLocale}），而本方法是 FML 事件
     * 派发链上的一环——网络层经 {@code runOnMainThread} 落到客户端主线程，调用它的 tick 监听挂在
     * {@code FMLCommonHandler} 总线上，而 1.7.10 的 {@code EventBus.post} 是「记录后重新抛出」，一次文案
     * 失败会打断<b>该 tick 的后续监听者</b>（第 79 路 F79-3 实测 NPE 从 {@code CaptureSupplyReadout.line}
     * 直接逃出）。{@code describe} 的契约是「永不为 null 的非空文本」：本地化不可用时降级成「语言键 + 参数」，
     * 读数照样能显示数字。观测帧的缺失不得改变业务结论，也不得影响别的模组。</p>
     *
     * @param progress 供给进度
     */
    public void onSupplyProgress(SupplyProgress progress) {
        CaptureTask task = activeTask;
        if (closed || progress == null || task == null || task.call == null
            || progress.getRequestId() != task.requestId) {
            return;
        }
        if (task.startedAtMillis == 0L) {
            return;
        }
        try {
            lastSupplyProgress = progress;
            setSupplyLine(CaptureSupplyReadout.line(
                progress, System.currentTimeMillis() - task.startedAtMillis, ClientFeedback::describe));
        } catch (RuntimeException failure) {
            // describe 的契约已是「永不抛」，所以这条分支目前走不到（第 80 路 M11 实测：删掉它全仓零反应）。
            // 保留它是因为这里是 tick 派发链上的最后一跳：将来任何一处新加的逻辑（换格式化实现、
            // 读进度时顺手算点别的）一旦会抛，异常就会经 EventBus.post 打断该 tick 的后续监听者。
            // 这是**边界防御**，不是可达路径——如实标注，免得后来者以为它已被覆盖。
            QzArchitect.LOG.warn("Discarding capture supply readout for request " + progress.getRequestId(), failure);
        }
    }

    public boolean hasPreviewFor(WorldClient world) {
        return previewSession.isActive()
            && world != null
            && world.provider != null
            && previewSession.getPreview().belongsTo(world, world.provider.dimensionId);
    }

    public CaptureRegion getPreviewRegion() {
        return previewSession.getPreview() == null ? null : previewSession.getPreview().getRegion();
    }

    private void setFirstCorner(WorldClient world) {
        MovingObjectPosition hit = targetedBlock();
        if (hit == null) {
            notifyPlayer("qz_architect.capture.no_target");
            return;
        }
        if (hudFocusController != null) {
            hudFocusController.beginOperation(OperationFocus.capture(0L));
        }
        selectionWorld = world;
        selectionDimension = world.provider.dimensionId;
        firstX = hit.blockX;
        firstY = hit.blockY;
        firstZ = hit.blockZ;
        previewSession.clear();
        notifyPlayer("qz_architect.capture.first_set", firstX, firstY, firstZ);
        captureHudState.set(HudContentModel.State.RUNNING);
        liveSizeX = -1;
        liveSizeY = -1;
        liveSizeZ = -1;
        previewAxis = WheelAxis.Y;
        previewPositiveEnd = true;
        refreshLiveSelection();
    }

    private void enterPreview(WorldClient world) {
        if (selectionWorld == null) {
            notifyPlayer("qz_architect.capture.first_missing");
            return;
        }
        if (selectionWorld != world || selectionDimension != world.provider.dimensionId) {
            clearSelection();
            notifyPlayer("qz_architect.capture.world_changed");
            return;
        }

        MovingObjectPosition hit = targetedBlock();
        if (hit == null) {
            notifyPlayer("qz_architect.capture.no_target");
            return;
        }

        try {
            CaptureRegion region = CaptureRegion.between(
                firstX,
                firstY,
                firstZ,
                hit.blockX,
                hit.blockY,
                hit.blockZ);
            previewSession.begin(new CapturePreview(world, world.provider.dimensionId, region));
            notifyPlayer("qz_architect.capture.preview_ready", region.sizeX(), region.sizeY(), region.sizeZ());
            captureHudState.set(HudContentModel.State.RUNNING);
            refreshPreviewStatus();
            return;
        } catch (RuntimeException failure) {
            setStatus("");
            QzArchitect.LOG.error("Could not create blueprint capture preview", failure);
            notifyPlayer("qz_architect.capture.failed");
        }
    }

    // 创建与放置解耦（2026-09-19 用户裁定：巨构不设上限）。这里此前按「放置解码策略 + 可发送字节上限」
    // 预检选区（CaptureSelectionLimits），理由是「放不下的蓝图别白采样」。裁定后该理由不再成立：蓝图能建、
    // 能存、能按 id 下载，能不能放置由放置受理按它自己的预算回答，因此创建侧不再有任何尺寸 / 单元 / 字节预检
    // （服务端生成侧与入库侧本来也不设上限，已核）。放置侧保护未被削弱：ServerProjectionRegistry 仍按
    // decodePolicy 拒绝超限档案（BLUEPRINT_TOO_LARGE）。


    private void confirmPreview(final WorldClient world) {
        CapturePreview currentPreview = previewSession.getPreview();
        if (currentPreview == null) {
            return;
        }
        if (!currentPreview.belongsTo(world, world.provider.dimensionId)) {
            clearSelection();
            notifyPlayer("qz_architect.capture.world_changed");
            return;
        }
        final CaptureRegion region = currentPreview.getRegion();
        final int dimension = world.provider.dimensionId;
        // 原点在确认这一刻就从草稿快照下来：命名期间玩家若改了选区，任务仍应指向原来的第一角。
        final long originX = (long) firstX - region.minX();
        final long originY = (long) firstY - region.minY();
        final long originZ = (long) firstZ - region.minZ();

        final CaptureIdentity identity = CaptureIdentity.create();
        final String defaultName = BlueprintNameRules.defaultName(identity.displayTime);
        if (hudFocusController != null) hudFocusController.beginOperation(OperationFocus.capture(0L));
        captureHudState.set(HudContentModel.State.RUNNING);
        setStatusKey("qz_architect.hud.saving");
        ArchitectClientRuntime.post(new Runnable() {

            @Override
            public void run() {
                if (closed || minecraft.currentScreen != null) {
                    return;
                }
                minecraft.displayGuiScreen(new BlueprintNameScreen(
                    null,
                    defaultName,
                    ClientFeedback.describe("qz_architect.name.use_default"),
                    new BlueprintNameScreen.NameCallback() {

                        @Override
                        public void onConfirm(String name) {
                            dispatchNamedCapture(world, region, dimension, identity, name, originX, originY, originZ);
                        }

                        @Override
                        public void onSkip() {
                            dispatchNamedCapture(world, region, dimension, identity, defaultName,
                                originX, originY, originZ);
                        }
                    }));
            }
        });
    }

    /** 多人服路径：客户端自己读世界并落盘；读世界仍在调用线程，分帧留待后续。 */
    private void captureLocally(final CaptureTask task) {
        Path saved;
        MinecraftContentRules rules;
        try {
            if (!allChunksLoaded(task.world, task.region)) {
                notifyPlayer("qz_architect.capture.chunk_unloaded");
                completeTask(task, true, failedTitle(), ClientFeedback.describe("qz_architect.capture.chunk_unloaded"));
                return;
            }

            final BlueprintHeader header = new BlueprintHeader(
                new ContentId(QzArchitect.MODID, "capture/" + task.identity.token),
                task.name,
                task.region.sizeX(),
                task.region.sizeY(),
                task.region.sizeZ(),
                task.originX,
                task.originY,
                task.originZ);
            // 与服务端共用同一个平台实现；坐标仍用带区域范围检查的 region 版本（两端语义有意不同）
            rules = MinecraftContributions.current();
            MinecraftWorldCaptureSource captureSource = new MinecraftWorldCaptureSource(
                task.world,
                rules,
                new MinecraftWorldCaptureSource.LocalToWorld() {

                    @Override
                    public int x(long localX) {
                        return task.region.worldX(localX);
                    }

                    @Override
                    public int y(long localY) {
                        return task.region.worldY(localY);
                    }

                    @Override
                    public int z(long localZ) {
                        return task.region.worldZ(localZ);
                    }
                });
            CellSource source = new DenseBlueprintCellSource(header, captureSource, rules.policy());
            saved = store.save(header, source::getCell, "capture-" + task.identity.token);
        } catch (IOException | RuntimeException failure) {
            QzArchitect.LOG.error("Blueprint capture failed", failure);
            notifyPlayer("qz_architect.capture.failed");
            completeTask(task, true, failedTitle(), ClientFeedback.describe("qz_architect.capture.failed"));
            return;
        } catch (LinkageError failure) {
            QzArchitect.LOG.error("Blueprint capture failed due to an incompatible block implementation", failure);
            notifyPlayer("qz_architect.capture.failed");
            completeTask(task, true, failedTitle(), ClientFeedback.describe("qz_architect.capture.failed"));
            return;
        }
        beginLocalRecovery(task, saved, rules);
    }

    /** 文件已经原子保存；检查只借用存储，不再次调用活世界来源。检查中断也保留已保存观察。 */
    private void beginLocalRecovery(CaptureTask task, Path saved, MinecraftContentRules rules) {
        try {
            task.recovery = club.heiqi.qz_architect.integration.minecraft.CaptureRecoveryInspector.open(
                saved, new byte[0], rules,
                club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunWarnings.MAX_SAMPLES);
            task.recoveryWorld = task.world;
            task.recoveryPath = saved;
            task.recoveryFinishing = false;
            task.recoveryInterrupted = false;
            task.recoveryFailed = false;
            task.state = TaskState.INSPECTING;
        } catch (IOException | RuntimeException | LinkageError failure) {
            QzArchitect.LOG.error("Could not inspect saved capture", failure);
            notifyPlayer("qz_architect.capture.saved", relativeDisplayPath(saved));
            notifyPlayer("qz_architect.capture.recovery_unchecked");
            completeTask(task, false, doneTitle(), doneDetail(task, saved));
        }
    }

    private void advanceLocalRecovery(WorldClient world) {
        CaptureTask task = activeTask;
        if (task == null || task.recovery == null) return;
        if (world != task.recoveryWorld || minecraft.thePlayer == null) {
            task.recoveryInterrupted = true;
            task.recoveryFinishing = true;
        }
        if (!task.recoveryFinishing) {
            long deadline = System.nanoTime()
                + club.heiqi.qz_architect.integration.ServerPlacementConfig.getPlacementBudgetNanos();
            try {
                task.recovery.advance(() -> System.nanoTime() - deadline < 0L);
                task.recoveryFinishing = task.recovery.isComplete();
            } catch (IOException | RuntimeException | LinkageError failure) {
                QzArchitect.LOG.error("Saved capture recovery inspection failed", failure);
                task.recoveryFailed = true;
                task.recoveryInterrupted = true;
                task.recoveryFinishing = true;
            }
        }
        if (!task.recoveryFinishing) return;
        try {
            task.recovery.close();
        } catch (IOException | RuntimeException failure) {
            QzArchitect.LOG.error("Could not release capture inspection; retaining cleanup responsibility", failure);
            task.recovery = null;
            task.recoveryWorld = null;
            task.recoveryPath = null;
            // 句柄已不再持有，也不再重试：结束任务并如实报告检查未完成。
            completeTask(task, true, failedTitle(), ClientFeedback.describe("qz_architect.capture.recovery_unchecked"));
            return;
        }
        long affected = task.recovery.affectedPositions();
        for (club.heiqi.qz_architect.blueprint.placement.PlacementDiagnostic diagnostic : task.recovery.diagnostics()) {
            QzArchitect.LOG.warn(diagnostic.toString());
        }
        Path saved = task.recoveryPath;
        task.recovery = null;
        task.recoveryWorld = null;
        task.recoveryPath = null;
        notifyPlayer("qz_architect.capture.saved", relativeDisplayPath(saved));
        if (task.recoveryFailed) {
            completeTask(task, true, failedTitle(), ClientFeedback.describe("qz_architect.capture.recovery_unchecked"));
            return;
        }
        if (task.recoveryInterrupted) notifyPlayer("qz_architect.capture.recovery_unchecked");
        else if (affected > 0) notifyPlayer("qz_architect.capture.recovery_incomplete", affected);
        completeTask(task, false, doneTitle(), doneDetail(task, saved));
    }

    private void requestServerCapture(final CaptureTask task) {
        long requestId = nextRequestId++;
        if (requestId <= 0) {
            nextRequestId = 2L;
            requestId = 1L;
        }
        final long submittedRequestId = requestId;
        task.requestId = requestId;
        try {
            task.call = BlueprintCaptureNetwork.request(
                new BlueprintCaptureProtocol.Request(
                    requestId,
                    task.dimension,
                    task.region.minX(),
                    task.region.minY(),
                    task.region.minZ(),
                    task.region.maxX(),
                    task.region.maxY(),
                    task.region.maxZ(),
                    QzArchitect.MODID + ":capture/" + task.identity.token,
                    task.name,
                    task.originX,
                    task.originY,
                    task.originZ),
                // S7-3/S7-4：接收侧暂存会话落在游戏目录下，断线续收据此重建进度
                Minecraft.getMinecraft().mcDataDir,
                new BlueprintCaptureNetwork.Progress() {

                    @Override
                    public void progress(String blueprintId, int received, int total) {
                        if (!closed && activeTask == task && task.requestId == submittedRequestId) {
                            setStatusKey("qz_architect.hud.downloading", received, total);
                        }
                    }
                },
                new BlueprintCaptureNetwork.Completion() {

                    @Override
                    public void complete(
                        long completedRequestId,
                        Status status,
                        ResultDetail detail,
                        byte[] qzbp,
                        Throwable failure) {
                        onServerCaptureResult(task, completedRequestId, status, detail, qzbp, failure);
                    }
                });
            notifyPlayer("qz_architect.capture.server_pending");
        } catch (RuntimeException failure) {
            task.call = null;
            QzArchitect.LOG.error("Could not request server-authoritative blueprint capture "
                + submittedRequestId, failure);
            notifyPlayer("qz_architect.capture.server_failed");
            completeTask(task, true, failedTitle(), ClientFeedback.describe("qz_architect.capture.server_failed"));
        }
    }

    private void onServerCaptureResult(
        CaptureTask task,
        long requestId,
        Status status,
        ResultDetail detail,
        byte[] qzbp,
        Throwable failure) {
        if (closed || activeTask != task || requestId != task.requestId) {
            return;
        }
        task.call = null;
        // 下载结束只清供给读数；失败与成功都在这里收尾任务。
        setSupplyLine("");
        if (failure != null || status != Status.SUCCESS || qzbp == null) {
            if (failure != null) {
                QzArchitect.LOG.warn("Server-authoritative blueprint capture request " + requestId + " failed", failure);
            } else {
                QzArchitect.LOG.warn("Server-authoritative blueprint capture request {} returned {}",
                    Long.valueOf(requestId), status);
            }
            notifyCaptureFailure(status, detail);
            completeTask(task, true, failedTitle(), failureText(status, detail));
            return;
        }
        if (minecraft.theWorld != task.world
            || task.world.provider == null
            || task.world.provider.dimensionId != task.dimension) {
            notifyPlayer("qz_architect.capture.world_changed");
            completeTask(task, true, failedTitle(), ClientFeedback.describe("qz_architect.capture.world_changed"));
            return;
        }
        // 下载交付的独占字节与稳定文件名移交后台；大数组复制和 fsync 都由 AtomicBlueprintStore 在后台完成。
        AtomicBlueprintStore destination = store;
        String fileStem = "capture-" + task.identity.token;
        try {
            CAPTURE_SAVE_IO.execute(() -> persistDownloadedCapture(destination, qzbp, fileStem,
                (saved, saveFailure) -> completeTaskSave(task, saved, saveFailure)));
        } catch (RuntimeException rejected) {
            QzArchitect.LOG.error("Could not accept server-authoritative blueprint capture save", rejected);
            notifyPlayer("qz_architect.capture.failed");
            completeTask(task, true, failedTitle(), ClientFeedback.describe("qz_architect.capture.failed"));
        }
    }

    /** 后台仅接文件存储、独占字节和文件名；不读取控制器、世界、预览或 Signal。 */
    private static void persistDownloadedCapture(AtomicBlueprintStore destination, byte[] bytes, String fileStem,
            BiConsumer<Path, Throwable> completion) {
        Path saved = null;
        Throwable failure = null;
        try { saved = destination.saveBytes(bytes, fileStem); }
        catch (IOException | RuntimeException saveFailure) { failure = saveFailure; }
        final Path completedPath = saved;
        final Throwable completedFailure = failure;
        ArchitectClientRuntime.postCompletion(() -> completion.accept(completedPath, completedFailure));
    }

    /** 保存回调回到客户端线程；任务已被取消或换世界时只丢弃 UI 后果，不撤销已受理的原子写。 */
    private void completeTaskSave(CaptureTask task, Path saved, Throwable failure) {
        if (closed || activeTask != task) {
            return;
        }
        if (failure != null) {
            QzArchitect.LOG.error("Could not save server-authoritative blueprint capture", failure);
            notifyPlayer("qz_architect.capture.failed");
            completeTask(task, true, failedTitle(), ClientFeedback.describe("qz_architect.capture.failed"));
            return;
        }
        notifyPlayer("qz_architect.capture.saved", relativeDisplayPath(saved));
        completeTask(task, false, doneTitle(), doneDetail(task, saved));
    }

    private String failureText(Status status, ResultDetail detail) {
        String key = CaptureFailureText.messageKey(status);
        if (detail != null && detail.getKind() == ResultDetail.Kind.POSITION) {
            return ClientFeedback.describe(key,
                Integer.valueOf(detail.getX()), Integer.valueOf(detail.getY()), Integer.valueOf(detail.getZ()));
        }
        return ClientFeedback.describe(key);
    }

    /**
     * 服务端拒绝时按<b>原因</b>出文案，而不是一律「失败了请重试」。
     *
     * <p>实机那次 501×93×501 捕获失败，聊天栏只有通用文案、精确状态码只进了客户端 WARN 日志，
     * 只能靠翻日志才知道是 {@code CHUNK_UNLOADED}。细分原因 + 区块坐标是裁定 ③
     * 「需要报告失败和原因，追踪它」的落点。</p>
     */
    private void notifyCaptureFailure(Status status, ResultDetail detail) {
        String key = CaptureFailureText.messageKey(status);
        if (detail != null && detail.getKind() == ResultDetail.Kind.POSITION) {
            notifyPlayer(key,
                Integer.valueOf(detail.getX()), Integer.valueOf(detail.getY()), Integer.valueOf(detail.getZ()));
        } else {
            notifyPlayer(key);
        }
    }

    /**
     * 确认后的任务入队。
     *
     * <p>确认即脱离草稿：原点由确认时刻传入的抓照决定（后续草稿会改写 firstX/Y/Z），
     * 再清空选区并让任务独立排队。这样"后台在跑"与"再框一个"互不阻塞。</p>
     */
    private void dispatchNamedCapture(
        WorldClient world,
        CaptureRegion region,
        int dimension,
        CaptureIdentity identity,
        String name,
        long originX,
        long originY,
        long originZ) {
        if (closed) return;
        CapturePreview preview = previewSession.getPreview();
        if (preview == null
            || world == null
            || minecraft.theWorld != world
            || world.provider == null
            || world.provider.dimensionId != dimension
            || !preview.belongsTo(world, dimension)) {
            clearSelection();
            notifyPlayer("qz_architect.capture.world_changed");
            return;
        }
        if (captureQueue.size() >= MAX_QUEUED_TASKS) {
            // 拒绝后不留下"看起来还在保存"的预览：状态必须与事实一致。
            previewSession.cancel();
            clearSelection();
            notifyPlayer("qz_architect.capture.queue_full");
            return;
        }
        CaptureTask task = new CaptureTask(
            nextTaskId++, name, identity, region, dimension, world, originX, originY, originZ);
        previewSession.confirm();
        clearSelection();
        captureQueue.addLast(task);
        bumpTaskRevision();
        pumpQueue();
    }

    /** 起一个排队中的任务；同一时刻至多一个。 */
    private void pumpQueue() {
        if (closed || activeTask != null || captureQueue.isEmpty()) {
            return;
        }
        CaptureTask task = captureQueue.removeFirst();
        activeTask = task;
        task.state = TaskState.RUNNING;
        task.startedAtMillis = System.currentTimeMillis();
        bumpTaskRevision();
        if (task.world == null || task.world != minecraft.theWorld
            || task.world.provider == null || task.world.provider.dimensionId != task.dimension) {
            completeTask(task, true, failedTitle(), ClientFeedback.describe("qz_architect.capture.world_changed"));
            return;
        }
        if (minecraft.isSingleplayer()) {
            requestServerCapture(task);
        } else {
            notifyPlayer("qz_architect.capture.client_fallback");
            captureLocally(task);
        }
    }

    /**
     * 结束当前任务并推进队列。
     *
     * <p>先置空 activeTask 再推进：pumpQueue 的"同一时刻一个"判据就是它，
     * 顺序反了会让下一个任务等一个永远不会空出来的槽。</p>
     */
    private void completeTask(CaptureTask task, boolean error, String title, String detail) {
        if (activeTask != task) {
            return;
        }
        task.state = error ? TaskState.FAILED : TaskState.DONE;
        activeTask = null;
        bumpTaskRevision();
        closeRecovery(task);
        // 通知与档案刷新都是展示层副作用：它们失败不得卡住队列推进。
        if (noticeSink != null) {
            try {
                noticeSink.captureNotice(error, title, detail);
            } catch (RuntimeException failure) {
                QzArchitect.LOG.warn("Could not publish capture notice", failure);
            }
        }
        if (!error && libraryInvalidator != null) {
            try {
                libraryInvalidator.run();
            } catch (RuntimeException failure) {
                QzArchitect.LOG.warn("Could not refresh the blueprint library after capture", failure);
            }
        }
        pumpQueue();
    }

    /** 丢弃不属于当前世界的任务；切换世界不是捕获失败，因此不发完成通知。 */
    private void dropTasksOutside(WorldClient world) {
        if (world == null) {
            cancelActiveTask();
            if (!captureQueue.isEmpty()) {
                captureQueue.clear();
                bumpTaskRevision();
            }
            return;
        }
        CaptureTask active = activeTask;
        if (active != null && !belongsTo(active, world)) {
            cancelActiveTask();
        }
        boolean removed = false;
        for (java.util.Iterator<CaptureTask> iterator = captureQueue.iterator(); iterator.hasNext();) {
            if (!belongsTo(iterator.next(), world)) {
                iterator.remove();
                removed = true;
            }
        }
        if (removed) {
            bumpTaskRevision();
        }
    }

    private static boolean belongsTo(CaptureTask task, WorldClient world) {
        return task.world == world && world.provider != null && world.provider.dimensionId == task.dimension;
    }

    /** 取消当前正在执行的任务；排队中的任务保留，随后继续推进。 */
    public void cancelRunningTask() {
        if (closed || activeTask == null) {
            return;
        }
        cancelActiveTask();
        pumpQueue();
    }

    private void cancelActiveTask() {
        CaptureTask task = activeTask;
        activeTask = null;
        if (task == null) {
            return;
        }
        task.state = TaskState.FAILED;
        if (task.call != null) {
            task.call.cancel();
            task.call = null;
        }
        bumpTaskRevision();
        closeRecovery(task);
        // 供给读数属于被取消的任务，留着会被下一任务的 elapsed 重算成一条错误进度。
        setSupplyLine("");
    }

    private void closeRecovery(CaptureTask task) {
        if (task.recovery == null) {
            return;
        }
        try {
            task.recovery.close();
        } catch (IOException | RuntimeException failure) {
            QzArchitect.LOG.error("Could not release capture inspection", failure);
        }
        task.recovery = null;
        task.recoveryWorld = null;
        task.recoveryPath = null;
    }

    private static String failedTitle() {
        return ClientFeedback.describe("qz_architect.capture.failed_title");
    }

    private static String doneTitle() {
        return ClientFeedback.describe("qz_architect.capture.done_title");
    }

    private String doneDetail(CaptureTask task, Path saved) {
        return ClientFeedback.describe("qz_architect.capture.done_detail",
            displayName(task), task.region.sizeX(), task.region.sizeY(), task.region.sizeZ(),
            relativeDisplayPath(saved));
    }

    private MovingObjectPosition targetedBlock() {
        MovingObjectPosition hit = minecraft.objectMouseOver;
        if (hit == null || hit.typeOfHit != MovingObjectPosition.MovingObjectType.BLOCK) {
            return null;
        }
        return hit;
    }

    private static boolean allChunksLoaded(WorldClient world, CaptureRegion region) {
        if (world.getChunkProvider() == null || world.getChunkProvider().getClass() != ChunkProviderClient.class) {
            return false;
        }
        ChunkProviderClient provider = (ChunkProviderClient) world.getChunkProvider();
        for (long chunkX = region.minChunkX(); chunkX <= region.maxChunkX(); chunkX++) {
            for (long chunkZ = region.minChunkZ(); chunkZ <= region.maxChunkZ(); chunkZ++) {
                // 先 chunkExists 再取：provideChunk 在缺失时会**创建**一个空 chunk 并写进 chunkMapping，
                // 于是「校验选区是否已加载」这个只读判断会顺手污染客户端的区块表。
                if (!provider.chunkExists((int) chunkX, (int) chunkZ)) {
                    return false;
                }
                Chunk chunk = provider.provideChunk((int) chunkX, (int) chunkZ);
                if (chunk == null
                    || chunk.isEmpty()
                    || !chunk.isChunkLoaded
                    || !chunk.isAtLocation((int) chunkX, (int) chunkZ)) {
                    return false;
                }
            }
        }
        return true;
    }

    private String relativeDisplayPath(Path saved) {
        Path gameDirectory = minecraft.mcDataDir.toPath().toAbsolutePath().normalize();
        Path normalized = saved.toAbsolutePath().normalize();
        if (normalized.startsWith(gameDirectory)) {
            return gameDirectory.relativize(normalized).toString().replace('\\', '/');
        }
        return normalized.toString();
    }

    private void notifyPlayer(String translationKey, Object... arguments) {
        ClientFeedback.info(minecraft.thePlayer, translationKey, arguments);
    }

    private void clearSelection() {
        if (hudFocusController != null) {
            hudFocusController.finishOperation(OperationFocus.capture(0L));
        }
        selectionWorld = null;
        previewSession.clear();
        previewWheel.reset();
        liveSizeX = -1;
        liveSizeY = -1;
        liveSizeZ = -1;
        // 只清草稿行；供给读数归后台任务，草稿取消不该抹掉正在执行的任务读数。
        setStatus("");
    }

    /**
     * 角点状态行：模板 {@code qz_architect.hud.corner1} 有 7 个占位符（三个坐标 + 三个实时尺寸 + 键名），
     * 实参必须也是 7 个。
     *
     * <p><b>为什么抽成包内可见的静态方法</b>：文案与实参的配对是「玩家看到什么」的唯一来源，
     * 而它此前只能靠实机点一次捕获键才走得到。抽出来之后，用例可以用真实语言表逐字符断言渲染结果
     * ——第 81 路 F81-2 的坏文案（模板 5 个占位符只给 4 个实参 ⇒ 屏上显示
     * {@code Format error: 预览 %s x %s …}）就是这么漏掉的：它既没有日志，也没有用例变红。</p>
     *
     * @param x       第一角世界坐标 X
     * @param y       第一角世界坐标 Y
     * @param z       第一角世界坐标 Z
     * @param sizeX   实时选区 X 尺寸
     * @param sizeY   实时选区 Y 尺寸
     * @param sizeZ   实时选区 Z 尺寸
     * @param keyName 捕获键的显示名
     * @return 状态行文本
     */
    static String cornerLine(int x, int y, int z, long sizeX, long sizeY, long sizeZ, String keyName) {
        return ClientFeedback.describe(
            "qz_architect.hud.corner1",
            Integer.valueOf(x),
            Integer.valueOf(y),
            Integer.valueOf(z),
            Long.valueOf(sizeX),
            Long.valueOf(sizeY),
            Long.valueOf(sizeZ),
            keyName);
    }

    /**
     * 预览状态行：模板 {@code qz_architect.hud.preview} 有 <b>7</b> 个占位符
     * （三个尺寸 + 微调轴 + 端点 + 保存键 + 取消键），实参必须也是 7 个。
     *
     * <p>第 81 路 F81-2 实测的正是这里：此前只传 4 个（少一个键名），
     * {@code String.format} 抛 {@code MissingFormatArgumentException} 后被
     * {@code Locale.formatMessage} 吞成 {@code "Format error: " + 模板} 并当作正常文本返回——
     * 玩家进入预览看到的就是那行坏文案。</p>
     *
     * @param sizeX   选区 X 尺寸
     * @param sizeY   选区 Y 尺寸
     * @param sizeZ   选区 Z 尺寸
     * @param axis    当前微调轴（X / Y / Z）
     * @param end     当前微调端（+ / -）
     * @param keyName 捕获键的显示名（保存与取消两处各用一次）
     * @return 状态行文本
     */
    static String previewLine(long sizeX, long sizeY, long sizeZ, String axis, String end, String keyName) {
        return ClientFeedback.describe(
            "qz_architect.hud.preview",
            Long.valueOf(sizeX),
            Long.valueOf(sizeY),
            Long.valueOf(sizeZ),
            axis,
            end,
            keyName,
            keyName);
    }

    /** 捕获键在界面上的显示名；未绑定时给明确文案而不是空白。 */
    private String keyName() {
        int keyCode = advanceKey.getKeyCode();
        if (keyCode == Keyboard.KEY_NONE) {
            return ClientFeedback.describe("qz_architect.hud.key_unbound");
        }
        return ClientKeyNames.name(advanceKey);
    }

    private void setStatusKey(String key, Object... arguments) {
        statusKey = key;
        statusArguments = arguments;
        writeStatus(ClientFeedback.describe(key, arguments));
    }

    /** 文案意图随环境代际重算；不从旧译文猜测业务阶段。 */
    public void refreshHudText() {
        if (statusKey != null) {
            // 占位符口径：corner1 = 坐标 x3 + 尺寸 x3 + 键名；preview = 尺寸 x3 + 轴 + 端 + 键名 x2。
            if ("qz_architect.hud.corner1".equals(statusKey) && statusArguments.length > 6) {
                statusArguments[6] = keyName();
            }
            if ("qz_architect.hud.preview".equals(statusKey) && statusArguments.length > 6) {
                statusArguments[5] = keyName();
                statusArguments[6] = keyName();
            }
            writeStatus(ClientFeedback.describe(statusKey, statusArguments));
        }
        CaptureTask task = activeTask;
        if (lastSupplyProgress != null && task != null && task.startedAtMillis != 0L) {
            setSupplyLine(CaptureSupplyReadout.line(lastSupplyProgress,
                System.currentTimeMillis() - task.startedAtMillis, ClientFeedback::describe));
        }
    }

    private void setStatus(String text) {
        statusKey = null;
        statusArguments = new Object[0];
        writeStatus(text);
    }

    private void writeStatus(String text) {
        String value = text == null ? "" : text;
        boolean active = !value.trim().isEmpty();
        if (hudFocusController != null && active != captureHudActive) {
            if (active) hudFocusController.beginOperation(OperationFocus.capture(0L));
            else hudFocusController.finishOperation(OperationFocus.capture(0L));
        }
        captureHudActive = active;
        statusLine.set(value);
    }

    /** 供给读数：先比值再写信号，避免每秒一次的无谓写入让文本层每帧重排（与放置侧读数同一口径）。 */
    private void setSupplyLine(String text) {
        String value = text == null ? "" : text;
        if (value.isEmpty()) lastSupplyProgress = null;
        if (!value.equals(supplyLine.get())) {
            supplyLine.set(value);
        }
    }

    private void cancelPreview() {
        clearSelection();
        notifyPlayer("qz_architect.capture.preview_cancelled");
    }

    /**
     * 一次已确认的捕获任务：确认即脱离选区，后续只依赖这里的快照。
     *
     * <p>{@code origin*} 在确认时按第一角换算好，不能等到执行时再读 {@code firstX/Y/Z}——
     * 那时玩家可能已经在框下一个选区，草稿字段已被改写。</p>
     *
     * <p>原点语义（2026-09-17 裁定）：第一角是捕获者亲手指定的意图锚点，另一角只是拉出的范围；
     * {@link CaptureRegion#between} 对两角取 min/max 归一化后，第一角的局部坐标恒为
     * {@code first − min ∈ [0, size)}，反向拉出也落在 AABB 的某个角上，因此不需要夹取。</p>
     */
    private static final class CaptureTask {

        final long id;
        final String name;
        final CaptureIdentity identity;
        final CaptureRegion region;
        final int dimension;
        final WorldClient world;
        final long originX;
        final long originY;
        final long originZ;
        /** 任务真正开始执行的时刻；排队等待不计入供给读数的「预计剩余」。 */
    long startedAtMillis;
        long requestId;
        CaptureCall call;
        club.heiqi.qz_architect.integration.minecraft.CaptureRecoveryInspector recovery;
        WorldClient recoveryWorld;
        Path recoveryPath;
        boolean recoveryFinishing;
        boolean recoveryInterrupted;
        boolean recoveryFailed;
        TaskState state = TaskState.QUEUED;

        CaptureTask(long id, String name, CaptureIdentity identity, CaptureRegion region,
                    int dimension, WorldClient world, long originX, long originY, long originZ) {
            this.id = id;
            this.name = name;
            this.identity = identity;
            this.region = region;
            this.dimension = dimension;
            this.world = world;
            this.originX = originX;
            this.originY = originY;
            this.originZ = originZ;
        }
    }

    /** 任务阶段：够 HUD 与完成通知区分"还没开始 / 在跑 / 在检查 / 已结束"。 */
    private enum TaskState { QUEUED, RUNNING, INSPECTING, DONE, FAILED }

    private static final class CaptureIdentity {

        private final String token;
        private final String displayTime;

        private CaptureIdentity(String token, String displayTime) {
            this.token = token;
            this.displayTime = displayTime;
        }

        private static CaptureIdentity create() {
            Instant now = Instant.now();
            String uuid = UUID.randomUUID().toString().replace("-", "");
            return new CaptureIdentity(FILE_TIME.format(now) + '-' + uuid, DISPLAY_TIME.format(now));
        }
    }
}
