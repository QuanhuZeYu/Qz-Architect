package club.heiqi.qz_architect.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.net.Proxy.Type;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.junit.After;
import org.junit.Test;

import club.heiqi.qz_architect.network.BlueprintCaptureProtocol.Request;
import cpw.mods.fml.common.gameevent.TickEvent;
import club.heiqi.qz_architect.network.BlueprintCaptureProtocol.Status;
import club.heiqi.qz_architect.server.ServerBlueprintCaptureManager.Completion;
import club.heiqi.qz_architect.server.ServerBlueprintCaptureManager.Environment;
import club.heiqi.qz_architect.server.ServerBlueprintCaptureManager.Result;
import net.minecraft.block.Block;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.management.ServerConfigurationManager;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;
import net.minecraft.world.WorldSettings;
import net.minecraft.world.WorldProvider;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.IChunkProvider;
import sun.misc.Unsafe;

/**
 * <b>平台侧接线的仓内防线</b>——覆盖 {@code ServerBlueprintCaptureManager.environmentFor} 的四个返回语义与
 * {@code submit} 的作用域预检。
 *
 * <p><b>为什么必须有它</b>：第四十二轮独立审查实测，把 {@code environmentFor.chunkExists} 改成恒真、
 * {@code scopeFailure} 改成恒空、或删掉 {@code submit} 的作用域预检，<b>全仓 334 个用例零反应</b>，而真实
 * 后果是「区块没加载也照样读世界并产出蓝图」「推进中维度被改也照样完成」。那三个实现体是端口化之后
 * 唯一的 MC 触点，也是仓内唯一够不到的地方。</p>
 *
 * <p><b>怎么做到不跑 MC</b>：用 {@link Unsafe#allocateInstance} 分配 MC 空壳（构造器不执行），只覆写捕获
 * 链真正读到的方法（区块提供者、是否空气、方块、TE），并用 {@code Proxy} 造 {@code IChunkProvider} 接口实现，
 * 再通过字段偏移注入 {@code worldObj}/{@code dimension}/{@code isDead}/{@code mcServer}/{@code provider}/
 * {@code playerEntityList}。于是真实生产类 {@code submit}/ {@code environmentFor} 被原样执行。</p>
 *
 * <p><b>边界（如实声明）</b>：世界读取内容恒为空（全空气），因此不校验真实方块 / TE 的采集口径；
 * {@code submit} 的<b>成功</b>路径仍需创建扩展点注册表可用（该注册表是进程级、且被其它用例冻结过），
 * 本类只断言拒绝路径与端口语义，成功路径由同包 {@code CaptureJobTest} 用桩端口覆盖。</p>
 */
public class CapturePlatformWiringTest {

    private static final Unsafe UNSAFE = unsafe();

    @After
    public void clearActiveJob() {
        ServerBlueprintCaptureManager.getInstance().onServerStopping();
    }

    /** 端口的区块语义必须照抄世界：提供者缺失 → 不可用；区块缺失 → 该区块不可用。 */
    @Test
    public void portMirrorsWorldChunkAvailability() {
        Set<Long> missing = new HashSet<Long>();
        ShellWorld world = world(0, chunkProvider(missing));
        Environment environment = ServerBlueprintCaptureManager.getInstance()
            .environmentFor(player(server(true, "tester"), world, "tester", 0, false), request());

        assertTrue("区块提供者在位时必须报告可用", environment.chunkProviderAvailable());
        assertTrue(environment.chunkExists(0, 0));

        missing.add(key(0, 0));
        assertFalse("世界说区块不在，端口就必须说不在", environment.chunkExists(0, 0));
        assertTrue("别的区块不受影响", environment.chunkExists(1, 0));

        world.withholdChunkProvider();
        assertFalse("提供者缺失必须报告不可用", environment.chunkProviderAvailable());
    }

