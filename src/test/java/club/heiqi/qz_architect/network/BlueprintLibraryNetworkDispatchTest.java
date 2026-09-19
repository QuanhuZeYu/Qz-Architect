package club.heiqi.qz_architect.network;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.Test;

import com.mojang.authlib.GameProfile;

import club.heiqi.qz_architect.blueprint.library.BlueprintAccess;
import club.heiqi.qz_architect.blueprint.library.BlueprintLibrary;
import club.heiqi.qz_architect.blueprint.library.BlueprintMetadata;
import club.heiqi.qz_architect.blueprint.library.Visibility;
import club.heiqi.qz_architect.blueprint.transfer.ShardHeader;
import club.heiqi.qz_architect.blueprint.transfer.ShardPlan;
import club.heiqi.qz_architect.blueprint.transfer.ShardStore;
import club.heiqi.qz_architect.server.ServerBlueprintLibrary;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.management.ServerConfigurationManager;
import net.minecraft.server.management.UserList;
import net.minecraft.server.management.UserListOps;
import net.minecraft.server.management.UserListOpsEntry;
import net.minecraft.world.EnumDifficulty;
import net.minecraft.world.WorldSettings;
import sun.misc.Unsafe;

/**
 * 库端点的判定层用例：逐片判定核心（{@link BlueprintLibraryNetwork#resolveShard}）与整请求判定核心
 * （{@link BlueprintLibraryNetwork#serve}）。
 *
 * <p><b>覆盖到哪一层</b>：端点翻译（UILib 的 {@code NetStreamRequestContext} 往返）仍无法在纯 JVM 里驱动
 * ——该 context 是 final class、回复经进程级 {@code NetService} 落到 chunk 注册表，仓内没有替身；但「玩家
 * → 请求方身份 → 权限化读取面 → 回执载荷」这段判定已抽成 {@link BlueprintLibraryNetwork#serve}，本类用
 * MC 空壳注入平台事实（沿用 {@code CapturePlatformWiringTest} 的 {@code Unsafe} + 覆写手法）直接驱动它。</p>
 *
 * <p><b>为什么必须有它</b>：第 70 路 R70-I1 实测——把 {@code viewerOf} 改成「永不给特权」、把端点里的身份
 * 换成「每个请求方都是服主 + OP」、或把「身份缺失响亮失败」降级，全仓 596 例<b>零反应</b>。而这三处的真实
 * 后果分别是「服主与 OP 看不到私有蓝图」与「任何玩家都能下载全部私有蓝图」。</p>
 */
public class BlueprintLibraryNetworkDispatchTest {

    private static final String PLAYER_ID = "00000000-0000-0000-0000-0000000000b2";
    private static final String OTHER_OWNER = "owner-a";
    private static final byte[] HEADER = new byte[] { 0x51, 0x5A, 0x42, 0x50, 1, 2, 3, 4 };
    private static final Unsafe UNSAFE = unsafe();

    // ------------------------------------------------------------------ 逐片判定核心

    @Test
    public void aShardRequestForAVisibleBlueprintResolvesToItsFrame() throws Exception {
        final byte[] frame = new byte[] { 9, 8, 7 };
        final boolean[] called = new boolean[1];
        BlueprintLibraryNetwork.ShardResolution resolution = BlueprintLibraryNetwork.resolveShard(
            BlueprintLibraryProtocol.Request.shard("bp-1", 2),
            new BlueprintLibraryNetwork.ShardLookup() {

                @Override
                public byte[] readShard(String blueprintId, int shardIndex) {
                    called[0] = true;
                    assertEquals("bp-1", blueprintId);
                    assertEquals(2, shardIndex);
                    return frame;
                }
            });

        assertTrue("正常请求必须走到片读取", called[0]);
        assertEquals(BlueprintLibraryProtocol.Status.SUCCESS, resolution.status);
        assertSame(frame, resolution.frame);
    }

