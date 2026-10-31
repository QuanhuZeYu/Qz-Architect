package club.heiqi.qz_architect.client;

import java.io.IOException;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

import net.minecraft.client.Minecraft;

import club.heiqi.qz_architect.client.ui.ToolText;
import club.heiqi.qz_architect.core.construction.ConstructionData;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.library.SharedContentAccess;
import club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent;

/** 每次按下一份意图、至多一个在途读取；后台只解释目标，世界与背包交互回客户端。 */
final class PlacementAssist {

    private final ClientRuntime runtime;
    private final Executor worker;
    private Intent pending, inFlight;
    private int cooldown;
    private int acceptedKeyboard = Integer.MIN_VALUE;

    PlacementAssist(ClientRuntime runtime, Executor worker) {
        this.runtime = runtime;
        this.worker = worker;
    }

    void mouseInput() {
        int button = org.lwjgl.input.Mouse.getEventButton();
        if (button >= 0 && org.lwjgl.input.Mouse.getEventButtonState()) acceptInput(button - 100);
    }

    void keyInput() {
        int code = org.lwjgl.input.Keyboard.getEventKey();
        if (!org.lwjgl.input.Keyboard.getEventKeyState()) {
            if (acceptedKeyboard == code) acceptedKeyboard = Integer.MIN_VALUE;
            return;
        }
        if (code != Minecraft.getMinecraft().gameSettings.keyBindUseItem.getKeyCode()) return;
        if (org.lwjgl.input.Keyboard.isRepeatEvent()) {
            // 已接纳的物理按压只启动一次；系统连发仍消费原版计数，直到释放。
            if (acceptedKeyboard == code) consumeInput(code);
            return;
        }
        acceptedKeyboard = acceptInput(code) ? code : Integer.MIN_VALUE;
    }

    private boolean acceptInput(int code) {
        net.minecraft.client.settings.KeyBinding use = Minecraft.getMinecraft().gameSettings.keyBindUseItem;
        if (use.getKeyCode() != code || !use.getIsKeyPressed() || !press()) return false;
        consumeInput(code);
        return true;
    }

    private void consumeInput(int code) {
        net.minecraft.client.settings.KeyBinding use = Minecraft.getMinecraft().gameSettings.keyBindUseItem;
        if (use.getKeyCode() != code) return;
        // 只消费本次已接纳的按下计数，并释放按住态，普通使用不会再执行或持续重播。
        use.isPressed();
        net.minecraft.client.settings.KeyBinding.setKeyBindState(code, false);
    }

    private boolean press() {
        Minecraft mc = Minecraft.getMinecraft();
        ClientInstanceWorkspace workspace = runtime.workspace();
        if (!eligible(mc) || !workspace.assisting().get()) return false;
        InstanceFacts facts = workspace.facts().get();
        PreviewSession preview = runtime.instancePreview(facts.id);
        InstanceView view = workspace.view(facts.id);
        if (preview == null || view == null || !view.enabled || view.opacity == 0 || preview.view != view) return false;
        PreviewPicking.Hit hit = PreviewPicking.strict(preview, mc.thePlayer.getPosition(1), mc.thePlayer.getLook(1),
            mc.playerController.getBlockReachDistance());
        if (hit == null) return false;
        if (pending != null || inFlight != null || cooldown > 0) return true;
        pending = new Intent(mc, facts, preview, hit, workspace.generation(), ForgeBlockContent.snapshot(),
            ClientPlacementCapabilities.revision(), runtime.resourcesRevision().get());
        // 单次动作仍遵循原版四 tick 使用间隔，不轮询按住状态或自动重试。
        cooldown = 4;
        return true;
    }

    void cancel() {
        if (pending != null) pending.cancelled = true;
        pending = null;
    }

    void tick() {
        if (cooldown > 0) cooldown--;
        Intent intent = pending;
        if (intent == null) return;
        if (!current(intent)) { cancel(); return; }
        if (intent.submitted) return;
        intent.submitted = true;
        inFlight = intent;
        feedback("assist_reading");
        try {
            worker.execute(() -> read(intent));
        } catch (RejectedExecutionException busy) {
            inFlight = null;
            cancel();
            feedback("assist_busy");
        }
    }

