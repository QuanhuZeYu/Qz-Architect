package club.heiqi.qz_architect.server;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.library.BlueprintAccess;
import club.heiqi.qz_architect.blueprint.library.BlueprintEntry;
import club.heiqi.qz_architect.blueprint.library.BlueprintLibrary;
import club.heiqi.qz_architect.blueprint.library.BlueprintMetadata;
import club.heiqi.qz_architect.blueprint.library.Visibility;
import club.heiqi.qz_architect.blueprint.transfer.ShardStore;
import club.heiqi.qz_architect.network.BlueprintCaptureProtocol.Request;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.server.MinecraftServer;

/**
 * 服务端侧的蓝图库接入（用户 2026-09-19 裁定 ①②）：库根目录、入库组装与请求方身份映射。
 *
 * <p><b>为什么单独一层</b>：{@link BlueprintLibrary} 是纯核心（零平台依赖、可被纯 JVM 用例驱动），而
 * 「库放在哪个存档目录下」「谁是服主 / OP」这两件事只有平台知道。把它们收在这里，核心不必认识 MC，
 * 服务端也不必自己拼元数据。</p>
 */
public final class ServerBlueprintLibrary {

    /** 库在世界存档目录下的父目录名（与客户端暂存根同名，两端语义各自独立）。 */
    public static final String DATA_DIRECTORY = "qz_architect";
    private static final String LIBRARY_DIRECTORY = "blueprints";

    private static Path cachedRoot;
    private static BlueprintLibrary cachedLibrary;

    private ServerBlueprintLibrary() {}

    /** @return 该存档的库根目录（{@code <存档>/qz_architect/blueprints}） */
    public static Path libraryRoot(Path worldDirectory) {
        return worldDirectory.resolve(DATA_DIRECTORY).resolve(LIBRARY_DIRECTORY);
    }

    /**
     * @return 该存档的蓝图库；按 root 缓存，换存档自动重建
     *
     * <p>缓存的是「索引」，不是内容真源——库仍以目录内容为准，必要时可 {@code refresh()}。</p>
     */
    public static synchronized BlueprintLibrary libraryFor(Path worldDirectory) throws IOException {
        Path root = libraryRoot(Objects.requireNonNull(worldDirectory, "worldDirectory"));
        if (cachedLibrary == null || !root.equals(cachedRoot)) {
            cachedLibrary = BlueprintLibrary.open(root);
            cachedRoot = root;
        }
        return cachedLibrary;
    }

    /**
     * 把一次成功捕获搬进库。
     *
     * @param worldDirectory 世界存档目录（{@code Environment.shardDirectory()}）
     * @param request        捕获请求（几何与命名的真源）
     * @param owner          创建者（身份在这里解析；缺 UUID 即失败——权限判定全靠它）
     * @param createdAt      创建时间（服务端时钟）
     * @param shards         作业产出的片存储（内容真源）
     * @return 入库后的条目（id 由服务端生成）
     */
    public static BlueprintEntry store(Path worldDirectory, Request request, EntityPlayerMP owner,
                                      long createdAt, ShardStore shards) throws IOException {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(owner, "owner");
        BlueprintMetadata metadata = new BlueprintMetadata(
            BlueprintLibrary.newId(),
            request.getBlueprintName(),
            ownerIdOf(owner),
            ownerNameOf(owner),
            createdAt,
            // 默认私有：公开是主动分享，不是默认泄漏（见 Visibility）。
            Visibility.PRIVATE,
            new BlueprintMetadata.Bounds(
                request.getDimension(),
                request.getMinX(), request.getMinY(), request.getMinZ(),
                request.getMaxX(), request.getMaxY(), request.getMaxZ(),
                request.getOriginX(), request.getOriginY(), request.getOriginZ()));
        return libraryFor(worldDirectory).store(metadata, shards);
    }

    /**
     * @return 创建者 UUID 字符串
     * @throws IOException 身份缺失——「身份不明的蓝图」会让权限判定失去依据，宁可入库失败
     */
    private static String ownerIdOf(EntityPlayerMP owner) throws IOException {
        java.util.UUID uniqueId = owner.getUniqueID();
        if (uniqueId == null) {
            throw new IOException("Capturing player has no unique id: " + owner.getCommandSenderName());
        }
        return uniqueId.toString();
    }

    private static String ownerNameOf(EntityPlayerMP owner) {
        String name = owner.getCommandSenderName();
        return name == null || name.isEmpty() ? "unknown" : name;
    }

    /**
     * 把玩家映射成权限判定用的请求方身份。
     *
     * <p>「服主 / OP 不受限」是裁定 ② 的硬语义，判定本身在 {@link BlueprintAccess} 里；这里只负责把
     * 平台事实（单人存档主人、OP 名单）翻成两个布尔量。</p>
     */
    public static BlueprintAccess.Viewer viewerOf(EntityPlayerMP player) {
        Objects.requireNonNull(player, "player");
        java.util.UUID uniqueId = player.getUniqueID();
        if (uniqueId == null) {
            // 与 ownerIdOf 对称：身份缺失必须响亮失败。这里返回 null 会让调用方的 NPE 从权限判定里逃出去，
            // 既没有可读原因、也不在「明确拒绝」的语义里（第 69 路 O5）。
            throw new IllegalStateException("Player has no unique id: " + player.getCommandSenderName());
        }
        MinecraftServer server = player.mcServer;
        boolean serverOwner = server != null
            && server.isSinglePlayer()
            && player.getCommandSenderName().equalsIgnoreCase(server.getServerOwner());
        boolean operator = server != null
            && server.getConfigurationManager() != null
            && server.getConfigurationManager().func_152596_g(player.getGameProfile());
        return new BlueprintAccess.Viewer(uniqueId.toString(), serverOwner, operator);
    }
}
