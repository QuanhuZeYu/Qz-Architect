package club.heiqi.qz_architect.client.runtime;

import java.net.URL;
import java.security.CodeSource;

import com.google.gson.JsonArray;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;

import club.heiqi.qz_architect.ClientProxy;
import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.Tags;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.projection.SupplyMode;
import club.heiqi.qz_architect.client.ClientBlueprintCaptureController;
import club.heiqi.qz_architect.client.ClientBlueprintPlacementController;
import club.heiqi.qz_architect.client.capture.CaptureRegion;
import club.heiqi.qz_architect.client.placement.ClientPlacementSession;
import club.heiqi.qz_architect.client.screen.BlueprintBrowserScreen;
import club.heiqi.qz_architect.client.screen.BlueprintUi;
import club.heiqi.qz_architect.network.ArchitectTransport;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProjectionReadout;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.Receipt;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ResultDetail;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunIdentity;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunOutcome;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.RunSnapshot;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.SupplySnapshot;
import club.heiqi.uilib.host.client.font.MinecraftFontServices;
import club.heiqi.uilib.host.client.font.VanillaFontOptions;
import club.heiqi.uilib.ui.host.minecraft.MinecraftSceneScreen;
import club.heiqi.uilib.ui.scene.layout.LayoutBox;
import club.heiqi.uilib.ui.scene.semantics.SceneSemanticId;
import club.heiqi.uilib.ui.scene.semantics.SceneSemanticSnapshot;
import club.heiqi.uilib.ui.scene.semantics.SceneSemantics;
import cpw.mods.fml.common.Loader;
import cpw.mods.fml.common.ModContainer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import org.lwjgl.opengl.Display;

/** 仅在客户端请求批次读取正式公开事实；返回脱离 UI 对象的 JSON 值，磁盘与摘要归后台。 */
final class RuntimeProbeSnapshot {
    private static final int MAX_ENTRIES = 2048;
    private static final int MAX_PROJECTIONS = 128;
    private static final int MAX_MATERIALS = 128;
    private RuntimeProbeSnapshot() { }

    static JsonObject capture(ClientProxy proxy, Minecraft mc) {
        JsonObject root = new JsonObject();
        root.addProperty("architectVersion", Tags.VERSION);
        ModContainer uilib = Loader.instance().getIndexedModList().get("qz_uilib");
        root.addProperty("uilibVersion", uilib == null ? null : uilib.getVersion());
        root.addProperty("uilibVersionReason", uilib == null ? "Loader 未报告 qz_uilib" : "Loader 已加载 ModContainer");
        JsonArray artifacts = new JsonArray();
        artifacts.add(artifact("architect", QzArchitect.class));
        artifacts.add(artifact("uilibMinecraft", MinecraftSceneScreen.class));
        artifacts.add(artifact("uilibCore", SceneSemantics.class));
        root.add("artifacts", artifacts);
        root.add("client", section(() -> client(mc)));
        root.add("presentation", section(() -> presentation(mc)));
        root.add("page", section(() -> page(mc.currentScreen)));
        root.add("placement", section(() -> placement(proxy.placementController())));
        root.add("capture", section(() -> captureController(proxy.captureController(), mc)));
        root.addProperty("transport", ArchitectTransport.probeSnapshot());
        return root;
    }

    private static JsonObject section(java.util.function.Supplier<JsonObject> read) {
        try { return read.get(); }
        catch (RuntimeException | LinkageError failure) {
            JsonObject value = new JsonObject();
            value.addProperty("unavailableReason", failure.getClass().getSimpleName() + ": " + failure.getMessage());
            return value;
        }
    }

    private static JsonObject artifact(String name, Class<?> type) {
        JsonObject value = new JsonObject();
        value.addProperty("name", name);
        value.addProperty("loadedClass", type.getName());
        try {
            CodeSource source = type.getProtectionDomain().getCodeSource();
            URL location = source == null ? null : source.getLocation();
            value.addProperty("codeSource", location == null ? null : location.toExternalForm());
            value.addProperty("hashState", location == null ? "unavailable" : "pending_background_io");
        } catch (SecurityException failure) {
            value.addProperty("hashState", "unavailable");
            value.addProperty("reason", failure.getClass().getSimpleName());
        }
        return value;
    }

    private static JsonObject client(Minecraft mc) {
        JsonObject value = new JsonObject();
        value.addProperty("screenClass", mc.currentScreen == null ? null : mc.currentScreen.getClass().getName());
        value.addProperty("worldLoaded", mc.theWorld != null);
        value.addProperty("playerPresent", mc.thePlayer != null);
        value.addProperty("connectionPresent", mc.getNetHandler() != null);
        value.addProperty("integratedServer", mc.isIntegratedServerRunning());
        if (mc.theWorld != null && mc.theWorld.provider != null) {
            value.addProperty("dimension", mc.theWorld.provider.dimensionId);
            value.addProperty("worldRemote", mc.theWorld.isRemote);
        }
        // 不读取 session/access token、服务器地址、玩家账户或启动参数。
        return value;
    }

