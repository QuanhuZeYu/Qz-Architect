package club.heiqi.qz_architect.client.ui;

import java.io.IOException;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.ItemStack;
import net.minecraft.world.World;

import club.heiqi.qz_architect.client.ClientRuntime;
import club.heiqi.qz_architect.core.instance.Materials;
import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.qz_architect.core.tool.SingleplayerSession;
import club.heiqi.qz_architect.platform.forge.instance.ForgeStoredItems;
import club.heiqi.uilib.host.client.image.MinecraftImageServices;
import club.heiqi.uilib.host.client.image.MinecraftItemSource;
import club.heiqi.uilib.ui.host.minecraft.MinecraftSceneScreen;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.image.ImageSource;

/** 游戏入口保留点选身份与屏幕生命周期，呈现复用同一 InstancePanel。 */
final class InstancePage {

    private InstancePage() {}

    static void open(ClientRuntime client, UUID instance, String feedback) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.theWorld == null || mc.thePlayer == null) return;
        GuiScreen origin = mc.currentScreen;
        World world = mc.theWorld;
        EntityPlayer player = mc.thePlayer;
        int dimension = player.dimension;
        SingleplayerSession session = client.session();
        client.enqueueUi(() -> {
            if (mc.currentScreen != origin || mc.theWorld != world
                || mc.thePlayer != player
                || player.dimension != dimension
                || client.session() != session
                || session == null
                || !session.ready()) return;
            mc.displayGuiScreen(null);
            mc.displayGuiScreen(new Screen(client, instance, feedback));
        });
    }

    static InstancePanel panel(ScenePageContext page, ClientRuntime client, UUID instance, Runnable leave) {
        client.workspace().select(instance);
        return new InstancePanel(page, new GamePort(client), instance, ToolText::trackedText, leave);
    }

    private static final class Screen extends MinecraftSceneScreen {

        private final ClientRuntime client;
        private final Surface[] surface;

        Screen(ClientRuntime client, UUID instance, String feedback) {
            this(client, instance, feedback, new Surface[1]);
        }

        private Screen(ClientRuntime client, UUID instance, String feedback, Surface[] surface) {
            super(client.uiDomain(), page -> surface[0] = new Surface(page, client, instance, feedback));
            this.client = client;
            this.surface = surface;
        }

        @Override
        public void updateScreen() {
            super.updateScreen();
            client.post(() -> { if (surface[0] != null) surface[0].poll(); });
        }

        @Override
        public boolean doesGuiPauseGame() {
            return false;
        }

        @Override
        public void drawDefaultBackground() {
            if (Minecraft.getMinecraft().theWorld == null) super.drawDefaultBackground();
        }
    }

    private static final class Surface implements AutoCloseable {

        private final ClientRuntime client;
        private final InstancePanel panel;

        Surface(ScenePageContext page, ClientRuntime client, UUID instance, String feedback) {
            this.client = client;
            panel = InstancePage.panel(page, client, instance, this::leave);
            // 关屏由 scene scope 在状态域内释放；GuiScreen 回调中直接清理会在 Signal 写入时中断关屏。
            page.own(this);
            page.mountOwned(panel.node());
            panel.poll();
            panel.feedback(feedback);
        }

        void poll() {
            panel.poll();
        }

        private void leave() {
            client.enqueueUi(() -> {
                GuiScreen active = Minecraft.getMinecraft().currentScreen;
                if (active instanceof Screen && ((Screen) active).surface[0] == this) Minecraft.getMinecraft()
                    .displayGuiScreen(null);
            });
        }

        @Override
        public void close() {
            panel.close();
        }
    }

    /** 固定本次点选的世界、玩家、维度与会话身份，旧页面回执在身份失效后丢弃。 */
    private static final class GamePort implements InstancePort {

        private final ClientRuntime client;
        private final SingleplayerSession session;
        private final World world;
        private final EntityPlayer player;
        private final int dimension;
        private final HorizontalFacing forward;
        private final Map<String, MaterialDisplay> materials = new LinkedHashMap<>(16, .75f, true);
        private long materialBytes;

        GamePort(ClientRuntime client) {
            this.client = client;
            Minecraft mc = Minecraft.getMinecraft();
            world = mc.theWorld;
            player = mc.thePlayer;
            dimension = player.dimension;
            session = client.session();
            forward = HorizontalFacing.fromYaw(player.rotationYaw);
        }

        @Override
        public SingleplayerSession session() {
            return session;
        }

        @Override
        public club.heiqi.qz_architect.client.ClientInstanceWorkspace workspace() {
            return client.workspace();
        }

        @Override
        public boolean canAssist() { return current(); }

        @Override
        public int dimension() {
            return dimension;
        }

        @Override
        public boolean current() {
            Minecraft mc = Minecraft.getMinecraft();
            return mc.theWorld == world && mc.thePlayer == player
                && player.dimension == dimension
                && client.session() == session;
        }

        @Override
        public boolean creative() {
            return player.capabilities.isCreativeMode;
        }

        @Override
        public void post(Runnable action) {
            client.post(action);
        }

        @Override
        public String materialName(MaterialDemand.Row material) {
            ToolText.track();
            MaterialDisplay display = materialDisplay(material);
            if (display.stack == null) return MaterialItemView.fallbackName(material, display.problem);
            try {
                return display.stack.getDisplayName();
            } catch (RuntimeException failure) {
                return MaterialItemView.fallbackName(material, displayFailure(material, "物品名称读取失败", failure));
            }
        }

        @Override
        public String materialTooltip(MaterialDemand.Row material) {
            ToolText.track();
            MaterialDisplay display = materialDisplay(material);
            if (display.stack == null) return MaterialItemView.fallbackName(material, display.problem);
            try {
                Minecraft mc = Minecraft.getMinecraft();
                StringBuilder text = new StringBuilder();
                for (Object line : display.stack.getTooltip(player, mc.gameSettings.advancedItemTooltips)) {
                    if (text.length() > 0) text.append('\n');
                    // 卡片与背包组件接收纯文字；图标原生格式仍由 UILib 图片服务维护。
                    text.append(net.minecraft.util.StringUtils.stripControlCodes(String.valueOf(line)));
                }
                return text.toString();
            } catch (RuntimeException failure) {
                return MaterialItemView.fallbackName(material, displayFailure(material, "物品提示读取失败", failure));
            }
        }

        /** 只缓存精确物品，不缓存语言文字；工作集有界，数量与语言更新复用宿主栈。 */
        private MaterialDisplay materialDisplay(MaterialDemand.Row material) {
            String key = material.key();
            MaterialDisplay existing = materials.get(key);
            if (existing != null && (existing.material == material || existing.material.compareItem(material) == 0)) {
                existing.material = material;
                return existing;
            }
            if (existing != null) {
                materials.remove(key);
                materialBytes -= existing.material.memoryBytes();
            }
            MaterialDisplay display;
            try {
                ItemStack stack = ForgeStoredItems.restore(material);
                display = new MaterialDisplay(material, stack, new MinecraftItemSource(stack), "");
            } catch (IOException | RuntimeException failure) {
                String problem = displayFailure(material, "物品资料恢复失败", failure);
                display = new MaterialDisplay(material, null, MaterialItemView.unavailable(material, problem), problem);
            }
            Iterator<MaterialDisplay> oldest = materials.values()
                .iterator();
            int limit = MaterialDemand.MAX_ROWS + Materials.MAX_ROWS + Materials.MAX_SOURCES + 1;
            long byteLimit = MaterialDemand.MAX_PAGE_BYTES + Materials.MAX_PAGE_BYTES + MaterialDemand.MAX_DATA_BYTES;
            while (oldest.hasNext()
                && (materials.size() >= limit || materialBytes + material.memoryBytes() > byteLimit)) {
                MaterialDisplay removed = oldest.next();
                materialBytes -= removed.material.memoryBytes();
                oldest.remove();
            }
            materials.put(key, display);
            materialBytes += material.memoryBytes();
            return display;
        }

        private String displayFailure(MaterialDemand.Row material, String stage, Exception failure) {
            org.apache.logging.log4j.LogManager.getLogger("Qz-Architect")
                .error(
                    stage + " identity=" + material.identity + " damage=" + material.damage + " key=" + material.key(),
                    failure);
            return stage + "："
                + failure.getClass()
                    .getSimpleName()
                + (failure.getMessage() == null ? "" : "：" + failure.getMessage());
        }

        private static final class MaterialDisplay {

            MaterialDemand.Row material;
            final ItemStack stack;
            final ImageSource image;
            final String problem;

            MaterialDisplay(MaterialDemand.Row material, ItemStack stack, ImageSource image, String problem) {
                this.material = material;
                this.stack = stack;
                this.image = image;
                this.problem = problem;
            }
        }

        @Override
        public club.heiqi.uilib.ui.scene.image.ImageService images() {
            return MinecraftImageServices.shared()
                .images();
        }

        @Override
        public ImageSource materialImage(MaterialDemand.Row material) {
            return materialDisplay(material).image;
        }

        @Override
        public HorizontalFacing forward() {
            return forward;
        }

        @Override
        public String previewProblem(UUID instance) {
            return client.previewProblem(instance);
        }

        @Override
        public boolean previewFailed(UUID instance) {
            return client.previewFailed(instance);
        }

        @Override
        public void retryPreview(UUID instance) {
            client.retryPreview(instance);
        }

        @Override
        public boolean canGrab() {
            return current() && client.toolController()
                .canGrab();
        }

        @Override
        public void grab(UUID instance, java.util.function.BooleanSupplier active,
            java.util.function.Consumer<String> failure) {
            Minecraft mc = Minecraft.getMinecraft();
            GuiScreen origin = mc.currentScreen;
            client.enqueueUi(() -> {
                if (!active.getAsBoolean() || !current() || mc.currentScreen != origin) return;
                try {
                    client.toolController()
                        .beginMove(instance);
                    mc.displayGuiScreen(null);
                } catch (IllegalArgumentException | IllegalStateException error) {
                    client.post(
                        () -> { if (current() && mc.currentScreen == origin) failure.accept(error.getMessage()); });
                }
            });
        }
    }
}
