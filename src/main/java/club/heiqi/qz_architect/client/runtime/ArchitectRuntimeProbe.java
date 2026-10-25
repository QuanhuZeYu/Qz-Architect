package club.heiqi.qz_architect.client.runtime;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

import com.google.gson.JsonObject;

import club.heiqi.qz_architect.ClientProxy;
import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.client.ClientBlueprintPlacementController;
import club.heiqi.qz_architect.client.config.QzArchitectConfigGUI;
import club.heiqi.qz_architect.client.screen.BlueprintBrowserScreen;
import club.heiqi.qz_architect.client.screen.ProjectionConsoleScreen;
import club.heiqi.qz_architect.client.ui.ArchitectClientRuntime;
import club.heiqi.uilib.ui.host.minecraft.MinecraftSceneScreen;
import club.heiqi.uilib.ui.scene.semantics.SceneSemanticId;
import club.heiqi.uilib.ui.scene.semantics.SceneSemanticRequest;
import club.heiqi.uilib.ui.scene.semantics.SceneSemanticSnapshot;
import club.heiqi.uilib.ui.scene.semantics.SceneSemantics;
import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;

/**
 * 显式启用的实机诊断入口；不接管键盘、不制造蓝图，也不提供绕过页面门禁的业务命令。
 *
 * <p>父侧合同：在客户端初始化并建立 ArchitectClientRuntime 后调用 start；每次客户端 END tick
 * 在 ArchitectClientRuntime.tick() 后调用 tick；客户端注册退休时调用 close。三者均归创建本实例
 * 的客户端线程。start 始终返回非空句柄；开关由后台读取，未启用的句柄随后成为无操作实例，
 * 不保留 watcher/executor。enable 必须在 start 前存在；运行中 disable 会退休实例，再启用需重启。
 * 不在 start 同步扫描磁盘，后台线程只经 post 进入共享客户端域。</p>
 *
 * <p>APPLIED 只表示正式 semantics handler 与 Effect 已结算，不表示服务器接受或建造完成。
 * 回执、运行身份及供料槽应从后续 snapshot 读取并按业务 requestId / run identity 对照。</p>
 */
@SideOnly(Side.CLIENT)
public final class ArchitectRuntimeProbe implements AutoCloseable {
    private final Minecraft minecraft;
    private final ClientProxy proxy;
    private final Thread clientThread;
    private final String session = UUID.randomUUID().toString();
    private final RuntimeProbeFiles files;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final Map<String, Pending> pending = new LinkedHashMap<>();
    private volatile boolean active;
    private GuiScreen observedScreen;
    private SceneSemanticId observedMount;
    private long screenGeneration;

    private ArchitectRuntimeProbe(ClientProxy proxy) {
        this.proxy = proxy;
        minecraft = Minecraft.getMinecraft();
        clientThread = Thread.currentThread();
        files = new RuntimeProbeFiles(minecraft.mcDataDir.toPath(), session, this::receive, this::activate,
            this::disable);
    }

    public static ArchitectRuntimeProbe start(ClientProxy proxy) {
        if (proxy == null) throw new NullPointerException("proxy");
        ArchitectRuntimeProbe probe = new ArchitectRuntimeProbe(proxy);
        probe.files.start(Boolean.getBoolean("qz.architect.runtimeProbe"));
        return probe;
    }

    private void activate() {
        ArchitectClientRuntime.post(() -> {
            if (closed.get()) return;
            active = true;
            observeScreen();
            files.lifecycle("ready", processId(), screenGeneration);
        });
    }

    private void disable() {
        active = false;
        ArchitectClientRuntime.post(() -> {
            if (closed.get()) return;
            for (Pending item : new ArrayList<>(pending.values())) {
                finish(item, "disabled", "本机 disable 标记已生效", null);
            }
            close();
        });
    }

    private static String processId() {
        String name = ManagementFactory.getRuntimeMXBean().getName();
        int separator = name.indexOf('@');
        return separator < 0 ? name : name.substring(0, separator);
    }