    @Test
    public void anInvisibleOrUnknownBlueprintResolvesToNotFound() throws Exception {
        BlueprintLibraryNetwork.ShardResolution resolution = BlueprintLibraryNetwork.resolveShard(
            BlueprintLibraryProtocol.Request.shard("bp-missing", 0),
            new BlueprintLibraryNetwork.ShardLookup() {

                @Override
                public byte[] readShard(String blueprintId, int shardIndex) {
                    // 不可见与不存在在库层是同一个结果（不给存在性探测接口）
                    return null;
                }
            });

        assertEquals(BlueprintLibraryProtocol.Status.NOT_FOUND, resolution.status);
        assertNull(resolution.frame);
    }

    @Test
    public void anOutOfRangeShardResolvesToOutOfRange() throws Exception {
        BlueprintLibraryNetwork.ShardResolution resolution = BlueprintLibraryNetwork.resolveShard(
            BlueprintLibraryProtocol.Request.shard("bp-1", 99),
            new BlueprintLibraryNetwork.ShardLookup() {

                @Override
                public byte[] readShard(String blueprintId, int shardIndex) {
                    throw new IndexOutOfBoundsException("out of range");
                }
            });

        assertEquals(BlueprintLibraryProtocol.Status.OUT_OF_RANGE, resolution.status);
        assertNull(resolution.frame);
    }

    @Test
    public void aNonShardRequestIsRejectedWithoutTouchingTheLookup() throws Exception {
        final boolean[] called = new boolean[1];
        BlueprintLibraryNetwork.ShardResolution resolution = BlueprintLibraryNetwork.resolveShard(
            BlueprintLibraryProtocol.Request.list(),
            new BlueprintLibraryNetwork.ShardLookup() {

                @Override
                public byte[] readShard(String blueprintId, int shardIndex) {
                    called[0] = true;
                    return new byte[] { 1 };
                }
            });

        assertEquals(BlueprintLibraryProtocol.Status.INVALID_REQUEST, resolution.status);
        assertFalse("非逐片请求不得触碰片读取", called[0]);
    }

    /**
     * 库内容读失败属于库损坏：必须抛出交给端点层终结该次流，绝不回一个让客户端静默重试的拒绝码
     * （第 64 路 R64-I1 的同族教训：把内容错误说成「无效请求」会让客户端一直重试同一份坏数据）。
     */
    @Test
    public void aReadFailurePropagatesInsteadOfBecomingARejection() {
        assertThrows(IOException.class, () -> BlueprintLibraryNetwork.resolveShard(
            BlueprintLibraryProtocol.Request.shard("bp-1", 0),
            new BlueprintLibraryNetwork.ShardLookup() {

                @Override
                public byte[] readShard(String blueprintId, int shardIndex) throws IOException {
                    throw new IOException("library content is missing");
                }
            }));
    }

    @Test(expected = NullPointerException.class)
    public void aNullLookupIsRejected() throws Exception {
        BlueprintLibraryNetwork.resolveShard(BlueprintLibraryProtocol.Request.shard("bp-1", 0), null);
    }

    // ------------------------------------------------------------------ 整请求判定核心：权限落点

    /** 不可见与不存在必须是同一个结果，且公开蓝图对旁观者可见（不给存在性探测接口）。 */
    @Test
    public void serveHidesInvisibleBlueprintsFromBystanders() throws Exception {
        BlueprintLibrary library = library(Files.createTempDirectory("qz-dispatch-bystander"));
        EntityPlayerMP bystander = player(server(false, null), "bystander");

        BlueprintLibraryNetwork.LibraryReply invisible = BlueprintLibraryNetwork.serve(
            BlueprintLibraryProtocol.Request.head("other-private"), bystander, library);
        BlueprintLibraryNetwork.LibraryReply missing = BlueprintLibraryNetwork.serve(
            BlueprintLibraryProtocol.Request.head("no-such-blueprint"), bystander, library);

        assertEquals("看不见的蓝图按不存在回答", BlueprintLibraryProtocol.Status.NOT_FOUND, invisible.status);
        assertEquals("不可见与不存在必须同一结果（不给存在性探测接口）",
            missing.status, invisible.status);
        assertNull(invisible.frame);

        BlueprintLibraryNetwork.LibraryReply visible = BlueprintLibraryNetwork.serve(
            BlueprintLibraryProtocol.Request.head("other-public"), bystander, library);
        assertEquals(BlueprintLibraryProtocol.Status.SUCCESS, visible.status);
        assertEquals("取回的必须是被请求的那一条",
            "other-public", BlueprintLibraryProtocol.decodeEntry(visible.frame).summary().id());
    }

