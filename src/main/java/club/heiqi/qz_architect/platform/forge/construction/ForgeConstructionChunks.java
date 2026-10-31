package club.heiqi.qz_architect.platform.forge.construction;

import java.io.IOException;

import club.heiqi.qz_architect.core.construction.ConstructionFailure;

import net.minecraft.world.ChunkCoordIntPair;
import net.minecraft.world.WorldServer;
import net.minecraftforge.common.ForgeChunkManager;
import net.minecraftforge.common.ForgeChunkManager.Ticket;

/** 宿主线程管理动作期间的区块占用；票据按运行周期释放，加载配额由 Forge 服务器配置维护。 */
public final class ForgeConstructionChunks implements AutoCloseable {

    private static Object mod;
    private final Thread host = Thread.currentThread();
    private final WorldServer world;
    private final java.util.Map<ChunkCoordIntPair, Ticket> tickets = new java.util.HashMap<>();

    public static void initialize(Object instance) {
        mod = instance;
        ForgeChunkManager.setForcedChunkLoadingCallback(instance, (tickets, loadedWorld) -> {
            // 加载占用是本次运行资源；重启后业务作业按需重新申请。
            for (Ticket saved : tickets) ForgeChunkManager.releaseTicket(saved);
        });
    }

    public ForgeConstructionChunks(WorldServer world) {
        this.world = world;
    }

    private void requireHost() {
        if (Thread.currentThread() != host) throw new ConstructionFailure("建造区块占用必须在服务器宿主线程");
    }

    public boolean holds(int x, int z) {
        requireHost();
        return tickets.containsKey(new ChunkCoordIntPair(x >> 4, z >> 4));
    }

    /** 宿主配置或有界占用能力不足；调用方作为预期能力缺口反馈。 */
    public static class CapacityGap extends IOException {

        private static final long serialVersionUID = 1L;

        public CapacityGap(String message) {
            super(message);
        }
    }

    /** 区块加载返回后仍可能尚未就绪；作业日志按类型汇总此类高频缺口。 */
    static final class ChunkNotReadyException extends CapacityGap {

        private static final long serialVersionUID = 1L;

        ChunkNotReadyException(ChunkCoordIntPair chunk) {
            super("动作区块尚未就绪 chunk=" + chunk.chunkXPos + "," + chunk.chunkZPos);
        }
    }

    public void acquire(int x, int z) throws IOException {
        requireHost();
        if (holds(x, z)) return;
        if (tickets.size() >= 64) throw new CapacityGap("安装组区块占用超限");
        if (mod == null) throw new ConstructionFailure("建造区块加载回调尚未注册");
        Ticket next = ForgeChunkManager.requestTicket(mod, world, ForgeChunkManager.Type.NORMAL);
        if (next == null) throw new CapacityGap("Forge 未提供建造区块票据，请检查服务器区块加载配置");
        Ticket ticket = next;
        ChunkCoordIntPair chunk = new ChunkCoordIntPair(x >> 4, z >> 4);
        tickets.put(chunk, ticket);
        try {
            ForgeChunkManager.forceChunk(ticket, chunk);
            if (!ticket.getChunkList()
                .contains(chunk)) throw new IOException("Forge 未保留动作所需区块占用");
            world.getChunkFromChunkCoords(chunk.chunkXPos, chunk.chunkZPos);
            if (!world.getChunkProvider()
                .chunkExists(chunk.chunkXPos, chunk.chunkZPos)) throw new ChunkNotReadyException(chunk);
        } catch (IOException | RuntimeException failure) {
            try {
                close();
            } catch (RuntimeException cleanup) {
                cleanup.addSuppressed(failure);
                throw new ConstructionFailure("区块申请失败后无法释放占用", cleanup);
            }
            throw failure;
        }
    }

    private java.util.Set<ChunkCoordIntPair> requested = java.util.Collections.emptySet();
    private final java.util.ArrayDeque<ChunkCoordIntPair> releasing = new java.util.ArrayDeque<>(),
        loading = new java.util.ArrayDeque<>();

    /** 稀疏区域并集最多保留64区块；释放、申请和加载均在单次宿主截止时间内续进。 */
    public boolean retainRegions(java.util.List<int[]> regions, long deadline) throws IOException {
        requireHost();
        java.util.Set<ChunkCoordIntPair> wanted = new java.util.LinkedHashSet<>();
        if (regions.size() > 64) throw new CapacityGap("区块占用区域数量超限");
        for (int[] region : regions) {
            if (region.length != 4) throw new ConstructionFailure("区块区域参数无效");
            long width = (long) region[2] - region[0] + 1, depth = (long) region[3] - region[1] + 1;
            if (width <= 0 || depth <= 0 || width > 64 || depth > 64 || width * depth > 64)
                throw new CapacityGap("区块占用区域超过有界上限");
            for (long x = region[0]; x <= region[2]; x++) for (long z = region[1]; z <= region[3]; z++) {
                wanted.add(new ChunkCoordIntPair((int) x, (int) z));
                if (wanted.size() > 64) throw new CapacityGap("安装组区块占用超限");
            }
        }
        if (!wanted.equals(requested)) {
            requested = wanted;
            releasing.clear();
            loading.clear();
            for (ChunkCoordIntPair held : tickets.keySet()) if (!wanted.contains(held)) releasing.addLast(held);
            for (ChunkCoordIntPair needed : wanted) if (!tickets.containsKey(needed)) loading.addLast(needed);
        }
        while (!releasing.isEmpty()) {
            if (System.nanoTime() >= deadline) return false;
            ChunkCoordIntPair at = releasing.peekFirst();
            Ticket ticket = tickets.get(at);
            if (ticket != null) {
                try { ForgeChunkManager.releaseTicket(ticket); }
                catch (RuntimeException failure) { throw new ConstructionFailure("切换施工区域时无法释放区块占用", failure); }
                tickets.remove(at);
            }
            releasing.removeFirst();
        }
        while (!loading.isEmpty()) {
            if (System.nanoTime() >= deadline) return false;
            ChunkCoordIntPair at = loading.peekFirst();
            acquire(Math.multiplyExact(at.chunkXPos, 16), Math.multiplyExact(at.chunkZPos, 16));
            loading.removeFirst();
        }
        return true;
    }

    public void retainChunks(int minX, int minZ, int maxX, int maxZ) throws IOException {
        retainRegions(java.util.Collections.singletonList(new int[] { minX, minZ, maxX, maxZ }), Long.MAX_VALUE);
    }

    @Override
    public void close() {
        requireHost();
        RuntimeException failed = null;
        java.util.Iterator<Ticket> iterator = tickets.values()
            .iterator();
        while (iterator.hasNext()) {
            Ticket held = iterator.next();
            try {
                ForgeChunkManager.releaseTicket(held);
                iterator.remove();
            } catch (RuntimeException e) {
                if (failed == null) failed = e;
                else failed.addSuppressed(e);
            }
        }
        requested = java.util.Collections.emptySet();
        releasing.clear();
        loading.clear();
        if (failed != null) throw new ConstructionFailure("施工区块资源释放失败", failed);
    }
}