    /** 只做引用/代际与已有请求的截止时刻检查；空闲路径无字符串拼装、文件读取或扫描。 */
    public void tick() {
        requireClientThread();
        if (!active || closed.get()) return;
        observeScreen();
        if (pending.isEmpty()) return;
        long now = System.nanoTime();
        for (Pending item : new ArrayList<>(pending.values())) {
            if (now - item.command.deadlineNanos >= 0L) {
                finish(item, "timeout", "客户端等待正式页面或 semantics 结算超时；已发出的业务操作不会被撤销", null);
            } else if (item.expectedScreen != null && item.expectedScreen.isInstance(minecraft.currentScreen)) {
                finish(item, "opened", "目标正式页面已成为当前屏幕", RuntimeProbeSnapshot.capture(proxy, minecraft));
            } else if (item.expectedScreen != null && minecraft.currentScreen != item.originScreen) {
                finish(item, "screen_changed", "等待打开期间当前屏幕已被其他操作更换", null);
            } else if (item.expectedInstance != null && minecraft.currentScreen == item.expectedInstance) {
                finish(item, "opened", "目标正式页面已成为当前屏幕", RuntimeProbeSnapshot.capture(proxy, minecraft));
            }
        }
    }

    private void observeScreen() {
        GuiScreen current = minecraft.currentScreen;
        SceneSemanticSnapshot snapshot = current instanceof MinecraftSceneScreen
            ? ((MinecraftSceneScreen) current).semantics() : SceneSemanticSnapshot.EMPTY;
        SceneSemanticId mount = snapshot.entries.isEmpty() ? null : snapshot.entries.get(0).id;
        if (current != observedScreen || (observedMount != null && !observedMount.equals(mount))) {
            screenGeneration++;
        }
        observedScreen = current;
        observedMount = mount;
    }

    private void receive(RuntimeProbeFiles.Command command) {
        try {
            ArchitectClientRuntime.post(() -> execute(command));
        } catch (RejectedExecutionException failure) {
            files.respond(command, response(command, "busy", "共享客户端投递队列已满", null));
        }
    }

    private void execute(RuntimeProbeFiles.Command command) {
        requireClientThread();
        observeScreen();
        if (!active || closed.get()) {
            files.respond(command, response(command, "disabled", "探针未启用或已关闭", null));
            return;
        }
        if (System.nanoTime() - command.deadlineNanos >= 0L) {
            files.respond(command, response(command, "timeout", "命令进入客户端域前已过期；未执行", null));
            return;
        }
        if (command.session != null && !session.equals(command.session)) {
            files.respond(command, response(command, "stale_session", "probeSession 属于另一次客户端探针会话", null));
            return;
        }
        if ("status".equals(command.op) || "snapshot".equals(command.op)) {
            JsonObject data = "snapshot".equals(command.op) ? RuntimeProbeSnapshot.capture(proxy, minecraft) : null;
            files.respond(command, response(command, "observed", "只读客户端事实已采集", data));
            return;
        }
        if (!session.equals(command.session) || command.screenGeneration != screenGeneration) {
            files.respond(command, response(command, "stale_screen", "操作需要当前 probeSession 与 screenGeneration；先请求 snapshot", null));
            return;
        }
        Pending item = new Pending(command, minecraft.currentScreen);
        pending.put(command.id, item);
        try {
            if ("open".equals(command.op)) open(item);
            else if ("invoke".equals(command.op) || "select".equals(command.op) || "text".equals(command.op)) semantic(item);
            else finish(item, "unsupported", "不支持的命令；仅支持 status/snapshot/open/invoke/select/text", null);
        } catch (RuntimeException failure) {
            finish(item, "error", failure.getClass().getSimpleName() + ": " + safeMessage(failure), null);
        }
    }

    private void open(Pending item) {
        ClientBlueprintPlacementController controller = proxy.placementController();
        if ("library".equals(item.command.page) || "console".equals(item.command.page)) {
            if (controller == null) {
                finish(item, "no_data", "placementController 尚未建立", null);
            } else if (minecraft.theWorld == null || minecraft.thePlayer == null) {
                finish(item, "no_world", "档案与投影入口要求玩家已进入世界；探针不创建世界", null);
            } else if ("library".equals(item.command.page)) {
                item.expectedScreen = BlueprintBrowserScreen.class;
                controller.openBrowser();
            } else {
                item.expectedScreen = ProjectionConsoleScreen.class;
                controller.openProjectionConsole();
            }
        } else if ("settings".equals(item.command.page) || "hudlayout".equals(item.command.page)) {
            GuiScreen next = "settings".equals(item.command.page)
                ? new QzArchitectConfigGUI(minecraft.currentScreen) : proxy.hudLayoutScreen(minecraft.currentScreen);
            if (next == null) finish(item, "unavailable", "父侧 HUD 布局入口未提供页面", null);
            else {
                item.expectedInstance = next;
                minecraft.displayGuiScreen(next);
                observeScreen();
                // 开屏本身可能递交同域构建；由后续 tick 观察真实当前屏幕。
            }
        } else finish(item, "unsupported", "open.page 仅支持 library/console/settings/hudlayout", null);
    }

