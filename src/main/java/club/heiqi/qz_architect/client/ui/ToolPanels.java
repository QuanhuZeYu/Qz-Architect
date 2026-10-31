package club.heiqi.qz_architect.client.ui;

import club.heiqi.qz_architect.client.ClientRuntime;
import club.heiqi.qz_architect.client.ToolController;

/** 工具入口路由页面，各页持有自身呈现状态与订阅。 */
public final class ToolPanels {

    private ToolPanels() {}

    public static void openSelection(ClientRuntime client, ToolController controller) {
        CapturePage.open(client, controller);
    }

    public static void openLibrary(ClientRuntime client, long[] target, double[] look) {
        LibraryPage.open(client, target, look, false);
    }

    public static void openInstances(ClientRuntime client, long[] target, double[] look) {
        LibraryPage.open(client, target, look, true);
    }

    public static void openInstance(ClientRuntime client, java.util.UUID instance) {
        InstancePage.open(client, instance, "");
    }

    public static void openInstance(ClientRuntime client, java.util.UUID instance, String feedback) {
        InstancePage.open(client, instance, feedback);
    }
}
