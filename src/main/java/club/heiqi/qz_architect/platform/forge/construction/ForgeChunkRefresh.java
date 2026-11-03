package club.heiqi.qz_architect.platform.forge.construction;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.function.Consumer;

import net.minecraft.server.management.PlayerManager;
import net.minecraft.world.IWorldAccess;
import net.minecraft.world.World;
import net.minecraft.world.WorldManager;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;

import cpw.mods.fml.relauncher.ReflectionHelper;

/** 合并原版待发送队列，保留 Forge 的阈值、全部真实坐标及 TE 描述包语义。 */
final class ForgeChunkRefresh {

    private static final Bindings BINDINGS = new Bindings();
    private final WorldServer world;
    private final Consumer<Throwable> problem;
    private final BitSet existing = new BitSet(65536);
    private final List<IWorldAccess> listeners = new ArrayList<>();
    private Chunk active;
    private BitSet changes;
    private int cell, listener;
    private boolean standard, fallback;

    ForgeChunkRefresh(WorldServer world, Consumer<Throwable> problem) {
        this.world = world;
        this.problem = problem;
    }

    /** 变更集合由调用方冻结；观察者逐格续进，原版队列的读取与合并在同一宿主机会完成。 */
    boolean flush(Chunk chunk, BitSet updates, long deadline) throws IOException {
        if (active == null) begin(chunk, updates);
        else if (active != chunk || changes != updates) throw new IOException("客户端刷新尚有未提交区块");
        while (cell >= 0) {
            if (fallback) {
                if (System.nanoTime() >= deadline) return false;
                world.markBlockForUpdate((chunk.xPosition << 4) + (cell & 15), cell >> 8,
                    (chunk.zPosition << 4) + ((cell >> 4) & 15));
            }
            while (listener < listeners.size()) {
                if (System.nanoTime() >= deadline) return false;
                IWorldAccess access = listeners.get(listener++);
                int x = (chunk.xPosition << 4) + (cell & 15), y = cell >> 8;
                int z = (chunk.zPosition << 4) + ((cell >> 4) & 15);
                try {
                    access.markBlockForUpdate(x, y, z);
                } catch (RuntimeException error) {
                    problem.accept(new IOException("世界观察者刷新失败 @ " + x + "," + y + "," + z, error));
                }
            }
            cell = changes.nextSetBit(cell + 1);
            listener = 0;
        }
        if (standard) {
            if (System.nanoTime() >= deadline) return false;
            merge(chunk, changes);
        }
        reset();
        return true;
    }

    private void begin(Chunk chunk, BitSet updates) throws IOException {
        if (BINDINGS.failure != null || world.getPlayerManager().getClass() != PlayerManager.class) {
            // 自定义宿主继续走正式世界入口，保留观察者与管理器覆写的行为。
            fallback = true;
            active = chunk;
            changes = updates;
            cell = changes.nextSetBit(0);
            return;
        }
        if (updates.length() > 65536) throw new IOException("客户端刷新坐标超出区块");
        try {
            Object raw = BINDINGS.worldAccesses.get(world);
            if (!(raw instanceof List<?>)) throw new IOException("世界观察者集合类型不兼容");
            for (Object candidate : new ArrayList<>((List<?>) raw)) {
                if (!(candidate instanceof IWorldAccess)) throw new IOException("世界观察者类型不兼容");
                IWorldAccess access = (IWorldAccess) candidate;
                if (access.getClass() == WorldManager.class) {
                    if (BINDINGS.accessWorld.get(access) != world)
                        throw new IOException("标准世界观察者绑定到其它世界");
                    standard = true;
                } else listeners.add(access);
            }
            if (standard && world.getPlayerManager().getClass() != PlayerManager.class)
                throw new IOException("玩家区块管理器具有自定义行为，无法等价合并刷新队列");
            active = chunk;
            changes = updates;
            cell = listeners.isEmpty() ? -1 : changes.nextSetBit(0);
        } catch (IllegalAccessException error) {
            reset();
            throw new IOException("无法读取标准世界刷新入口", error);
        } catch (IOException | RuntimeException error) {
            reset();
            throw error;
        }
    }