    /**
     * <b>裁定 ②「服主 / OP 不受限」在真实接入面的落点</b>（第 70 路 R70-I1 的核心判据）：同一条私有蓝图，
     * 单机存档主人与名册 OP 都拿得到，普通玩家拿不到。三个方向任一处写错（不给特权 / 全员特权 / 判据丢失）
     * 本条当场变红——此前这三处变异在全仓 596 例下全绿。
     */
    @Test
    public void serveLetsTheServerOwnerAndOperatorsReadEverything() throws Exception {
        BlueprintLibrary library = library(Files.createTempDirectory("qz-dispatch-privileged"));
        // 单机存档主人：房主名与玩家名一致
        EntityPlayerMP host = player(singlePlayerHost("owner-name"), "owner-name");
        // OP：名册命中（专用服务器上「不受限」只有这一条路径）
        ShellServer dedicated = server(false, null);
        EntityPlayerMP operator = player(dedicated, "op-name");
        grantOperator(dedicated, "op-name");

        for (EntityPlayerMP privileged : new EntityPlayerMP[] { host, operator }) {
            BlueprintLibraryNetwork.LibraryReply reply = BlueprintLibraryNetwork.serve(
                BlueprintLibraryProtocol.Request.head("other-private"), privileged, library);
            assertEquals("服主 / OP 不受限（裁定 ②）", BlueprintLibraryProtocol.Status.SUCCESS, reply.status);
            assertNotNull(reply.frame);
        }

        BlueprintLibraryNetwork.LibraryReply bystander = BlueprintLibraryNetwork.serve(
            BlueprintLibraryProtocol.Request.head("other-private"), player(server(false, null), "guest"), library);
        assertEquals("同一条私有蓝图对普通玩家仍不可见",
            BlueprintLibraryProtocol.Status.NOT_FOUND, bystander.status);
    }

    /** 列表只含请求方可见的条目（服主看全部）。 */
    @Test
    public void serveListsOnlyTheEntriesTheViewerCanSee() throws Exception {
        BlueprintLibrary library = library(Files.createTempDirectory("qz-dispatch-list"));
        EntityPlayerMP bystander = player(server(false, null), "bystander");

        List<BlueprintLibraryProtocol.Summary> visible = BlueprintLibraryProtocol.decodeList(
            BlueprintLibraryNetwork.serve(
                BlueprintLibraryProtocol.Request.list(), bystander, library).frame);
        assertEquals("他人只见公开的 + 自己的", 2, visible.size());
        assertEquals("other-public", visible.get(0).id());
        assertEquals("own-private", visible.get(1).id());

        List<BlueprintLibraryProtocol.Summary> all = BlueprintLibraryProtocol.decodeList(
            BlueprintLibraryNetwork.serve(
                BlueprintLibraryProtocol.Request.list(), player(singlePlayerHost("host"), "host"), library).frame);
        assertEquals("服主不受限，列表给全部", 3, all.size());
    }

