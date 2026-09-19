package club.heiqi.qz_architect.blueprint.io;

/**
 * 解码器加固层拒绝的畸形输入：NBT 解压超限、嵌套深度超限等（真正"内容不可信"的那一类）。
 *
 * <p><b>不含 decode policy 限额</b>：十项限额超限一律抛 {@link BlueprintTooLargeException}——那是
 * 「调大配置就能解决」的运维问题，与「内容畸形」给玩家的指引方向相反。</p>
 *
 * <p>放置路径上对应状态码 {@code MALFORMED_BLUEPRINT(8)}（恶意性更强，可记录；编号以
 * {@code BlueprintPlacementProtocol.Status} 的声明为准）。本异常位于解码层，捕获侧解码加固与
 * {@code NbtDepthScanner} 也抛它——那些路径不经过协议状态码，"对应 8" 只对放置路径成立。</p>
 */
public final class MalformedBlueprintException extends BlueprintFormatException {

    private static final long serialVersionUID = 1L;

    public MalformedBlueprintException(String message) {
        super(message);
    }
}