    private static JsonObject presentation(Minecraft mc) {
        JsonObject value = new JsonObject();
        value.addProperty("framebufferWidth", mc.displayWidth);
        value.addProperty("framebufferHeight", mc.displayHeight);
        if (mc.gameSettings != null) {
            value.addProperty("guiScaleSetting", mc.gameSettings.guiScale);
            value.addProperty("language", mc.gameSettings.language);
            value.addProperty("unicodeFontSetting", mc.gameSettings.forceUnicodeFont);
        }
        if (mc.currentScreen != null) {
            value.addProperty("guiWidth", mc.currentScreen.width);
            value.addProperty("guiHeight", mc.currentScreen.height);
        }
        value.addProperty("windowCreated", Display.isCreated());
        if (Display.isCreated()) {
            value.addProperty("windowWidth", Display.getWidth());
            value.addProperty("windowHeight", Display.getHeight());
            value.addProperty("windowActive", Display.isActive());
        }
        value.addProperty("architectDark", BlueprintUi.dark());
        value.addProperty("themeObservation", "architectDark 为页面显式色彩选择；不反射读取其他域的 ThemeConfiguration");
        try {
            value.addProperty("fontGeneration", MinecraftFontServices.fontGeneration());
            value.addProperty("fontResourceRevision", MinecraftFontServices.resourceRevision());
            value.addProperty("replaceVanillaFont", VanillaFontOptions.enabled());
            value.addProperty("aggressiveBatching", VanillaFontOptions.aggressiveBatching());
            value.add("fontPresentation", RuntimeProbeFiles.GSON.toJsonTree(MinecraftFontServices.shared().presentationStats()));
            JsonArray candidates = new JsonArray();
            int count = 0;
            for (String candidate : VanillaFontOptions.candidates()) {
                if (count++ >= 64) break;
                candidates.add(new com.google.gson.JsonPrimitive(candidate));
            }
            value.add("fontCandidates", candidates);
            value.addProperty("fontCandidatesTotal", VanillaFontOptions.candidates().size());
        } catch (RuntimeException failure) {
            value.addProperty("fontUnavailableReason", failure.getClass().getSimpleName() + ": " + failure.getMessage());
        }
        return value;
    }

    private static JsonObject page(GuiScreen screen) {
        JsonObject result = new JsonObject();
        result.addProperty("class", screen == null ? null : screen.getClass().getName());
        if (screen instanceof BlueprintBrowserScreen) {
            result.add("library", RuntimeProbeFiles.GSON.toJsonTree(((BlueprintBrowserScreen) screen).libraryRuntimeSnapshot()));
        }
        if (!(screen instanceof MinecraftSceneScreen)) {
            result.addProperty("semanticsUnavailableReason", screen == null ? "当前没有 GUI" : "当前不是正式 MinecraftSceneScreen");
            return result;
        }
        SceneSemanticSnapshot snapshot = ((MinecraftSceneScreen) screen).semantics();
        result.addProperty("revision", snapshot.revision);
        result.addProperty("focused", id(snapshot.focused));
        result.addProperty("currentModal", id(snapshot.currentModal));
        result.addProperty("entriesTotal", snapshot.entries.size());
        result.addProperty("entriesLimit", MAX_ENTRIES);
        JsonArray entries = new JsonArray();
        int count = 0;
        for (SceneSemanticSnapshot.Entry entry : snapshot.entries) {
            if (count++ >= MAX_ENTRIES) break;
            JsonObject value = new JsonObject();
            value.addProperty("id", id(entry.id));
            value.addProperty("parent", id(entry.parent));
            value.add("values", RuntimeProbeFiles.GSON.toJsonTree(entry.values));
            value.addProperty("enabled", entry.enabled);
            value.addProperty("focusable", entry.focusable);
            value.addProperty("focused", entry.focused);
            value.addProperty("rangeInteractive", entry.rangeInteractive);
            value.addProperty("offscreen", entry.offscreen);
            value.add("box", box(entry.box));
            value.add("clip", box(entry.clip));
            JsonArray actions = new JsonArray();
            for (SceneSemantics.Action action : entry.actions) actions.add(new com.google.gson.JsonPrimitive(action.name()));
            value.add("actions", actions);
            value.add("labelledBy", ids(entry.labelledBy));
            value.add("describedBy", ids(entry.describedBy));
            entries.add(value);
        }
        result.add("entries", entries);
        result.addProperty("entriesTruncated", snapshot.entries.size() > MAX_ENTRIES);
        if (snapshot.entries.isEmpty()) result.addProperty("semanticsUnavailableReason", "Host 尚未发布非空呈现语义，或页面已关闭");
        return result;
    }