    private void semantic(Pending item) {
        if (!(minecraft.currentScreen instanceof MinecraftSceneScreen)) {
            finish(item, "unavailable", "当前屏幕不是正式 MinecraftSceneScreen；不回退到原生按键或原版 GUI", null);
            return;
        }
        MinecraftSceneScreen screen = (MinecraftSceneScreen) minecraft.currentScreen;
        SceneSemanticSnapshot snapshot = screen.semantics();
        SceneSemanticSnapshot.Entry target = null;
        for (SceneSemanticSnapshot.Entry entry : snapshot.entries) {
            if (entry.id.toString().equals(item.command.target)) { target = entry; break; }
        }
        if (target == null) { finish(item, "not_found", "该挂载 id 不在当前 semantics 树；请重新采集", null); return; }
        if (!target.enabled) { finish(item, "control_disabled", "正式 semantics 声明目标不可用", null); return; }
        SceneSemantics.Action action = "text".equals(item.command.op) ? SceneSemantics.Action.SET_TEXT
            : "select".equals(item.command.op) ? SceneSemantics.Action.SELECT : SceneSemantics.Action.ACTIVATE;
        if (!target.actions.contains(action)) {
            finish(item, "unsupported_action", "目标未公开 " + action.name(), null);
            return;
        }
        SceneSemanticRequest request = action == SceneSemantics.Action.SET_TEXT
            ? SceneSemanticRequest.text(target.id, item.command.text) : SceneSemanticRequest.of(target.id, action);
        // 不创建/解析 SceneSemanticId，精确使用本次正式树发布的挂载身份；原输入管线继续作最终门禁。
        screen.semantic(request).whenComplete((result, failure) -> {
            try {
                ArchitectClientRuntime.post(() -> {
                    if (pending.get(item.command.id) != item) return;
                    observeScreen();
                    JsonObject observed = RuntimeProbeSnapshot.capture(proxy, minecraft);
                    observed.addProperty("semanticResult", result == null ? null : result.name());
                    observed.addProperty("sourceScreenGeneration", item.command.screenGeneration);
                    observed.addProperty("screenChanged", screen != minecraft.currentScreen);
                    finish(item, failure == null ? "semantic_completed" : "error",
                        failure == null ? "正式 semantics 已返回；业务接受与终态请核对回执/运行身份"
                            : failure.getClass().getSimpleName() + ": " + safeMessage(failure), observed);
                });
            } catch (RejectedExecutionException failureToPost) {
                // 不从这个可能属于 worker 的回调读取 UI 域；客户端 tick 仍会按真实 deadline 记录 timeout。
                QzArchitect.LOG.warn("[ArchitectRuntimeProbe] semantics 结果投递被拒绝 id={}", item.command.id);
            }
        });
    }

    private void finish(Pending item, String status, String reason, JsonObject data) {
        if (pending.remove(item.command.id) != item) return;
        files.respond(item.command, response(item.command, status, reason, data));
    }

    private JsonObject response(RuntimeProbeFiles.Command command, String status, String reason, JsonObject data) {
        JsonObject result = new JsonObject();
        result.addProperty("schema", 1);
        result.addProperty("id", command.id);
        result.addProperty("op", command.op);
        result.addProperty("probeSession", session);
        result.addProperty("screenGeneration", screenGeneration);
        result.addProperty("status", status);
        result.addProperty("reason", reason);
        result.addProperty("observedAtEpochMillis", System.currentTimeMillis());
        if (data != null) result.add("snapshot", data);
        return result;
    }

    private static String safeMessage(Throwable failure) {
        String message = failure.getMessage();
        return message == null ? "无异常说明" : message.substring(0, Math.min(message.length(), 512));
    }

    private void requireClientThread() {
        if (Thread.currentThread() != clientThread) throw new IllegalStateException("探针生命周期必须归客户端线程");
    }

    @Override public void close() {
        requireClientThread();
        if (!closed.compareAndSet(false, true)) return;
        active = false;
        for (Pending item : new ArrayList<>(pending.values())) finish(item, "closed", "探针客户端生命周期已结束", null);
        files.close();
        observedScreen = null;
        observedMount = null;
    }

    private static final class Pending {
        final RuntimeProbeFiles.Command command;
        final GuiScreen originScreen;
        Class<? extends GuiScreen> expectedScreen;
        GuiScreen expectedInstance;
        Pending(RuntimeProbeFiles.Command command, GuiScreen originScreen) {
            this.command = command;
            this.originScreen = originScreen;
        }
    }
}
