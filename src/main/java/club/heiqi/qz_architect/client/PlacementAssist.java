package club.heiqi.qz_architect.client;

import java.io.IOException;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

import net.minecraft.client.Minecraft;
import net.minecraft.client.settings.KeyBinding;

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
    private KeyBinding inputBinding;
    private int inputCode = Integer.MIN_VALUE;
    private long inputGeneration;
    private boolean inputConsumed;

    PlacementAssist(ClientRuntime runtime, Executor worker) {
        this.runtime = runtime;
        this.worker = worker;
    }

    boolean mouseInput(int button, boolean down) {
        KeyBinding use = useBinding();
        int code = button - 100;
        if (button < 0 || use.getKeyCode() != code) return false;
        if (!down) {
            if (!sameInput(use, code)) return false;
            boolean consumed = inputConsumed;
            clearInput();
            return consumed;
        }
        // Forge 在原版写 KeyBinding 之前发布；已接纳时由调用方同步取消事件，阻止普通使用重播。
        return acceptInput(use, code, false);
    }

    void keyInput() {
        KeyBinding use = useBinding();
        int code = org.lwjgl.input.Keyboard.getEventKey();
        if (use.getKeyCode() != code) return;
        if (!org.lwjgl.input.Keyboard.getEventKeyState()) {
            if (sameInput(use, code)) clearInput();
            return;
        }
        if (org.lwjgl.input.Keyboard.isRepeatEvent()) {
            if (sameInput(use, code) && inputConsumed) consumeInput(use, code);
            return;
        }
        if (acceptInput(use, code, true)) consumeInput(use, code);
    }

    private KeyBinding useBinding() {
        KeyBinding use = Minecraft.getMinecraft().gameSettings.keyBindUseItem;
        if (inputBinding != null && (inputBinding != use || inputCode != use.getKeyCode()
            || inputGeneration != runtime.workspace().generation())) cancel();
        return use;
    }

    private boolean sameInput(KeyBinding use, int code) {
        return inputBinding == use && inputCode == code;
    }

    private boolean acceptInput(KeyBinding use, int code, boolean requiresFocus) {
        if (sameInput(use, code)) return inputConsumed;
        inputBinding = use;
        inputCode = code;
        inputGeneration = runtime.workspace().generation();
        // 键盘仍在 FML 的原版接纳之后；鼠标仅由上游未取消的世界输入事件提供资格。
        inputConsumed = (!requiresFocus || Minecraft.getMinecraft().inGameHasFocus && use.getIsKeyPressed())
            && press(use, code, requiresFocus);
        return inputConsumed;
    }

    private void consumeInput(KeyBinding use, int code) {
        if (Minecraft.getMinecraft().gameSettings.keyBindUseItem != use || use.getKeyCode() != code) return;
        use.isPressed();
        KeyBinding.setKeyBindState(code, false);
    }

    private void clearInput() {
        inputBinding = null;
        inputCode = Integer.MIN_VALUE;
        inputConsumed = false;
    }

    private boolean press(KeyBinding use, int code, boolean requiresFocus) {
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
            ClientPlacementCapabilities.revision(), runtime.resourcesRevision().get(), use, code, requiresFocus);
        // 单次动作仍遵循原版四 tick 使用间隔，不轮询按住状态或自动重试。
        cooldown = 4;
        return true;
    }

    void cancel() {
        clearInput();
        discardIntent();
    }

    private void discardIntent() {
        if (pending != null) pending.cancelled = true;
        pending = null;
    }

    void tick() {
        useBinding();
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
            discardIntent();
            feedback("assist_busy");
        }
    }

    private void read(Intent intent) {
        try {
            ConstructionData.Interpretation target = intent.lease.read(reader -> ClientTargetReader.explain(
                reader, intent.facts, intent.hit.local, intent.content, () -> !intent.cancelled));
            runtime.post(() -> complete(intent, target));
        } catch (java.util.concurrent.CancellationException cancelled) {
            runtime.post(() -> { if (pending == intent) discardIntent(); });
        } catch (IOException error) {
            runtime.post(() -> {
                if (pending != intent) return;
                discardIntent();
                feedback(error instanceof ClientTargetReader.CapacityGap ? "assist_budget" : "assist_read_failed");
            });
        } catch (RuntimeException | Error error) {
            runtime.post(() -> { if (pending == intent) discardIntent(); });
            throw error;
        } finally {
            // 取消后在途槽继续占用，后台归还后才接受下一读取，避免过时意图积压。
            runtime.post(() -> { if (inFlight == intent) inFlight = null; });
        }
    }

    private void complete(Intent intent, ConstructionData.Interpretation target) {
        if (pending != intent) return;
        if (!current(intent)) { cancel(); return; }
        // 结束读取资格再发普通玩家交互；按下归属保留到释放，异步完成不会变成第二次按下。
        discardIntent();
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
            && mc.currentScreen == null && !mc.thePlayer.isUsingItem() && facts != null
            && facts.dimension == mc.thePlayer.dimension && runtime.session() != null
            && runtime.session().ready() && !runtime.toolController().moving(facts.id);
    }

    private boolean current(Intent intent) {
        Minecraft mc = Minecraft.getMinecraft();
        InstanceFacts latest = runtime.session() == null ? null : runtime.session().instances().find(intent.facts.id);
        return latest != null && latest.revision == intent.facts.revision && latest.transform == intent.facts.transform
            && latest.content.equals(intent.facts.content)
            && eligible(mc) && runtime.workspace().assisting().get() && mc.theWorld == intent.world
            && mc.gameSettings.keyBindUseItem == intent.binding && intent.binding.getKeyCode() == intent.bindingCode
            && (!intent.requiresFocus || mc.inGameHasFocus)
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
        final KeyBinding binding;
        final int bindingCode;
        final boolean requiresFocus;
        boolean submitted;
        volatile boolean cancelled;

        Intent(Minecraft mc, InstanceFacts facts, PreviewSession preview, PreviewPicking.Hit hit, long generation,
            ForgeBlockContent content, long capabilityRevision, int resources, KeyBinding binding, int bindingCode,
            boolean requiresFocus) {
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
            this.binding = binding;
            this.bindingCode = bindingCode;
            this.requiresFocus = requiresFocus;
        }
    }
}
