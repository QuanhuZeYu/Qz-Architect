package club.heiqi.qz_architect.integration.minecraft.material;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.Collections;
import java.util.Map;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.projection.MaterialIdentity;
import club.heiqi.qz_architect.integration.minecraft.PlacementModeAdapter;
import club.heiqi.qz_architect.integration.minecraft.PlacementModeAdapter.Escrow;
import club.heiqi.qz_architect.integration.minecraft.PlacementModeAdapter.InventoryVerdict;
import net.minecraft.entity.player.EntityPlayerMP;

/** 来源链沿用注册顺序；每个测试用独立触发身份，避免进程级注册表互相抢占。 */
public class MaterialSourcesTest {

    @Test
    public void aRegisteredSourceDebitsOnlyTheRequestedGap() {
        TriggeredSource source = new TriggeredSource("source-a", 8L);
        MaterialSources.register(source);
        Escrow provided = MaterialSources.provide(null,club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirements(request(source.key, 3L)));
        assertNotNull(provided);
        assertTrue(provided.getVerdict().isSufficient());
        assertEquals(1, source.calls);
        assertEquals(request(source.key, 3L), provided.getTransferred());
        assertEquals(5L, source.stock);
    }

    @Test
    public void sourcesThatDoNotTakeOverAreSkipped() {
        TriggeredSource other = new TriggeredSource("source-unrelated", 8L);
        MaterialSources.register(other);
        assertNull(MaterialSources.provide(null,club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirements(request(club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.identity("test:unclaimed", 0, null), 1L))));
        assertEquals(0, other.calls);
        assertEquals(8L, other.stock);
    }

    /** 部分供应不等于零副作用失败，且第一个接管来源仍然短路后续来源。 */
    @Test
    public void theFirstRegisteredSourceWinsEvenWhenOnlyPartIsAvailable() {
        TriggeredSource first = new TriggeredSource("source-first", 2L);
        TriggeredSource second = new TriggeredSource("source-second", 8L, first.key);
        MaterialSources.register(first);
        MaterialSources.register(second);
        Escrow provided = MaterialSources.provide(null,club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirements(request(first.key, 5L)));
        assertNotNull(provided);
        assertFalse(provided.getVerdict().isSufficient());
        assertEquals(request(first.key, 2L), provided.getTransferred());
        assertEquals(0L, first.stock);
        assertEquals(1, first.calls);
        assertEquals(0, second.calls);
        provided.undo();
        provided.undo();
        assertEquals(2L, first.stock);
        assertEquals(8L, second.stock);
    }

    /** 扩展来源报告超缺口向量时不能给目标入账，查询层立即撤回来源。 */
    @Test
    public void anOverReportedTransferIsUndoneBeforeItCanReachTheDestination() {
        final MaterialIdentity key = club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.identity("test:source-overreported", 0, null);
        final long[] stock = { 8L };
        MaterialSources.register(new MaterialSourceAdapter() {
            @Override
            public String id() {
                return "source-overreported";
            }
            @Override
            public Escrow provide(EntityPlayerMP player, Map<club.heiqi.qz_architect.blueprint.projection.MaterialRequirement, Long> missing) {
                if (!missing.containsKey(club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirement(key))) {
                    return null;
                }
                stock[0] -= 4L;
                return new Escrow(InventoryVerdict.sufficient(), request(key, 4L), () -> stock[0] += 4L);
            }
        });
        assertThrows(IllegalArgumentException.class, () -> MaterialSources.provide(null,club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirements(request(key, 3L))));
        assertEquals(8L, stock[0]);
    }

    /** 来源不得改写缺口；回执也必须是不可变的实际量副本。 */
    @Test
    public void sourceRequestsAndReturnedTransfersAreImmutable() {
        final MaterialIdentity key = club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.identity("test:source-immutable", 0, null);
        MaterialSources.register(new MaterialSourceAdapter() {
            @Override
            public String id() {
                return "source-immutable";
            }
            @Override
            public Escrow provide(EntityPlayerMP player, Map<club.heiqi.qz_architect.blueprint.projection.MaterialRequirement, Long> missing) {
                if (!missing.containsKey(club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirement(key))) {
                    return null;
                }
                assertThrows(UnsupportedOperationException.class, () -> missing.put(club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirement(key), Long.valueOf(99L)));
                return new Escrow(InventoryVerdict.sufficient(), request(key,3L), () -> {});
            }
        });
        Escrow provided = MaterialSources.provide(null,club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirements(request(key, 3L)));
        assertThrows(UnsupportedOperationException.class, () -> provided.getTransferred().clear());
        assertEquals(request(key, 3L), provided.getTransferred());
    }

    @Test
    public void describeListsRegisteredSources() {
        MaterialSources.register(new TriggeredSource("source-described", 8L));
        assertTrue(MaterialSources.describe().values().toString().contains("source-described"));
    }

    private static Map<MaterialIdentity, Long> request(MaterialIdentity key, long count) {
        return Collections.singletonMap(key, Long.valueOf(count));
    }

    /** 用独立库存承接来源协议，真实目标信用由核心和 Registry 回归覆盖。 */
    private static final class TriggeredSource implements MaterialSourceAdapter {
        private final String id;
        private final MaterialIdentity key;
        private long stock;
        private int calls;

        private TriggeredSource(String id, long stock) {
            this(id, stock, club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.identity("test:" + id, 0, null));
        }

        private TriggeredSource(String id, long stock, MaterialIdentity key) {
            this.id = id;
            this.stock = stock;
            this.key = key;
        }

        @Override
        public String id() {
            return id;
        }

        @Override
        public PlacementModeAdapter.Escrow provide(EntityPlayerMP player, Map<club.heiqi.qz_architect.blueprint.projection.MaterialRequirement, Long> missing) {
            Long requested = missing.get(club.heiqi.qz_architect.integration.minecraft.MaterialTestValues.requirement(key));
            if (requested == null) {
                return null;
            }
            calls++;
            long taken = Math.min(stock, requested.longValue());
            Map<MaterialIdentity, Long> transferred = taken == 0L
                ? Collections.<MaterialIdentity, Long>emptyMap() : request(key, taken);
            InventoryVerdict verdict = taken == requested.longValue() ? InventoryVerdict.sufficient()
                : InventoryVerdict.shortage("source shortage");
            Escrow result = new Escrow(verdict, transferred, () -> stock += taken);
            stock -= taken;
            return result;
        }

        @Override
        public String toString() {
            return id;
        }
    }
}
