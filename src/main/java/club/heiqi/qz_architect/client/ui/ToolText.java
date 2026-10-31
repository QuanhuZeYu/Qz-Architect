package club.heiqi.qz_architect.client.ui;

import net.minecraft.client.resources.I18n;

import club.heiqi.uilib.ui.reactive.ReadableSignal;

/** 资源版本使文字绑定失效，页面与输入节点持续复用。 */
public final class ToolText {

    private static ReadableSignal<Integer> resourcesRevision;

    private ToolText() {}

    public static void install(ReadableSignal<Integer> revision) {
        resourcesRevision = java.util.Objects.requireNonNull(revision);
    }

    public static String text(String key, Object... arguments) {
        return I18n.format("qz_architect.tools." + key, arguments);
    }

    // 普通工具事件在状态域外；只有页面绑定通过此入口跟踪资源失效。
    static void track() {
        if (resourcesRevision != null) resourcesRevision.get();
    }

    static String trackedText(String key, Object... arguments) {
        track();
        return text(key, arguments);
    }
}
