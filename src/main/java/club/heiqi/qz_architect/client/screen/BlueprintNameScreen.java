package club.heiqi.qz_architect.client.screen;

import java.util.Collections;
import java.util.Objects;

import club.heiqi.qz_architect.client.ClientFeedback;
import club.heiqi.qz_architect.client.ui.ArchitectClientRuntime;
import club.heiqi.uilib.ui.host.minecraft.MinecraftSceneScreen;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.control.SceneAppearance;
import club.heiqi.uilib.ui.scene.control.SceneTheme;
import club.heiqi.uilib.ui.scene.host.ScenePage;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import net.minecraft.client.gui.GuiScreen;

/** 正式命名 Dialog。先恢复返回屏幕再回调；捕获 Esc/跳过语义仍由真实调用方决定。 */
public final class BlueprintNameScreen extends MinecraftSceneScreen {
    public interface NameCallback {
        void onConfirm(String name);
        void onSkip();
    }

    public BlueprintNameScreen(GuiScreen returnScreen, String initialValue, String skipLabel, NameCallback callback) {
        super(ArchitectClientRuntime.domain(), new NamePage(returnScreen, initialValue, skipLabel, callback));
    }

    private static final class NamePage implements ScenePage {
        private final GuiScreen parent;
        private final String initial, skip, skipKey;
        private final NameCallback callback;
        private boolean completed;

        NamePage(GuiScreen parent, String initial, String skip, NameCallback callback) {
            this.parent = parent;
            this.initial = Objects.requireNonNull(initial, "initialValue");
            this.skip = Objects.requireNonNull(skip, "skipLabel");
            this.callback = Objects.requireNonNull(callback, "callback");
            skipKey = skip.equals(ClientFeedback.describe("qz_architect.name.use_default")) ? "qz_architect.name.use_default"
                : skip.equals(ClientFeedback.describe("qz_architect.placement.cancel")) ? "qz_architect.placement.cancel" : null;
        }

        @Override
        public void build(ScenePageContext page) {
            SceneAppearance style = BlueprintUi.appearance(page);
            ReadableSignal<SceneTheme> theme = () -> style.colors.get().source;
            FormBlueprintDialog form = new FormBlueprintDialog(page, style, theme, FormBlueprintDialog.Kind.NAME,
                page.domain().signal(true), initial, () -> skipKey == null ? skip : BlueprintUi.tr(skipKey),
                () -> "", Collections::emptyList, () -> false, () -> !completed, () -> "",
                name -> finish(name, true), () -> finish(null, false));
            page.mountOwned(form.node);
        }

        private void finish(String name, boolean confirmed) {
            if (completed) return;
            completed = true;
            BlueprintUi.show(parent);
            if (confirmed) callback.onConfirm(name); else callback.onSkip();
        }
    }
}