    /** 逐片与可见性切换的分支：成功、越界、不可见、无权切换四条结果分开。 */
    @Test
    public void serveResolvesShardsAndVisibilityChanges() throws Exception {
        BlueprintLibrary library = library(Files.createTempDirectory("qz-dispatch-shard"));
        EntityPlayerMP owner = player(server(false, null), "owner-b");

        BlueprintLibraryNetwork.LibraryReply shard = BlueprintLibraryNetwork.serve(
            BlueprintLibraryProtocol.Request.shard("own-private", 1), owner, library);
        assertEquals(BlueprintLibraryProtocol.Status.SUCCESS, shard.status);
        assertEquals("取回的必须是请求的那一片", 1, ShardHeader.decode(shard.frame).shardIndex());
        assertEquals("越界片号必须明确拒绝", BlueprintLibraryProtocol.Status.OUT_OF_RANGE,
            BlueprintLibraryNetwork.serve(
                BlueprintLibraryProtocol.Request.shard("own-private", 9), owner, library).status);
        assertEquals("不可见蓝图的片按不存在回答", BlueprintLibraryProtocol.Status.NOT_FOUND,
            BlueprintLibraryNetwork.serve(
                BlueprintLibraryProtocol.Request.shard("other-private", 0), owner, library).status);

        BlueprintLibraryNetwork.LibraryReply changed = BlueprintLibraryNetwork.serve(
            BlueprintLibraryProtocol.Request.setVisibility("own-private", Visibility.PUBLIC), owner, library);
        assertEquals("创建者可切换自己的蓝图", BlueprintLibraryProtocol.Status.SUCCESS, changed.status);
        assertEquals(Visibility.PUBLIC,
            BlueprintLibraryProtocol.decodeEntry(changed.frame).summary().visibility());
        assertEquals("看得见但不是自己的：明确拒绝切换", BlueprintLibraryProtocol.Status.FORBIDDEN,
            BlueprintLibraryNetwork.serve(
                BlueprintLibraryProtocol.Request.setVisibility("other-public", Visibility.PRIVATE), owner, library)
                .status);
        assertEquals("看不见的蓝图按不存在回答（不泄露存在性）", BlueprintLibraryProtocol.Status.NOT_FOUND,
            BlueprintLibraryNetwork.serve(
                BlueprintLibraryProtocol.Request.setVisibility("other-private", Visibility.PUBLIC), owner, library)
                .status);
    }

    // ------------------------------------------------------------------ 平台事实 → 请求方身份

    /** 单机队长 / OP 名册 / 普通玩家三条映射各自成立，且只有前两者带特权。 */
    @Test
    public void viewerOfMapsPlatformFactsToPrivilege() throws Exception {
        BlueprintAccess.Viewer host = ServerBlueprintLibrary.viewerOf(player(singlePlayerHost("Tester"), "tester"));
        assertEquals(PLAYER_ID, host.playerId());
        assertTrue("单人存档主人就是服主", host.serverOwner());
        assertFalse(host.operator());
        assertTrue(host.privileged());

        BlueprintAccess.Viewer guest = ServerBlueprintLibrary.viewerOf(player(server(false, null), "tester"));
        assertFalse("专用服务器上不是服主", guest.serverOwner());
        assertFalse(guest.operator());
        assertFalse("普通玩家没有任何特权", guest.privileged());

        ShellServer dedicated = server(false, null);
        EntityPlayerMP operator = player(dedicated, "tester");
        grantOperator(dedicated, "tester");
        assertTrue("夹具前提：名册命中（未命中时下面的断言无意义）",
            dedicated.getConfigurationManager().func_152596_g(operator.getGameProfile()));
        BlueprintAccess.Viewer opViewer = ServerBlueprintLibrary.viewerOf(operator);
        assertFalse("专用服务器上不是服主", opViewer.serverOwner());
        assertTrue("OP 名册命中就是 OP", opViewer.operator());
        assertTrue(opViewer.privileged());
    }

