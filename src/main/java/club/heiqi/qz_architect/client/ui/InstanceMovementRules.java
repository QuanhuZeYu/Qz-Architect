package club.heiqi.qz_architect.client.ui;

import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.tool.SingleplayerSession;

/** 面板和世界抓取共用当前施工作业的占用事实。 */
public final class InstanceMovementRules {

    private InstanceMovementRules() {}

    public static boolean locked(InstanceFacts item, SingleplayerSession session) {
        return item == null || session.constructionBusy(item.id);
    }
}
