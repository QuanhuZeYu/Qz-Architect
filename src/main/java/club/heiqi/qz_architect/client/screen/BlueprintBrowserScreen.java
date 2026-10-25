package club.heiqi.qz_architect.client.screen;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

import club.heiqi.qz_architect.client.ClientBlueprintPlacementController;
import club.heiqi.qz_architect.client.placement.BlueprintFileLoader;
import club.heiqi.qz_architect.client.ui.ArchitectClientRuntime;
import club.heiqi.uilib.ui.host.minecraft.MinecraftSceneScreen;
import net.minecraft.client.Minecraft;

/** 本地蓝图库平台入口。宿主只负责导航和生命周期，档案事实及文件事务归 LibraryState。 */
public final class BlueprintBrowserScreen extends MinecraftSceneScreen {
    private final ClientBlueprintPlacementController controller;
    private final LibraryState library;

    /** 无预列举开屏；目录工作由页面挂载后在有界后台执行。 */
    public BlueprintBrowserScreen(ClientBlueprintPlacementController controller) {
        this(Objects.requireNonNull(controller, "controller"), ArchitectClientRuntime.create(() -> {
            Minecraft minecraft = Minecraft.getMinecraft();
            return new LibraryState(minecraft.mcDataDir, minecraft.isSingleplayer());
        }));
    }

    /** 外部快照没有本页代际，只保留调用入口；初次挂载仍重新列举真实目录。 */
    public BlueprintBrowserScreen(ClientBlueprintPlacementController controller, BlueprintFileLoader.Listing listing) {
        this(controller);
        Objects.requireNonNull(listing, "listing");
    }

    private BlueprintBrowserScreen(ClientBlueprintPlacementController controller, LibraryState library) {
        super(ArchitectClientRuntime.domain(), new BrowserLibraryPage(library, controller));
        this.controller = controller;
        this.library = library;
    }

    /** 控制器刷新失败的公开落点；保留勾选并关闭快照操作资格。 */
    public void markListingFailed() { ArchitectClientRuntime.execute(library::markListingFailed); }

    /** 控制器外部文件移动完成后立即清除旧路径勾选。 */
    public void clearSelection() { ArchitectClientRuntime.execute(library::clearSelection); }

    /** 外部刷新只作为重新列举意图；不把无代际 Entry 恢复为本页权威。 */
    public void updateEntries(BlueprintFileLoader.Listing listing) {
        Objects.requireNonNull(listing, "listing");
        ArchitectClientRuntime.execute(() -> library.acceptListing(listing));
    }

    /** 保留控制器的公开反馈入口；呈现归本页持久结果区。 */
    public void toast(boolean error, String message) {
        ArchitectClientRuntime.execute(() -> library.externalFeedback(error, Objects.requireNonNull(message, "message")));
    }

    /** 运行时探针按需读取不可变事实；不扫描磁盘，不驱动状态，也不参与绘制热路径。 */
    public Map<String, Object> libraryRuntimeSnapshot() {
        LibraryState.Snapshot source = library.snapshot.get();
        LibraryState.View visible = library.view.get();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("phase", library.phase.get().name());
        result.put("revision", source.revision);
        result.put("viewRevision", visible.revision);
        result.put("stale", library.stale.get());
        result.put("filtering", library.filtering.get());
        result.put("entries", source.entries.size());
        result.put("groups", source.groups.size());
        result.put("groupListingFailed", source.groupsFailed);
        result.put("matches", visible.matches);
        result.put("page", visible.page);
        result.put("pages", visible.pages);
        result.put("pageEntries", visible.rows.size());
        java.nio.file.Path focused = library.focused.get();
        result.put("focused", focused == null ? null : focused.toString());
        result.put("checked", library.checked.get().size());
        LibraryState.Outcome outcome = library.outcome.get();
        result.put("lastSucceeded", outcome == null ? 0 : outcome.succeeded);
        result.put("lastFailures", outcome == null ? 0 : outcome.failures.size());
        return Collections.unmodifiableMap(result);
    }

    @Override
    public void onGuiClosed() {
        controller.cancelBlueprintOpen(this);
        ArchitectClientRuntime.execute(library::detach);
        super.onGuiClosed();
    }
}