    /** 身份缺失必须响亮失败（第 69 路 O5）：降级成 Viewer 会让权限判定失去依据（第 70 路 R70-I1）。 */
    @Test
    public void viewerOfRejectsAPlayerWithoutAnIdentity() throws Exception {
        EntityPlayerMP shell = player(server(false, null), "tester");
        setField(shell, Entity.class, "entityUniqueID", null);
        assertNull("夹具前提：空壳玩家没有 UUID", shell.getUniqueID());

        assertThrows(IllegalStateException.class, () -> ServerBlueprintLibrary.viewerOf(shell));
    }

    // ------------------------------------------------------------------ 夹具

    /** 三份蓝图：请求方自己的私有（{@code own-private}）、他人的公开与私有。 */
    private static BlueprintLibrary library(Path root) throws Exception {
        Path staging = Files.createTempDirectory("qz-dispatch-staging");
        BlueprintLibrary library = BlueprintLibrary.open(root);
        store(library, staging, "own-private", PLAYER_ID, Visibility.PRIVATE);
        store(library, staging, "other-public", OTHER_OWNER, Visibility.PUBLIC);
        store(library, staging, "other-private", OTHER_OWNER, Visibility.PRIVATE);
        return library;
    }

    private static void store(BlueprintLibrary library, Path staging, String id, String owner, Visibility visibility)
        throws Exception {
        ShardStore shards = ShardStore.create(staging, ShardPlan.of(2L, 1), HEADER);
        try {
            shards.appendCell(0L, new byte[] { 1, 2, 3 });
            shards.appendCell(1L, new byte[] { 4, 5 });
            shards.complete();
            library.store(new BlueprintMetadata(id, "塔-" + id, owner, "玩家-" + owner, 1000L, visibility,
                new BlueprintMetadata.Bounds(0, 0L, 0L, 0L, 1L, 1L, 1L, 0L, 0L, 0L)), shards);
        } finally {
            shards.close();
        }
    }

    /** 只覆写平台事实读取面的服务器（实例由 Unsafe 分配，MC 构造器不执行）。 */
    private static final class ShellServer extends MinecraftServer {

        private boolean singlePlayer;
        private String owner;
        private ShellConfigManager manager;

        private ShellServer() {
            super(null, null);
        }

        @Override
        public boolean isSinglePlayer() {
            return singlePlayer;
        }

        @Override
        public String getServerOwner() {
            return owner;
        }

        @Override
        public ServerConfigurationManager getConfigurationManager() {
            return manager;
        }

        // MinecraftServer 的抽象面必须补齐才能编译；本用例不读这些返回值
        @Override
        public String shareToLAN(WorldSettings.GameType type, boolean allowCommands) {
            return "";
        }

        @Override
        public boolean isCommandBlockEnabled() {
            return false;
        }

        @Override
        public boolean isDedicatedServer() {
            return false;
        }

        @Override
        public WorldSettings.GameType getGameType() {
            return WorldSettings.GameType.SURVIVAL;
        }

        @Override
        public int getOpPermissionLevel() {
            return 0;
        }

        @Override
        public boolean func_152363_m() {
            return false;
        }

        @Override
        public EnumDifficulty func_147135_j() {
            return EnumDifficulty.PEACEFUL;
        }

        @Override
        public boolean canStructuresSpawn() {
            return false;
        }

        @Override
        public boolean isHardcore() {
            return false;
        }

        @Override
        protected boolean startServer() {
            return false;
        }
    }

    private static final class ShellConfigManager extends ServerConfigurationManager {

        private ShellConfigManager() {
            super(null);
        }
    }

    private static final class ShellPlayer extends EntityPlayerMP {

        private String name;

        private ShellPlayer() {
            super(null, null, null, null);
        }

        @Override
        public String getCommandSenderName() {
            return name;
        }
    }