    private void read(Intent intent) {
        try {
            ConstructionData.Interpretation target = intent.lease.read(reader -> ClientTargetReader.explain(
                reader, intent.facts, intent.hit.local, intent.content, () -> !intent.cancelled));
            runtime.post(() -> complete(intent, target));
        } catch (java.util.concurrent.CancellationException cancelled) {
            runtime.post(() -> { if (pending == intent) cancel(); });
        } catch (IOException error) {
            runtime.post(() -> {
                if (pending != intent) return;
                cancel();
                feedback(error instanceof ClientTargetReader.CapacityGap ? "assist_budget" : "assist_read_failed");
            });
        } catch (RuntimeException | Error error) {
            runtime.post(() -> { if (pending == intent) cancel(); });
            throw error;
        } finally {
            // 取消后在途槽继续占用，后台归还后才接受下一读取，避免过时意图积压。
            runtime.post(() -> { if (inFlight == intent) inFlight = null; });
        }
    }

    private void complete(Intent intent, ConstructionData.Interpretation target) {
        if (pending != intent) return;
        if (!current(intent)) { cancel(); return; }
        // 结束读取资格再发普通玩家交互；服务器回执与原版预测不阻塞下一次点击。
        cancel();
        try {
            ClientPlacementCapabilities.Plan plan = ClientPlacementCapabilities.plan(target, intent.content);
            if (plan == null) { feedback("assist_unsupported"); return; }
            Minecraft mc = Minecraft.getMinecraft();
            PreviewPicking.Hit now = PreviewPicking.strict(intent.preview, mc.thePlayer.getPosition(1),
                mc.thePlayer.getLook(1), mc.playerController.getBlockReachDistance());
            if (now == null || !now.local.equals(intent.hit.local)) { feedback("assist_changed"); return; }
            feedback(ClientPlacementInteraction.place(mc, plan, now));
        } catch (IOException error) {
            feedback("assist_material_invalid");
        }
    }

    private boolean eligible(Minecraft mc) {
        InstanceFacts facts = runtime.workspace().facts().get();
        return mc.isSingleplayer() && mc.theWorld != null && mc.thePlayer != null && mc.playerController != null
            && mc.currentScreen == null && mc.inGameHasFocus && !mc.thePlayer.isUsingItem() && facts != null
            && facts.dimension == mc.thePlayer.dimension && runtime.session() != null
            && runtime.session().ready() && !runtime.toolController().moving(facts.id);
    }

    private boolean current(Intent intent) {
        Minecraft mc = Minecraft.getMinecraft();
        InstanceFacts latest = runtime.session() == null ? null : runtime.session().instances().find(intent.facts.id);
        return latest != null && latest.revision == intent.facts.revision && latest.transform == intent.facts.transform
            && latest.content.equals(intent.facts.content)
            && eligible(mc) && runtime.workspace().assisting().get() && mc.theWorld == intent.world
            && mc.thePlayer == intent.player && runtime.workspace().generation() == intent.generation
            && runtime.instancePreview(intent.facts.id) == intent.preview && intent.preview.generation == intent.previewGeneration
            && intent.lease != null && intent.lease.valid() && intent.preview.lease == intent.lease
            && ForgeBlockContent.currentRevision() == intent.content.revision()
            && ClientPlacementCapabilities.revision() == intent.capabilityRevision
            && runtime.resourcesRevision().get() == intent.resources;
    }

    private void feedback(String key) {
        String message = ToolText.text(key);
        runtime.workspace().feedback(message);
        ClientRuntime.tell(message);
    }

    private static final class Intent {
        final Object world, player;
        final InstanceFacts facts;
        final PreviewSession preview;
        final PreviewPicking.Hit hit;
        final SharedContentAccess.Lease lease;
        final ForgeBlockContent content;
        final long generation, previewGeneration, capabilityRevision;
        final int resources;
        boolean submitted;
        volatile boolean cancelled;

        Intent(Minecraft mc, InstanceFacts facts, PreviewSession preview, PreviewPicking.Hit hit, long generation,
            ForgeBlockContent content, long capabilityRevision, int resources) {
            world = mc.theWorld;
            player = mc.thePlayer;
            this.facts = facts;
            this.preview = preview;
            this.hit = hit;
            this.generation = generation;
            previewGeneration = preview.generation;
            lease = preview.lease;
            this.content = content;
            this.capabilityRevision = capabilityRevision;
            this.resources = resources;
        }
    }
}
