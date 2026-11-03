package club.heiqi.qz_architect.platform.forge.construction;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

import net.minecraft.world.EnumSkyBlock;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;

import cpw.mods.fml.relauncher.ReflectionHelper;

/**
 * 同一宿主批次按区块合并全部高度的副作用；内容解释、材料和安装回调仍由原责任方执行。
 * flush 暂停后冻结当前工作集，列、两类光和刷新各自续进；完成前保有光照邻区块。
 */
public final class ForgeWorldUpdates implements AutoCloseable {

    private static final Method RELIGHT_COLUMN = ReflectionHelper.findMethod(Chunk.class, null,
        new String[] { "relightBlock", "func_76615_h" }, int.class, int.class, int.class);
    private final Thread host = Thread.currentThread();
    private final WorldServer world;
    private final Consumer<Throwable> problem;
    private final ForgeConstructionChunks chunks;
    private final ForgeChunkRefresh refresh;
    private final Map<Long, Changes> pending = new LinkedHashMap<>();
    private Changes active;
    private long activeKey;
    private int phase, column, light;
    private boolean closed, shuttingDown;
    private long columnCalls, skyCalls, blockCalls, refreshChunks, refreshCells, lightNanos, refreshNanos;

    ForgeWorldUpdates(WorldServer world, ForgeConstructionChunks chunks, Consumer<Throwable> problem) {
        if (world == null || world.isRemote) throw new IllegalArgumentException("施工更新需要服务端世界");
        this.world = world;
        this.problem = Objects.requireNonNull(problem);
        this.chunks = Objects.requireNonNull(chunks);
        refresh = new ForgeChunkRefresh(world, problem);
    }

    /** column 表示原始存储改动；lighting 表示仍需原版传播，正常 setter 已处理的光照可省略。 */
    public void changed(int x, int y, int z, boolean column, boolean lighting) {
        requireWritable();
        if (y < 0 || y >= world.getHeight() || y >= 256) throw new IllegalArgumentException("施工更新高度越界");
        Changes at = changes(x, z);
        int cell = (x & 15) | ((z & 15) << 4) | (y << 8);
        at.updates.set(cell);
        if (lighting) at.lights.set(cell);
        if (column) {
            int index = cell & 255;
            at.columnTops[index] = Math.max(at.columnTops[index], y + 1);
            at.columns = true;
        }
    }



    public boolean pending() {
        requireHost();
        return !pending.isEmpty();
    }

    private Changes changes(int x, int z) {
        int cx = x >> 4, cz = z >> 4;
        long key = ((long) cx << 32) | (cz & 0xffffffffL);
        return pending.computeIfAbsent(key, ignored -> new Changes(cx, cz));
    }

    private void requireHost() {
        if (Thread.currentThread() != host) throw new IllegalStateException("施工更新必须在服务器宿主线程");
    }

    private void requireWritable() {
        requireHost();
        if (closed) throw new IllegalStateException("施工更新端口已关闭");
        if (active != null) throw new IllegalStateException("上一批施工更新尚未提交完成");
    }

    /** 返回 false 时继续持有当前区块及游标，调用方先排空此批次再接收新写入。 */
    public boolean flush(long deadline) throws IOException {
        requireHost();
        if (closed) throw new IOException("施工更新端口已关闭");
        while (!pending.isEmpty()) {
            if (System.nanoTime() >= deadline) return false;
            if (active == null) {
                Map.Entry<Long, Changes> first = pending.entrySet().iterator().next();
                activeKey = first.getKey();
                active = first.getValue();
            }
            if (active.chunk == null && !prepare(deadline)) return false;
            if (phase == 0) {
                if (!active.columns) {
                    phase = 1;
                    continue;
                }
                while (column < active.columnTops.length) {
                    int index = column;
                    int top = active.columnTops[index];
                    if (top == 0) {
                        column++;
                        continue;
                    }
                    if (System.nanoTime() >= deadline) return false;
                    column++;
                    long started = System.nanoTime();
                    columnCalls++;
                    try {
                        relightColumn(index, top);
                    } catch (IOException | RuntimeException error) {
                        report("列光照更新失败", active.baseX() + (index & 15), -1,
                            active.baseZ() + (index >> 4), error);
                    } finally {
                        lightNanos += System.nanoTime() - started;
                    }
                }
                active.chunk.heightMapMinimum = Integer.MAX_VALUE;
                for (int height : active.chunk.heightMap)
                    active.chunk.heightMapMinimum = Math.min(active.chunk.heightMapMinimum, height);
                phase = 1;
            } else if (phase == 1 || phase == 2) {
                if (phase == 1 && world.provider.hasNoSky) {
                    phase = 2;
                    continue;
                }
                int next = active.lights.nextSetBit(light);
                if (next < 0) {
                    phase++;
                    light = 0;
                    continue;
                }
                if (System.nanoTime() >= deadline) return false;
                light = next + 1;
                int x = active.baseX() + (next & 15), y = next >> 8;
                int z = active.baseZ() + ((next >> 4) & 15);
                EnumSkyBlock type = phase == 1 ? EnumSkyBlock.Sky : EnumSkyBlock.Block;
                long started = System.nanoTime();
                try {
                    updateLight(type, x, y, z);
                } catch (IOException | RuntimeException error) {
                    report("单格" + type + "光照更新失败", x, y, z, error);
                } finally {
                    lightNanos += System.nanoTime() - started;
                }
            } else if (phase == 3) {
                if (!shuttingDown && !active.updates.isEmpty()) {
                    long started = System.nanoTime();
                    try {
                        if (!refresh.flush(active.chunk, active.updates, deadline)) return false;
                        refreshChunks++;
                        refreshCells += active.updates.cardinality();
                    } catch (IOException | RuntimeException error) {
                        refresh.reset();
                        report("区块客户端刷新失败", active.baseX(), -1, active.baseZ(), error);
                    } finally {
                        refreshNanos += System.nanoTime() - started;
                    }
                } else refresh.reset();
                phase = 4;
            } else {
                // 区块占用借自本次放置用途，由调用方在全部更新提交后统一释放。
                pending.remove(activeKey);
                active = null;
                phase = 0;
                column = 0;
                light = 0;
            }
        }
        return true;
    }