    /** 作用域判定必须逐条照抄：合法返回 null，非法必须给出对应状态码而不是静默通过。 */
    @Test
    public void portReportsScopeFailuresInsteadOfSwallowingThem() {
        ShellServer server = server(true, "tester");
        ShellWorld world = world(0, chunkProvider(new HashSet<Long>()));

        assertNull("合法玩家必须放行", scope(server, world, "tester", 0, false, true));
        assertEquals("维度不符", Status.WORLD_CHANGED, scope(server, world, "tester", 1, false, true));
        assertEquals("非单人游戏", Status.OWNER_ONLY, scope(server(false, "tester"), world, "tester", 0, false, true));
        assertEquals("房主不符", Status.OWNER_ONLY, scope(server, world, "other", 0, false, true));
        assertEquals("玩家已死", Status.WORLD_CHANGED, scope(server, world, "tester", 0, true, true));
        assertEquals("不在玩家列表", Status.WORLD_CHANGED, scope(server, world, "tester", 0, false, false));

        world.forgetProvider();
        assertEquals("世界提供者缺失", Status.WORLD_CHANGED, scope(server, world, "tester", 0, false, true));
    }

    /**
     * <b>作用域预检必须在建作业之前生效</b>：拒绝是同步回执，且不会留下一个占用中的作业。
     *
     * <p>删掉 {@code submit} 里那次预检后本用例失败：拒绝会推迟到第一个 tick（或直接吞成 CAPTURE_FAILED），
     * 期间 {@code activeJob} 已被占用。</p>
     */
    @Test
    public void submitRejectsOutOfScopeRequestBeforeCreatingJob() {
        ShellServer server = server(true, "tester");
        ShellWorld world = world(0, chunkProvider(new HashSet<Long>()));
        EntityPlayerMP player = player(server, world, "tester", 1, false);
        Recorder recorder = new Recorder();

        ServerBlueprintCaptureManager.getInstance()
            .submit(player, request(), 1L << 20, () -> false, recorder);

        assertEquals("拒绝必须同步回执", 1, recorder.calls);
        assertEquals(Status.WORLD_CHANGED, recorder.result.getStatus());

        ServerBlueprintCaptureManager.getInstance().onServerTick(tick());
        assertEquals("被拒绝的请求不得在 tick 里复活", 1, recorder.calls);
        assertEquals(Status.WORLD_CHANGED, recorder.result.getStatus());
    }

    private static Status scope(
        ShellServer server,
        ShellWorld world,
        String name,
        int dimension,
        boolean dead,
        boolean listed) {
        EntityPlayerMP player = player(server, world, name, dimension, dead);
        if (!listed) {
            server.manager().playerEntityList.clear();
        }
        return ServerBlueprintCaptureManager.getInstance().environmentFor(player, request()).scopeFailure();
    }

    // ------------------------------------------------------------------ 空壳

    /** 只覆写捕获链读到的方法；实例由 Unsafe 分配，MC 构造器不执行。 */
    private static final class ShellWorld extends WorldServer {

        private IChunkProvider provider;

        private ShellWorld() {
            super(null, null, "", 0, null, null);
        }

        @Override
        public IChunkProvider getChunkProvider() {
            return provider;
        }

        @Override
        public boolean isAirBlock(int x, int y, int z) {
            return true;
        }

        @Override
        public Block getBlock(int x, int y, int z) {
            return null;
        }

        @Override
        public int getBlockMetadata(int x, int y, int z) {
            return 0;
        }

        @Override
        public TileEntity getTileEntity(int x, int y, int z) {
            return null;
        }

        private void withholdChunkProvider() {
            provider = null;
        }

        private void forgetProvider() {
            setField(this, World.class, "provider", null);
        }
    }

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

