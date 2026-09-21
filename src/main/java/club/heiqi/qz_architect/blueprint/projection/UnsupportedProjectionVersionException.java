package club.heiqi.qz_architect.blueprint.projection;

import java.io.IOException;

/**
 * 存档格式版本不受支持。
 *
 * <p>它专门让存储层<b>不必解析异常消息</b>就能分类：{@code ProjectionStore} 按<b>类型</b>分流，
 * 版本不符的文件保留原路径、拒绝加载，其余解码失败（magic 不匹配 / 截断 / 长度不符 / 非法取值）
 * 继续走既有的隔离改名。</p>
 *
 * <p>携带两个版本值而不是只放在消息里：{@code actualVersion} 是文件里读到的，{@code supportedVersion}
 * 是当前唯一接受的版本——日志的"为什么被拒"与"当前支持什么"都从这两个读数来，不靠字符串解析。</p>
 */
public final class UnsupportedProjectionVersionException extends IOException {

    private static final long serialVersionUID = 1L;

    /** 文件里实际读到的版本字节。 */
    private final int actualVersion;
    /** 当前唯一支持的存档格式版本。 */
    private final int supportedVersion;

    public UnsupportedProjectionVersionException(int actualVersion, int supportedVersion) {
        super("Unsupported projection file version: " + actualVersion
            + " (the only supported version is " + supportedVersion + ")");
        this.actualVersion = actualVersion;
        this.supportedVersion = supportedVersion;
    }

    /** @return 文件里实际读到的版本字节 */
    public int getActualVersion() {
        return actualVersion;
    }

    /** @return 当前唯一支持的存档格式版本 */
    public int getSupportedVersion() {
        return supportedVersion;
    }
}
