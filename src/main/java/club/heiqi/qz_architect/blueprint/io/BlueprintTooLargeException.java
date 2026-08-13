package club.heiqi.qz_architect.blueprint.io;

/**
 * QZBP 解码阶段任一资源限额（九项 decode policy）超限。对应错误码
 * {@code BLUEPRINT_TOO_LARGE(18)}：可运维提示缩小蓝图或调大服务器配置。
 */
public final class BlueprintTooLargeException extends BlueprintFormatException {

    private static final long serialVersionUID = 1L;

    public BlueprintTooLargeException(String message) {
        super(message);
    }
}
