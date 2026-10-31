package club.heiqi.qz_architect.client.ui;

/** 页面借用宿主的可追踪文案；游戏资源与独立语言流都沿同一声明求值。 */
@FunctionalInterface
interface PanelText {

    String text(String key, Object... arguments);
}
