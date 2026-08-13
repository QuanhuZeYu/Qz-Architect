package club.heiqi.qz_architect.blueprint.io;

/**
 * 解码器加固层拒绝的畸形输入：TE payload 超限、NBT 解压/深度超限等。
 * 对应错误码 {@code MALFORMED_BLUEPRINT(19)}（恶意性更强，可记录）。
 */
public final class MalformedBlueprintException extends BlueprintFormatException {

    private static final long serialVersionUID = 1L;

    public MalformedBlueprintException(String message) {
        super(message);
    }
}
