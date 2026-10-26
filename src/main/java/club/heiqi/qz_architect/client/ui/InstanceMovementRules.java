package club.heiqi.qz_architect.client.ui;

import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.tool.SingleplayerSession;

/** 面板和世界抓取共用既有建造、扫描与复原互斥规则。 */
public final class InstanceMovementRules {
    private InstanceMovementRules() {}
    public static boolean constructionBusy(InstanceFacts item){
        return item!=null&&(item.buildOn||item.buildStopping||item.containerLocked||item.scan==InstanceFacts.Scan.RUNNING||item.scan==InstanceFacts.Scan.STOPPING);
    }
    public static boolean locked(InstanceFacts item,SingleplayerSession session){
        if(item==null||constructionBusy(item))return true;
        for(SingleplayerSession.RestoreStatus status:session.restores())if(status.instance.equals(item.id)&&"RUNNING".equals(status.state))return true;
        return false;
    }
}
