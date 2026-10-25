package club.heiqi.qz_architect;

import java.io.File;
import java.util.Objects;
import club.heiqi.qz_architect.client.BlueprintPreviewRenderer;
import club.heiqi.qz_architect.client.ClientBlueprintCaptureController;
import club.heiqi.qz_architect.client.ClientBlueprintLimitSync;
import club.heiqi.qz_architect.client.ClientBlueprintPlacementController;
import club.heiqi.qz_architect.client.capture.CaptureReception;
import club.heiqi.qz_architect.client.config.QzArchitectClientConfig;
import club.heiqi.qz_architect.client.hud.ArchitectHudController;
import club.heiqi.qz_architect.client.runtime.ArchitectRuntimeProbe;
import club.heiqi.qz_architect.client.screen.BlueprintUi;
import club.heiqi.qz_architect.client.screen.ManagementHomeScreen;
import club.heiqi.qz_architect.client.screen.ManagementTasksScreen;
import club.heiqi.qz_architect.client.ui.ArchitectClientRuntime;
import club.heiqi.qz_architect.client.interaction.ClientProjectionInteraction;
import club.heiqi.qz_architect.client.ui.ClientState;
import club.heiqi.qz_architect.item.ArchitectToolKind;
import club.heiqi.qz_architect.network.ArchitectTransport;
import club.heiqi.qz_architect.network.BlueprintCaptureProtocol;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol;
import club.heiqi.qz_architect.server.ObservationInvalidation;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.event.FMLInitializationEvent;
import cpw.mods.fml.common.event.FMLPreInitializationEvent;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import cpw.mods.fml.common.network.FMLNetworkEvent;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.resources.IReloadableResourceManager;
import net.minecraft.client.settings.KeyBinding;

/** 客户端平台接入；页面只借用共享域，服务端类加载不触及本类。 */
public final class ClientProxy extends CommonProxy {
    private ClientBlueprintPlacementController placementController;
    private ClientProjectionInteraction projectionInteraction;
    private ClientBlueprintCaptureController captureController;
    private ClientBlueprintLimitSync limitSync;
    private BlueprintPreviewRenderer previewRenderer;
    private ArchitectHudController hud;
    private ArchitectRuntimeProbe probe;
    private final ClientState<Long> presentationRevision = ClientState.create(Long.valueOf(0L));
    private final int[] keyCodes = new int[9];
    private final Runnable clientFrame = this::tickNow;
    private long revision;
    private String language;
    private boolean registered;
    private boolean resourceListenerRegistered;
    private boolean active;

    @Override public void preInit(FMLPreInitializationEvent event) {
        ArchitectClientRuntime.initialize();
        super.preInit(event);
        QzArchitectClientConfig.bootstrap(event.getModConfigurationDirectory());
        pruneExpiredCaptureSessions(event);
    }

    private static void pruneExpiredCaptureSessions(FMLPreInitializationEvent event) {
        File configDirectory = event.getModConfigurationDirectory();
        File gameDirectory = configDirectory == null ? null : configDirectory.getParentFile();
        if (gameDirectory == null) {
            return;
        }
        try {
            int removed = CaptureReception.prune(
                gameDirectory, CaptureReception.PENDING_RETENTION_MILLIS, System.currentTimeMillis());
            if (removed > 0) {
                QzArchitect.LOG.info("Pruned {} expired capture reception session(s)", Integer.valueOf(removed));
            }
        } catch (RuntimeException failure) {
            QzArchitect.LOG.warn("Could not prune expired capture reception sessions", failure);
        }
    }