    private static JsonObject placement(ClientBlueprintPlacementController controller) {
        JsonObject result = new JsonObject();
        if (controller == null) { result.addProperty("unavailableReason", "placementController 尚未建立"); return result; }
        result.addProperty("selectedProjectionId", controller.getCurrentProjectionId());
        result.addProperty("worldModeActive", controller.isWorldModeActive());
        result.addProperty("moving", controller.isMoving());
        result.addProperty("progressLine", controller.getBuildProgressLine().get());
        result.addProperty("progressStage", controller.getBuildProgressStage().get());
        result.add("lastFailureDetail", detail(controller.getLastFailureDetail()));
        result.add("run", run(controller.getPlacementProgress()));
        ClientPlacementSession draft = controller.getSession();
        if (draft == null) result.addProperty("draftUnavailableReason", "当前没有本地蓝图草稿");
        else {
            JsonObject data = new JsonObject();
            data.addProperty("fileName", draft.getFileName());
            data.addProperty("dimension", draft.getDimension());
            data.addProperty("requestId", draft.getRequestId());
            data.addProperty("editable", draft.isEditable());
            data.addProperty("submitting", draft.isSubmitting());
            data.addProperty("placementMode", draft.getPlacementMode().name());
            data.addProperty("force", draft.isForce());
            data.addProperty("layerOrder", ClientBlueprintPlacementController.describeLayerOrder(draft.getLayerOrder()));
            data.addProperty("minX", draft.getBounds().minX());
            data.addProperty("minY", draft.getBounds().minY());
            data.addProperty("minZ", draft.getBounds().minZ());
            data.addProperty("maxX", draft.getBounds().maxX());
            data.addProperty("maxY", draft.getBounds().maxY());
            data.addProperty("maxZ", draft.getBounds().maxZ());
            BlueprintHeader header = draft.getBlueprint().getHeader();
            data.addProperty("blueprintId", header.getId().toString());
            data.addProperty("name", header.getName());
            data.addProperty("sizeX", header.getSizeX());
            data.addProperty("sizeY", header.getSizeY());
            data.addProperty("sizeZ", header.getSizeZ());
            result.add("draft", data);
        }
        JsonArray supplies = new JsonArray();
        for (SupplyMode mode : SupplyMode.values()) {
            JsonObject slot = new JsonObject();
            slot.addProperty("mode", mode.name());
            slot.addProperty("pending", controller.isSupplyRequestPending(mode));
            SupplySnapshot supply = controller.getSupplySnapshot(mode);
            slot.add("snapshot", supply(supply));
            slot.add("receipt", receipt(controller.getSupplyReceipt(mode)));
            if (supply == null && controller.getSupplyReceipt(mode) == null) slot.addProperty("unavailableReason", "当前供料槽没有读数或回执");
            supplies.add(slot);
        }
        result.add("supplySlots", supplies);
        BlueprintPlacementProtocol.View view = controller.getProjectionView();
        if (view == null) result.addProperty("viewUnavailableReason", "尚未收到被采纳的服务端清单");
        else {
            result.addProperty("viewRevision", view.getRevision());
            result.addProperty("projectionsTotal", view.getProjections().size());
            JsonArray projections = new JsonArray();
            int count = 0;
            for (ProjectionReadout row : view.getProjections()) {
                if (count++ >= MAX_PROJECTIONS) break;
                JsonObject value = new JsonObject();
                value.addProperty("id", row.getId());
                value.addProperty("state", row.getState().name());
                value.addProperty("dimension", row.getDimension());
                value.addProperty("done", row.getDone());
                value.addProperty("total", row.getTotal());
                value.addProperty("budgetStatus", row.getBudgetStatus().name());
                value.addProperty("demandStatus", row.getDemandStatus().name());
                value.add("identity", identity(row.getIdentity()));
                value.add("run", run(row.getRun()));
                value.add("outcome", outcome(row.getOutcome()));
                value.add("observation", RuntimeProbeFiles.GSON.toJsonTree(row.getObservation()));
                JsonArray materials = new JsonArray();
                int materialCount = 0;
                for (ProjectionReadout.MaterialLine line : row.getMaterials()) {
                    if (materialCount++ >= MAX_MATERIALS) break;
                    materials.add(RuntimeProbeFiles.GSON.toJsonTree(line));
                }
                value.add("materials", materials);
                value.addProperty("materialsTotal", row.getMaterials().size());
                value.addProperty("materialsTruncated", row.getMaterials().size() > MAX_MATERIALS);
                projections.add(value);
            }
            result.add("projections", projections);
            result.addProperty("projectionsTruncated", view.getProjections().size() > MAX_PROJECTIONS);
        }
        result.addProperty("generalReceiptUnavailableReason", "controller 未公开通用历史回执；供料回执和当前运行仅限上述公开事实");
        return result;
    }

