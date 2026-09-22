package club.heiqi.qz_architect.integration.minecraft;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ComponentData;
import net.minecraft.entity.Entity;
import net.minecraft.profiler.Profiler;
import net.minecraft.world.World;
import net.minecraft.world.WorldProvider;
import net.minecraft.world.WorldSettings;
import net.minecraft.world.WorldType;
import net.minecraft.world.chunk.IChunkProvider;

/**
 * 创建来源端口（{@link MinecraftWorldCaptureSource}）的搬迁不变量：<b>先映射、再读</b>，读取器异常原样透传。
 *
 * <p>为什么这几条值得测：本类是服务端与客户端两处<b>逐字重复</b>的匿名实现收拢来的，搬迁最容易出错的
 * 不是「读世界」而是「坐标怎么算」——两端口径本来就不同（服务端只查 int 溢出，客户端还做区域范围检查），
 * 收拢时若顺手统一就会悄悄改行为。这里用桩读取器记录收到的世界坐标，把「映射后再读」钉住；
 * 真实方块读取需要方块注册表，纯 JVM 测不了（属既有边界，登记不掩盖）。</p>
 */
public class MinecraftWorldCaptureSourceTest {

    @Test
    public void mapsLocalCoordinatesBeforeReadingBothKinds() throws IOException {
        Recorder recorder = new Recorder();
        StubWorld world = new StubWorld();
        MinecraftWorldCaptureSource source = new MinecraftWorldCaptureSource(
            world, recorder::readState, recorder::captureTileEntity, offset(1000, 2000, 3000));

        source.readState(1, 2, 3);
        source.readComponents(4, 5, 6);

        assertSame("世界实例必须原样传给状态读取器（不得替换成别的世界）", world, recorder.stateWorld);
        assertSame("TE 读取同样必须收到同一个世界实例", world, recorder.tileWorld);

        assertEquals("状态读取必须收到映射后的世界坐标 x", 1001, recorder.stateX.get(0).intValue());
        assertEquals("状态读取必须收到映射后的世界坐标 y", 2002, recorder.stateY.get(0).intValue());
        assertEquals("状态读取必须收到映射后的世界坐标 z", 3003, recorder.stateZ.get(0).intValue());
        assertEquals("TE 采集同样要先映射 x", 1004, recorder.tileX.get(0).intValue());
        assertEquals("TE 采集同样要先映射 y", 2005, recorder.tileY.get(0).intValue());
        assertEquals("TE 采集同样要先映射 z", 3006, recorder.tileZ.get(0).intValue());
    }

    @Test
    public void propagatesReaderFailuresUnchanged() {
        final IOException failure = new IOException("boom");
        Recorder recorder = new Recorder();
        recorder.stateFailure = failure;
        final MinecraftWorldCaptureSource source = new MinecraftWorldCaptureSource(
            new StubWorld(), recorder::readState, recorder::captureTileEntity, offset(0, 0, 0));

        IOException thrown = assertThrows("读取器的异常必须原样透传（不包装、不吞掉）",
            IOException.class, () -> source.readState(0, 0, 0));
        assertSame("必须抛同一个异常实例", failure, thrown);
    }

    @Test
    public void rejectsNullCollaborators() {
        final StubWorld world = new StubWorld();
        final Recorder recorder = new Recorder();
        assertThrows("world 不得为 null", NullPointerException.class,
            () -> new MinecraftWorldCaptureSource(null, recorder::readState, recorder::captureTileEntity,
                offset(0, 0, 0)));
        assertThrows("状态读取器不得为 null", NullPointerException.class,
            () -> new MinecraftWorldCaptureSource(world, null, recorder::captureTileEntity, offset(0, 0, 0)));
        assertThrows("TE 读取器不得为 null", NullPointerException.class,
            () -> new MinecraftWorldCaptureSource(world, recorder::readState, null, offset(0, 0, 0)));
        assertThrows("坐标映射不得为 null", NullPointerException.class,
            () -> new MinecraftWorldCaptureSource(world, recorder::readState, recorder::captureTileEntity, null));
    }

    /** 世界坐标偏移版本的映射（服务端与客户端各自的真实语义由调用方实现，这里只验「先映射再读」）。 */
    private static MinecraftWorldCaptureSource.LocalToWorld offset(final int baseX, final int baseY, final int baseZ) {
        return new MinecraftWorldCaptureSource.LocalToWorld() {

            @Override
            public int x(long localX) {
                return baseX + (int) localX;
            }

            @Override
            public int y(long localY) {
                return baseY + (int) localY;
            }

            @Override
            public int z(long localZ) {
                return baseZ + (int) localZ;
            }
        };
    }

    /** 记录收到的世界坐标；可注入一次读取失败。 */
    private static final class Recorder {

        private final List<Integer> stateX = new ArrayList<Integer>();
        private final List<Integer> stateY = new ArrayList<Integer>();
        private final List<Integer> stateZ = new ArrayList<Integer>();
        private final List<Integer> tileX = new ArrayList<Integer>();
        private final List<Integer> tileY = new ArrayList<Integer>();
        private final List<Integer> tileZ = new ArrayList<Integer>();
        private World stateWorld;
        private World tileWorld;
        private IOException stateFailure;

        private BlueprintState readState(World world, int x, int y, int z) throws IOException {
            if (stateFailure != null) {
                throw stateFailure;
            }
            stateWorld = world;
            stateX.add(x);
            stateY.add(y);
            stateZ.add(z);
            return BlueprintState.empty();
        }

        private ComponentData captureTileEntity(World world, int x, int y, int z) {
            tileWorld = world;
            tileX.add(x);
            tileY.add(y);
            tileZ.add(z);
            return new ComponentData(ComponentData.BLOCK_ENTITY, ComponentData.MINECRAFT_1_7_10_NBT, null, new byte[] { 1 });
        }
    }

    /** 只实现 {@code World} 三个抽象方法的桩（与适配器用例同一个写法）。 */
    private static final class StubWorld extends World {

        private StubWorld() {
            super(null, "qz_architect_test_world", (WorldProvider) null,
                new WorldSettings(0L, WorldSettings.GameType.CREATIVE, false, false, WorldType.FLAT),
                (Profiler) null);
        }

        @Override
        protected IChunkProvider createChunkProvider() {
            throw new UnsupportedOperationException("stub");
        }

        @Override
        protected int func_152379_p() {
            return 0;
        }

        @Override
        public Entity getEntityByID(int id) {
            return null;
        }
    }
}