    @SuppressWarnings("unchecked")
    private void merge(Chunk chunk, BitSet updates) throws IOException {
        PlayerManager manager = world.getPlayerManager();
        if (manager.getClass() != PlayerManager.class)
            throw new IOException("玩家区块管理器具有自定义行为，无法等价合并刷新队列");
        try {
            Object watcher = BINDINGS.watcher.invoke(manager, chunk.xPosition, chunk.zPosition, false);
            if (watcher == null) return;
            if (watcher.getClass() != BINDINGS.watcher.getReturnType())
                throw new IOException("玩家区块观察者具有自定义行为，无法等价合并刷新队列");
            short[] locations = (short[]) BINDINGS.locations.get(watcher);
            int count = BINDINGS.count.getInt(watcher), mask = BINDINGS.mask.getInt(watcher);
            if (locations == null || count < 0 || count > locations.length || count > 65536)
                throw new IOException("玩家区块刷新队列状态无效");
            Object raw = BINDINGS.queued.get(manager);
            if (!(raw instanceof List<?>)) throw new IOException("玩家区块刷新调度集合类型不兼容");
            List<Object> queued = (List<Object>) raw;
            existing.clear();
            for (int i = 0; i < count; i++) existing.set(locations[i] & 65535);
            int added = 0;
            for (int next = updates.nextSetBit(0); next >= 0; next = updates.nextSetBit(next + 1)) {
                int packed = ((next & 15) << 12) | (((next >> 4) & 15) << 8) | (next >> 8);
                if (!existing.get(packed)) added++;
            }
            int required = count + added;
            if (required > 65536) throw new IOException("玩家区块刷新坐标并集超出区块");
            short[] merged = locations;
            if (required > merged.length)
                merged = Arrays.copyOf(merged, Math.max(required, Math.min(65536, merged.length * 2)));
            int appended = count;
            for (int next = updates.nextSetBit(0); next >= 0; next = updates.nextSetBit(next + 1)) {
                int packed = ((next & 15) << 12) | (((next >> 4) & 15) << 8) | (next >> 8);
                mask |= 1 << (next >> 12);
                if (!existing.get(packed)) {
                    merged[appended++] = (short) packed;
                    existing.set(packed);
                }
            }
            // 不保存跨 tick 的原队列快照；其它模组与原版此前登记的格位、顺序和 section mask 全部保留。
            if (count == 0 && appended != 0 && !queued.contains(watcher)) queued.add(watcher);
            BINDINGS.locations.set(watcher, merged);
            BINDINGS.mask.setInt(watcher, mask);
            BINDINGS.count.setInt(watcher, appended);
        } catch (IllegalAccessException error) {
            throw new IOException("无法合并标准玩家区块刷新队列", error);
        } catch (InvocationTargetException error) {
            Throwable cause = error.getCause();
            if (cause instanceof Error) throw (Error) cause;
            throw new IOException("无法获取标准玩家区块观察者", cause);
        }
    }

    void reset() {
        active = null;
        changes = null;
        listeners.clear();
        existing.clear();
        cell = 0;
        listener = 0;
        standard = false;
        fallback = false;
    }

    /** 标准及 SRG 名称仅解析一次；不兼容宿主明确反馈，不退成漏格或缺 TE 的近似刷新。 */
    private static final class Bindings {

        Field worldAccesses, accessWorld, queued, locations, count, mask;
        Method watcher;
        IOException failure;

        Bindings() {
            try {
                worldAccesses = ReflectionHelper.findField(World.class, "worldAccesses", "field_73021_x");
                accessWorld = ReflectionHelper.findField(WorldManager.class, "theWorldServer", "field_72782_b");
                queued = ReflectionHelper.findField(PlayerManager.class, "chunkWatcherWithPlayers", "field_72697_d");
                watcher = ReflectionHelper.findMethod(PlayerManager.class, null,
                    new String[] { "getOrCreateChunkWatcher", "func_72690_a" }, int.class, int.class, boolean.class);
                Class<?> type = watcher.getReturnType();
                locations = ReflectionHelper.findField(type, "locationOfBlockChange", "field_151254_d");
                count = ReflectionHelper.findField(type, "numberOfTilesToUpdate", "field_73262_e");
                mask = ReflectionHelper.findField(type, "flagsYAreasToUpdate", "field_73260_f");
            } catch (RuntimeException error) {
                failure = new IOException("标准 Forge 区块刷新入口不可用", error);
            }
        }

        void require() throws IOException {
            if (failure != null) throw new IOException("标准 Forge 区块刷新入口不可用", failure);
        }
    }
}