    private static JsonObject captureController(ClientBlueprintCaptureController controller, Minecraft mc) {
        JsonObject value = new JsonObject();
        if (controller == null) { value.addProperty("unavailableReason", "captureController 尚未建立"); return value; }
        value.addProperty("statusLine", controller.getStatusLine().get());
        value.addProperty("supplyLine", controller.getSupplyLine().get());
        value.addProperty("previewActive", controller.hasPreviewFor(mc.theWorld));
        CaptureRegion region = controller.getPreviewRegion();
        if (region != null) {
            value.addProperty("minX", region.minX()); value.addProperty("minY", region.minY()); value.addProperty("minZ", region.minZ());
            value.addProperty("maxX", region.maxX()); value.addProperty("maxY", region.maxY()); value.addProperty("maxZ", region.maxZ());
        } else value.addProperty("regionUnavailableReason", "当前没有公开捕获预览区域");
        value.addProperty("requestIdentityUnavailableReason", "captureController 未公开 pendingRequestId；不反射私有字段");
        return value;
    }

    private static com.google.gson.JsonElement identity(RunIdentity value) {
        if (value == null) return JsonNull.INSTANCE;
        JsonObject result = new JsonObject();
        result.addProperty("epoch", value.getEpoch()); result.addProperty("projectionId", value.getProjectionId());
        result.addProperty("operation", value.getOperation()); result.addProperty("attempt", value.getAttempt());
        result.addProperty("supplyMode", value.getSupplyMode() == null ? null : value.getSupplyMode().name());
        return result;
    }
    private static com.google.gson.JsonElement run(RunSnapshot value) {
        if (value == null) return JsonNull.INSTANCE;
        JsonObject result = new JsonObject();
        result.add("identity", identity(value.getIdentity())); result.addProperty("phase", value.getPhase().name());
        result.addProperty("stage", value.getStage().name()); result.addProperty("done", value.getDone());
        result.addProperty("total", value.getTotal()); result.addProperty("revision", value.getRevision());
        result.addProperty("wait", value.getWait().name()); result.addProperty("waitedMillis", value.getWaitedMillis());
        result.add("firstFailure", detail(value.getFirstFailure()));
        return result;
    }
    private static com.google.gson.JsonElement outcome(RunOutcome value) {
        if (value == null) return JsonNull.INSTANCE;
        JsonObject result = new JsonObject(); result.add("identity", identity(value.getIdentity()));
        result.addProperty("phase", value.getPhase().name()); result.addProperty("status", value.getStatus().name());
        result.add("detail", detail(value.getDetail())); return result;
    }
    private static com.google.gson.JsonElement detail(ResultDetail value) {
        if (value == null) return JsonNull.INSTANCE;
        JsonObject result = new JsonObject(); result.addProperty("kind", value.getKind().name());
        result.addProperty("x", value.getX()); result.addProperty("y", value.getY()); result.addProperty("z", value.getZ());
        return result;
    }
    private static com.google.gson.JsonElement supply(SupplySnapshot value) {
        if (value == null) return JsonNull.INSTANCE;
        JsonObject result = new JsonObject(); result.addProperty("requestId", value.getRequestId());
        result.addProperty("mode", value.getMode().name()); result.add("identity", identity(value.getIdentity()));
        result.add("run", run(value.getRun())); result.add("outcome", outcome(value.getOutcome())); return result;
    }
    private static com.google.gson.JsonElement receipt(Receipt value) {
        if (value == null) return JsonNull.INSTANCE;
        JsonObject result = new JsonObject(); result.addProperty("requestId", value.getRequestId());
        result.addProperty("projectionId", value.getProjectionId()); result.addProperty("operation", value.getOperation().name());
        result.addProperty("status", value.getStatus().name()); result.add("run", identity(value.getRun()));
        result.add("outcome", outcome(value.getOutcome())); result.add("detail", detail(value.getDetail()));
        result.addProperty("revision", value.getRevision()); return result;
    }
    private static String id(SceneSemanticId value) { return value == null ? null : value.toString(); }
    private static JsonArray ids(java.util.List<SceneSemanticId> values) {
        JsonArray result = new JsonArray(); for (SceneSemanticId value : values) result.add(new com.google.gson.JsonPrimitive(id(value))); return result;
    }
    private static com.google.gson.JsonElement box(LayoutBox box) {
        if (box == null) return JsonNull.INSTANCE;
        JsonObject value = new JsonObject(); value.addProperty("x", box.x); value.addProperty("y", box.y);
        value.addProperty("width", box.width); value.addProperty("height", box.height); return value;
    }
}