        // MinecraftServer 的抽象面必须补齐才能编译；本用例只走作用域判定，这些返回值不被读到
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
        public net.minecraft.world.EnumDifficulty func_147135_j() {
            return net.minecraft.world.EnumDifficulty.PEACEFUL;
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

        private ShellConfigManager manager() {
            return manager;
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

    private static final class ShellProvider extends WorldProvider {

        @Override
        public String getDimensionName() {
            return "shell";
        }
    }

    private static ShellServer server(boolean singlePlayer, String owner) {
        ShellServer server = shell(ShellServer.class);
        server.singlePlayer = singlePlayer;
        server.owner = owner;
        ShellConfigManager manager = shell(ShellConfigManager.class);
        setField(manager, ServerConfigurationManager.class, "playerEntityList", new ArrayList<Object>());
        setField(server, MinecraftServer.class, "serverConfigManager", manager);
        server.manager = manager;
        return server;
    }

    private static ShellWorld world(int dimension, IChunkProvider provider) {
        ShellWorld world = shell(ShellWorld.class);
        ShellProvider worldProvider = new ShellProvider();
        worldProvider.dimensionId = dimension;
        setField(world, World.class, "provider", worldProvider);
        world.provider = provider;
        return world;
    }

    private static EntityPlayerMP player(
        ShellServer server,
        ShellWorld world,
        String name,
        int dimension,
        boolean dead) {
        ShellPlayer player = shell(ShellPlayer.class);
        player.name = name;
        setField(player, Entity.class, "worldObj", world);
        setField(player, Entity.class, "dimension", Integer.valueOf(dimension));
        setField(player, Entity.class, "isDead", Boolean.valueOf(dead));
        setField(player, EntityPlayerMP.class, "mcServer", server);
        server.manager().playerEntityList.add(player);
        return player;
    }

    /** 用接口代理造区块提供者：只有 {@code chunkExists} 有语义，其余方法返回类型默认值。 */
    private static IChunkProvider chunkProvider(final Set<Long> missing) {
        return (IChunkProvider) Proxy.newProxyInstance(
            IChunkProvider.class.getClassLoader(),
            new Class<?>[] { IChunkProvider.class },
            (proxy, method, args) -> {
                if ("chunkExists".equals(method.getName())) {
                    return Boolean.valueOf(!missing.contains(key((Integer) args[0], (Integer) args[1])));
                }
                Class<?> type = method.getReturnType();
                if (type == boolean.class) {
                    return Boolean.FALSE;
                }
                if (type == int.class) {
                    return Integer.valueOf(0);
                }
                if (type == List.class) {
                    return Collections.emptyList();
                }
                return null;
            });
    }

    private static Request request() {
        return new Request(
            7L,
            0,
            0,
            0,
            0,
            15,
            15,
            15,
            "qz_architect:platform_wiring_test",
            "platform-wiring-test",
            0L,
            0L,
            0L);
    }

    private static TickEvent.ServerTickEvent tick() {
        return new TickEvent.ServerTickEvent(TickEvent.Phase.START);
    }

    private static long key(int chunkX, int chunkZ) {
        return ((long) chunkX << 32) ^ (chunkZ & 0xffffffffL);
    }

    private static <T> T shell(Class<T> type) {
        try {
            return type.cast(UNSAFE.allocateInstance(type));
        } catch (InstantiationException failure) {
            throw new AssertionError("无法分配 MC 空壳：" + type.getName(), failure);
        }
    }

    private static void setField(Object target, Class<?> owner, String name, Object value) {
        try {
            Field field = field(owner, name);
            long offset = UNSAFE.objectFieldOffset(field);
            if (field.getType() == int.class) {
                UNSAFE.putInt(target, offset, ((Integer) value).intValue());
            } else if (field.getType() == boolean.class) {
                UNSAFE.putBoolean(target, offset, ((Boolean) value).booleanValue());
            } else {
                UNSAFE.putObject(target, offset, value);
            }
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

    private static final class Recorder implements Completion {

        private Result result;
        private int calls;

        @Override
        public void complete(Result result) {
            this.result = result;
            calls++;
        }
    }
}