    private boolean prepare(long deadline) throws IOException {
        if (System.nanoTime() >= deadline) return false;
        if (!chunks.holds(active.baseX(), active.baseZ()))
            throw new IOException("施工更新缺少原动作持有的区块占用");
        active.chunk = world.getChunkFromChunkCoords(active.x, active.z);
        active.chunk.setChunkModified();
        return true;
    }

    private void updateLight(EnumSkyBlock type, int x, int y, int z) throws IOException {
        if (!world.doChunksNearChunkExist(x, y, z, 17)) throw new IOException("施工光照邻区块不完整");
        if (type == EnumSkyBlock.Sky) skyCalls++;
        else blockCalls++;
        if (!world.updateLightByType(type, x, y, z)) throw new IOException("原版光照更新未执行");
    }

    /** 保留旧列高度与最高变更格作为扫描入口；原版负责删光及跨区块传播。 */
    private void relightColumn(int index, int top) throws IOException {
        Chunk chunk = active.chunk;
        int x = index & 15, z = index >> 4, previous = chunk.heightMap[index];
        top = Math.max(top, previous);
        // 原版入口以 &255 读取旧高度；高度256保留真实扫描起点，顶格另外传播。
        if (previous == 256) chunk.heightMap[index] = 255;
        chunk.precipitationHeightMap[index] = -999;
        try {
            RELIGHT_COLUMN.invoke(chunk, x, top, z);
        } catch (IllegalAccessException error) {
            chunk.heightMap[index] = previous;
            throw new IOException("原版列光照入口不可用", error);
        } catch (InvocationTargetException error) {
            Throwable cause = error.getCause();
            if (cause instanceof Error) throw (Error) cause;
            throw new IOException("原版列光照修复失败", cause);
        }
        if (previous == 256 && !world.provider.hasNoSky)
            updateLight(EnumSkyBlock.Sky, active.baseX() + x, 255, active.baseZ() + z);
    }

    private void report(String message, int x, int y, int z, Exception error) {
        problem.accept(new IOException(message + "，继续后续内容 @ " + x + "," + y + "," + z, error));
    }

    /** 只统计平台显式入口；列入口内部的原版传播耗时计入 lightNanos。 */
    public String diagnostics() {
        requireHost();
        return "columnCalls=" + columnCalls + " skyCalls=" + skyCalls + " blockCalls=" + blockCalls
            + " refreshChunks=" + refreshChunks + " refreshCells=" + refreshCells
            + " lightNanos=" + lightNanos + " refreshNanos=" + refreshNanos;
    }

    @Override
    public void close() throws IOException {
        requireHost();
        if (closed) return;
        // 常规关闭同步提交已发生副作用；失败保留 pending，不以清空记录冒充收尾完成。
        if (!flush(Long.MAX_VALUE)) throw new IOException("施工更新尚未完成");
        closed = true;
    }

    /** 停机没有后续宿主机会，完成已发生内容的光照并省去客户端网络登记。 */
    public void shutdown() throws IOException {
        requireHost();
        if (closed) return;
        shuttingDown = true;
        close();
    }

    private static final class Changes {

        final int x, z;
        final BitSet updates = new BitSet(65536), lights = new BitSet(65536);
        final int[] columnTops = new int[256];
        boolean columns;
        Chunk chunk;

        Changes(int x, int z) {
            this.x = x;
            this.z = z;
        }

        int baseX() {
            return x << 4;
        }

        int baseZ() {
            return z << 4;
        }
    }
}