    @Override public void init(FMLInitializationEvent event) {
        super.init(event);
        closeClientRegistrations();
        Minecraft mc = Minecraft.getMinecraft();
        try {
            placementController = new ClientBlueprintPlacementController(mc);
            placementController.register();
            projectionInteraction = new ClientProjectionInteraction(mc, placementController);
            captureController = new ClientBlueprintCaptureController(mc);
            captureController.attachHudFocusController(placementController.getHudFocusController());
            captureController.register();
            previewRenderer = new BlueprintPreviewRenderer(captureController, placementController);
            previewRenderer.register();
            hud = new ArchitectHudController(captureController, placementController, presentationRevision);
            captureController.attachNoticeSink(hud::notifyCapture);
            captureController.attachLibraryInvalidator(placementController::refreshBrowserIfVisible);
            limitSync = new ClientBlueprintLimitSync(mc);
            limitSync.register();
            FMLCommonHandler.instance().bus().register(this);
            registered = true;
            active = true;
            if (!resourceListenerRegistered && mc.getResourceManager() instanceof IReloadableResourceManager) {
                ((IReloadableResourceManager) mc.getResourceManager()).registerReloadListener(manager -> {
                    if (active) ArchitectClientRuntime.post(this::presentationChanged);
                });
                // MC 1.7 的资源监听属于整个进程，无撤销API；同一Proxy仅注册一次，退休后拒绝更新。
                resourceListenerRegistered = true;
            }
            probe = ArchitectRuntimeProbe.start(this);
        } catch (RuntimeException | LinkageError failure) {
            try { closeClientRegistrations(); } catch (RuntimeException cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    @SubscribeEvent public void clientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        ArchitectClientRuntime.tick();
        ArchitectClientRuntime.execute(clientFrame);
    }

    private void tickNow() {
        ArchitectTransport.clientTick();
        Minecraft mc = Minecraft.getMinecraft();
        boolean changed = !Objects.equals(language, mc.gameSettings.language);
        language = mc.gameSettings.language;
        if (captureController != null) changed |= changedBinding(0, captureController.getAdvanceKeyCode());
        changed |= changedBinding(1, mc.gameSettings.keyBindForward);
        changed |= changedBinding(2, mc.gameSettings.keyBindLeft);
        changed |= changedBinding(3, mc.gameSettings.keyBindBack);
        changed |= changedBinding(4, mc.gameSettings.keyBindRight);
        changed |= changedBinding(5, mc.gameSettings.keyBindJump);
        changed |= changedBinding(6, mc.gameSettings.keyBindSneak);
        changed |= changedBinding(7, mc.gameSettings.keyBindUseItem);
        if (changed) presentationChanged();
        if (hud != null) hud.tick();
        if (probe != null) probe.tick();
    }

    private boolean changedBinding(int slot, KeyBinding key) { return changedBinding(slot, key.getKeyCode()); }
    private boolean changedBinding(int slot, int code) {
        if (keyCodes[slot] == code) return false;
        keyCodes[slot] = code;
        return true;
    }
    private void presentationChanged() {
        presentationRevision.set(Long.valueOf(++revision));
        BlueprintUi.presentationChanged();
    }

    @SubscribeEvent public void connected(FMLNetworkEvent.ClientConnectedToServerEvent event) {
        ArchitectTransport.clientConnected(event.handler, event.manager);
    }
    @SubscribeEvent public void disconnected(FMLNetworkEvent.ClientDisconnectionFromServerEvent event) {
        ArchitectTransport.clientDisconnected();
    }

    private void closeClientRegistrations() {
        active = false;
        RuntimeException failure = null;
        if (projectionInteraction != null) { projectionInteraction.close(); projectionInteraction = null; }
        if (probe != null) { try { probe.close(); } catch (RuntimeException e) { failure = e; } probe = null; }
        if (hud != null) { try { hud.close(); } catch (RuntimeException e) { failure = merge(failure, e); } hud = null; }
        if (limitSync != null) { try { limitSync.unregister(); } catch (RuntimeException e) { failure = merge(failure, e); } limitSync = null; }
        if (previewRenderer != null) { try { previewRenderer.unregister(); } catch (RuntimeException e) { failure = merge(failure, e); } previewRenderer = null; }
        if (captureController != null) { try { captureController.unregister(); } catch (RuntimeException e) { failure = merge(failure, e); } captureController = null; }
        if (placementController != null) { try { placementController.unregister(); } catch (RuntimeException e) { failure = merge(failure, e); } placementController = null; }
        if (registered) { FMLCommonHandler.instance().bus().unregister(this); registered = false; }
        if (failure != null) throw failure;
    }
    private static RuntimeException merge(RuntimeException first, RuntimeException next) {
        if (first == null) return next;
        first.addSuppressed(next);
        return first;
    }
    public void clientStopping() { closeClientRegistrations(); }
    public ClientBlueprintPlacementController placementController() { return placementController; }
    public ClientBlueprintCaptureController captureController() { return captureController; }
    public GuiScreen hudLayoutScreen(GuiScreen parent) {
        if (hud == null) throw new IllegalStateException("HUD尚未初始化");
        return hud.layoutScreen(parent);
    }

    /**
     * 右键空气：按工具身份分派。
     *
     * <p>潜行不再承担跨工具修饰：每个工具只有一个含义，潜行只在捕获工具内表示取消。</p>
     */
    @Override public void onArchitectToolUsed(ArchitectToolKind kind) {
        if (kind == null) return;
        switch (kind) {
            case CAPTURE:
                if (captureController != null) {
                    Minecraft.getMinecraft().displayGuiScreen(new ManagementTasksScreen(captureController,
                        () -> Minecraft.getMinecraft().displayGuiScreen(null)));
                }
                return;
            case MANAGE:
                if (placementController != null && captureController != null) {
                    Minecraft.getMinecraft().displayGuiScreen(
                        new ManagementHomeScreen(captureController, placementController));
                }
                return;
            case PROJECTION:
                if (projectionInteraction != null) projectionInteraction.use(true);
                return;
            default:
                throw new IllegalStateException("Unhandled architect tool air intent: " + kind);
        }
    }

    /** 右键方块：按工具身份分派；世界内放置模式只属于管理工具。 */
    @Override public boolean onArchitectToolUsedOnBlock(ArchitectToolKind kind) {
        if (kind == null) return false;
        Minecraft mc = Minecraft.getMinecraft();
        switch (kind) {
            case CAPTURE:
                if (captureController != null) captureController.advanceFromTool(mc.theWorld);
                return true;
            case MANAGE:
                if (placementController != null) placementController.toggleWorldMode();
                return true;
            case PROJECTION:
                return projectionInteraction != null && projectionInteraction.use(false);
            default:
                throw new IllegalStateException("Unhandled architect tool block intent: " + kind);
        }
    }

    @Override
    public void onProjectionReceipt(BlueprintPlacementProtocol.Receipt receipt) {
        if (placementController != null) {
            placementController.onProjectionReceipt(receipt);
        }
    }

    @Override
    public void onProjectionInvalidation(ObservationInvalidation invalidation) {
        if (placementController != null) {
            placementController.onObservationInvalidation(invalidation);
        }
    }

    @Override
    public void onProjectionView(BlueprintPlacementProtocol.View view) {
        if (placementController != null) {
            placementController.onProjectionView(view);
        }
    }

    @Override
    public void onBlueprintUploadStatus(BlueprintPlacementProtocol.UploadStatus status) {
        if (placementController != null) {
            placementController.onBlueprintUploadStatus(status);
        }
    }

    @Override
    public void onProjectionProgress(BlueprintPlacementProtocol.RunSnapshot snapshot, int sequence) {
        if (placementController != null) {
            placementController.onProjectionProgress(snapshot, sequence);
        }
    }

    @Override
    public void onCaptureSupplyProgress(BlueprintCaptureProtocol.SupplyProgress progress) {
        if (captureController != null) {
            captureController.onSupplyProgress(progress);
        }
    }

    @Override
    public void onBlueprintLimitResult(int effectiveMaxBytes) {
        ClientBlueprintLimitSync.acceptEffectiveLimit(effectiveMaxBytes);
        if (placementController != null) {
            placementController.onBlueprintLimitChanged();
        }
    }
}
