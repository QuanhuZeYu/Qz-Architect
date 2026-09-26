package club.heiqi.qz_architect.integration.minecraft;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import java.io.IOException;
import org.junit.Test;
import net.minecraft.entity.Entity;
import net.minecraft.profiler.Profiler;
import net.minecraft.world.World;
import net.minecraft.world.WorldProvider;
import net.minecraft.world.WorldSettings;
import net.minecraft.world.WorldType;
import net.minecraft.world.chunk.IChunkProvider;

/** 真实来源桥负责坐标授权和异常传播；逐内容编码分派另由贡献者闭环回归覆盖。 */
public class MinecraftWorldCaptureSourceTest {
    @Test public void localCoordinatesAreTranslatedOnceAndFailuresPropagate() throws Exception {
        java.lang.reflect.Field field = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        ProbeWorld world = (ProbeWorld) ((sun.misc.Unsafe) field.get(null)).allocateInstance(ProbeWorld.class);
        MinecraftContentRules rules = ContentRulesTestSupport.rules();
        MinecraftWorldCaptureSource source = new MinecraftWorldCaptureSource(world, rules, offset(10, 20, 30));
        source.readContent(4, 5, 6);
        assertEquals("14,25,36", world.observed);
        world.failure = new IllegalStateException("host read failed");
        assertThrows(IllegalStateException.class, () -> source.readContent(0, 0, 0));
        MinecraftWorldCaptureSource overflowing = new MinecraftWorldCaptureSource(world, rules, offset(Integer.MAX_VALUE, 0, 0));
        assertThrows(ArithmeticException.class, () -> overflowing.readContent(1, 0, 0));
    }
    private static MinecraftWorldCaptureSource.LocalToWorld offset(int x, int y, int z) {
        return new MinecraftWorldCaptureSource.LocalToWorld() {
            public int x(long local) { return Math.toIntExact(Math.addExact(x, local)); }
            public int y(long local) { return Math.toIntExact(Math.addExact(y, local)); }
            public int z(long local) { return Math.toIntExact(Math.addExact(z, local)); }
        };
    }
    private static final class ProbeWorld extends World {
        String observed;
        RuntimeException failure;
        ProbeWorld() { super(null, "capture", (WorldProvider) null,
            new WorldSettings(0L, WorldSettings.GameType.CREATIVE, false, false, WorldType.FLAT), (Profiler) null); }
        public net.minecraft.block.Block getBlock(int x, int y, int z) {
            if (failure != null) throw failure;
            observed = x + "," + y + "," + z;
            return net.minecraft.init.Blocks.air;
        }
        protected IChunkProvider createChunkProvider() { throw new UnsupportedOperationException(); }
        protected int func_152379_p() { return 0; }
        public Entity getEntityByID(int id) { return null; }
    }
}
