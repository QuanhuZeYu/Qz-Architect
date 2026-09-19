package club.heiqi.qz_architect.blueprint.io;

/**
 * QZBP 解码阶段任一资源限额（十项 decode policy）超限。对应错误码
 * {@code BLUEPRINT_TOO_LARGE(7)}（见 {@code BlueprintPlacementProtocol.Status}，编号以该枚举的声明为准）：
 * 可运维提示缩小蓝图或调大服务器配置。
 *
 * <p>放置作业期的处置见 {@code ServerBlueprintPlacementManager}：{@code BlueprintFormatException} 一律
 * 降级成该状态码，玩家侧文案与"调大哪个键"一致。</p>
 */
public final class BlueprintTooLargeException extends BlueprintFormatException {

    private static final long serialVersionUID = 1L;

    public BlueprintTooLargeException(String message) {
        super(message);
    }
}
