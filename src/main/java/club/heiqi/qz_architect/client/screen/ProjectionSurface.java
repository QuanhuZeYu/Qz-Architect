package club.heiqi.qz_architect.client.screen;

import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ResultDetail;

/**
 * 在屏的投影操作面：控制台（队列）与投影实体（单份投影）共用同一份回执与提示合同。
 *
 * <p>控制器只认这个接口，不按具体 Screen 类型分支——否则新增一个入口就会漏掉回执，
 * 玩家在屏上按按钮后状态与失败一律无声。</p>
 */
public interface ProjectionSurface {

    /** 投影级回执：目标与载荷来自原请求，迟到或属于别的投影时由页面自行丢弃。 */
    void refresh(String statusKey, long projectionId, ResultDetail detail);

    /** 操作反馈沿用界面内 toast / 聊天栏的既有通道。 */
    void toast(boolean error, String message);
}
