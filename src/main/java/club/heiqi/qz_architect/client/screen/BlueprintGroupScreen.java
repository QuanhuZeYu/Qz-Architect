package club.heiqi.qz_architect.client.screen;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

import club.heiqi.qz_architect.client.placement.BlueprintFileLoader;
import club.heiqi.qz_architect.client.ui.ArchitectClientRuntime;
import club.heiqi.uilib.ui.host.minecraft.MinecraftSceneScreen;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.control.SceneAppearance;
import club.heiqi.uilib.ui.scene.control.SceneTheme;
import club.heiqi.uilib.ui.scene.host.ScenePage;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import net.minecraft.client.gui.GuiScreen;

/** 正式分组 Dialog：空串回根目录，取消不回调；确认先返回档案屏幕再通知业务。 */
public final class BlueprintGroupScreen extends MinecraftSceneScreen {
    public interface GroupCallback {
        void onConfirm(String group);
    }

    public BlueprintGroupScreen(GuiScreen returnScreen, List<BlueprintFileLoader.Entry> entries,
        List<String> knownGroups, GroupCallback callback) {
        super(ArchitectClientRuntime.domain(), new GroupPage(returnScreen, entries, knownGroups, callback));
    }

    private static final class GroupPage implements ScenePage {
        private final GuiScreen parent;
        private final int count;
        private final List<String> groups;
        private final GroupCallback callback;
        private boolean completed;

        GroupPage(GuiScreen parent, List<BlueprintFileLoader.Entry> entries, List<String> groups, GroupCallback callback) {
            this.parent = parent;
            count = Objects.requireNonNull(entries, "entries").size();
            this.groups = Collections.unmodifiableList(new ArrayList<>(Objects.requireNonNull(groups, "knownGroups")));
            this.callback = Objects.requireNonNull(callback, "callback");
        }

        @Override
        public void build(ScenePageContext page) {
            SceneAppearance style = BlueprintUi.appearance(page);
            ReadableSignal<SceneTheme> theme = () -> style.colors.get().source;
            FormBlueprintDialog form = new FormBlueprintDialog(page, style, theme, FormBlueprintDialog.Kind.GROUP,
                page.domain().signal(true), "", () -> BlueprintUi.tr("qz_architect.placement.cancel"),
                () -> BlueprintUi.tr("qz_architect.group.selected", count), () -> groups, () -> false,
                () -> !completed, () -> "", group -> finish(group, true), () -> finish(null, false));
            page.mountOwned(form.node);
        }

        private void finish(String group, boolean confirmed) {
            if (completed) return;
            completed = true;
            BlueprintUi.show(parent);
            if (confirmed) callback.onConfirm(group);
        }
    }
}