    private static ShellServer server(boolean singlePlayer, String owner) {
        ShellServer server = shell(ShellServer.class);
        server.singlePlayer = singlePlayer;
        server.owner = owner;
        ShellConfigManager manager = shell(ShellConfigManager.class);
        setField(manager, ServerConfigurationManager.class, "playerEntityList", new ArrayList<Object>());
        // Unsafe 分配不执行构造器，而真构造器会建出 OP 名册与服务器反向引用：名册为 null 时
        // func_152596_g 会 NPE，服务器引用为 null 时它在「名册未命中」分支会 NPE。
        setField(manager, ServerConfigurationManager.class, "ops", emptyRoster());
        setField(manager, ServerConfigurationManager.class, "mcServer", server);
        setField(server, MinecraftServer.class, "serverConfigManager", manager);
        server.manager = manager;
        return server;
    }

    /**
     * 单机存档主人的现场：单人世界的 OP 名册由 {@code func_152596_g} 的第二条件决定（要读
     * {@code mcServer.worldServers[0].getWorldInfo().areCommandsAllowed()} 与房主名），本用例只钉「服主」这一维
     * ——让配置管理器缺失，operator 因此恒为 false，而 serverOwner 仍由「单机 + 房主同名」算出。
     */
    private static ShellServer singlePlayerHost(String owner) {
        ShellServer server = server(true, owner);
        server.manager = null;
        setField(server, MinecraftServer.class, "serverConfigManager", null);
        return server;
    }

    /**
     * 造一个玩家空壳：真玩家必有 UUID 与 GameProfile（权限判定的两个输入都取自它们）。
     */
    private static EntityPlayerMP player(ShellServer server, String name) {
        ShellPlayer player = shell(ShellPlayer.class);
        player.name = name;
        UUID uniqueId = UUID.fromString(PLAYER_ID);
        setField(player, Entity.class, "entityUniqueID", uniqueId);
        setField(player, EntityPlayerMP.class, "mcServer", server);
        setField(player, EntityPlayer.class, "field_146106_i", new GameProfile(uniqueId, name));
        return player;
    }

    /** @return 一个空的 OP 名册（key = 玩家 UUID 字符串，见 {@code UserList#func_152699_a}） */
    private static UserListOps emptyRoster() {
        UserListOps ops = shell(UserListOps.class);
        setField(ops, UserList.class, "field_152696_d", new HashMap<String, Object>());
        return ops;
    }

    /** 把玩家按名册抬成 OP：{@code func_152596_g} 只在名册命中时返回 true。 */
    private static void grantOperator(ShellServer server, String name) throws Exception {
        UUID uniqueId = UUID.fromString(PLAYER_ID);
        UserListOps ops = shell(UserListOps.class);
        Map<String, Object> roster = new HashMap<String, Object>();
        roster.put(uniqueId.toString(), new UserListOpsEntry(new GameProfile(uniqueId, name), 4));
        setField(ops, UserList.class, "field_152696_d", roster);
        setField(server.getConfigurationManager(), ServerConfigurationManager.class, "ops", ops);
    }

    private static <T> T shell(Class<T> type) {
        try {
            return type.cast(UNSAFE.allocateInstance(type));
        } catch (InstantiationException failure) {
            throw new AssertionError("本用例需要 sun.misc.Unsafe 分配 MC 空壳：" + type.getName(), failure);
        }
    }

    private static void setField(Object target, Class<?> owner, String name, Object value) {
        try {
            Field field = field(owner, name);
            long offset = UNSAFE.objectFieldOffset(field);
            UNSAFE.putObject(target, offset, value);
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError("无法注入字段 " + owner.getSimpleName() + "." + name, failure);
        }
    }

    private static Field field(Class<?> owner, String name) throws NoSuchFieldException {
        Class<?> type = owner;
        while (type != null) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field;
            } catch (NoSuchFieldException missing) {
                type = type.getSuperclass();
            }
        }
        throw new NoSuchFieldException(owner.getName() + "." + name);
    }

    private static Unsafe unsafe() {
        try {
            Field field = Unsafe.class.getDeclaredField("theUnsafe");
            field.setAccessible(true);
            return (Unsafe) field.get(null);
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError("本用例需要 sun.misc.Unsafe 分配 MC 空壳", failure);
        }
    }
}
