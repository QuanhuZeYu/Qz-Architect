package club.heiqi.qz_architect.blueprint.io;

/**
 * 解码器加固层拒绝的畸形输入：TE payload 超限、NBT 解压/深度超限等。
 *
 * <p>放置路径上对应状态码 {@code MALFORMED_BLUEPRINT(6)}（恶意性更强，可记录）。本异常位于解码层，
 * 捕获侧解码加固与 {@code NbtDepthScanner} 也抛它——那些路径不经过协议状态码，"对应 6" 只对
 * 放置路径成立。</p>
 */
public final class MalformedBlueprintException extends BlueprintFormatException {

    private static final long serialVersionUID = 1L;

    public MalformedBlueprintException(String message) {
        super(message);
    }
}
