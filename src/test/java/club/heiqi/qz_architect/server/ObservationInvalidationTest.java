package club.heiqi.qz_architect.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.placement.EffectivePlacementTarget;
import club.heiqi.qz_architect.blueprint.placement.ObservedWorldCell;
import club.heiqi.qz_architect.blueprint.placement.RegionBounds;
import club.heiqi.qz_architect.network.ConnectionEpoch;

/**
 * 观察失效与代语义的行为红：每格事实绑定完整水位，旧代不得覆盖新事实，重复事件合并。
 */
public class ObservationInvalidationTest {

    @Test
    public void cellFactBindsEveryGenerationWatermark() {
        ObservationGeneration generation = new ObservationGeneration(3L, 4L, 5L, ConnectionEpoch.of(6L), 7L, 8L);
        ObservedTargetState.CellState fact = new ObservedTargetState.CellState(
            new ObservationInvalidation.CellKey(0, 1, 64, 2),
            ObservedTargetState.Status.SATISFIED, generation, "content", null);

        assertEquals(3L, fact.targetGeneration());
        assertEquals(4L, fact.ruleGeneration());
        assertEquals(5L, fact.observationGeneration());
        assertEquals(6L, fact.connectionEpoch());
        assertEquals(7L, fact.chunkEpoch());
        assertEquals(8L, fact.batch());
        assertEquals("content", fact.source());
    }

    @Test
    public void olderResponseGenerationsAreRejectedButNewerAccepted() {
        ObservationGeneration current = ObservationGeneration.initial(1L, 1L, ConnectionEpoch.of(2L));
        assertTrue(current.accepts(current.nextObservation()));
        assertFalse("更旧的观察代不得覆盖新事实", current.nextObservation().accepts(current));
        assertFalse("旧连接代不得混入新会话",
            current.accepts(new ObservationGeneration(1L, 1L, 1L, ConnectionEpoch.of(1L), 0L, 1L)));
        assertFalse("规则代不同不得混拼",
            current.accepts(new ObservationGeneration(1L, 2L, 2L, ConnectionEpoch.of(2L), 0L, 2L)));
    }

    @Test
    public void chunkInvalidationAdvancesChunkEpochSoOldFactsCannotBeAdopted() {
        ObservationGeneration before = ObservationGeneration.initial(1L, 1L, ConnectionEpoch.of(1L));
        ObservationGeneration after = before.nextChunk();

        assertTrue(after.chunkEpoch() > before.chunkEpoch());
        assertFalse("区块失效后旧事实不得再被采纳", after.accepts(before));
        assertFalse("旧请求也不能接受新代事实为同一批", before.accepts(after));
    }

    @Test
    public void duplicateInvalidationsAreCoalesced() {
        ProjectionObservationService service = new ProjectionObservationService();
        ExcludedPlane plane = new ExcludedPlane();
        service.install(9L, 0, plane.bounds(), plane, new NoopWorld(),
            ObservationGeneration.initial(1L, 1L, ConnectionEpoch.of(1L)));

        service.invalidateCell(9L, 0, 0, 64, 0, ObservationInvalidation.InvalidationReason.BLOCK_CHANGE);
        service.invalidateCell(9L, 0, 0, 64, 0, ObservationInvalidation.InvalidationReason.BLOCK_CHANGE);
        List<ObservationInvalidation> drained = service.drainInvalidations(9L);

        assertEquals(1, drained.size());
        assertEquals(ObservationInvalidation.InvalidationReason.BLOCK_CHANGE, drained.get(0).reason());
    }

    /** 全部位置都明确忽略：分母为空，只用来验证失效事件队列。 */
    private static final class ExcludedPlane implements ProjectionObservationService.TargetPlane {

        private final RegionBounds bounds = RegionBounds.at(0, 64, 0, 1, 1, 1);

        private RegionBounds bounds() { return bounds; }

        @Override public long volume() { return 1L; }
        @Override public int worldX(long index) { return bounds.minX(); }
        @Override public int worldY(long index) { return bounds.minY(); }
        @Override public int worldZ(long index) { return bounds.minZ(); }
        @Override public long indexOf(int x, int y, int z) { return 0L; }

        @Override public ProjectionObservationService.PlannedCell plan(long index) {
            return ProjectionObservationService.PlannedCell.excluded("capture", "明确忽略");
        }
    }

    private static final class NoopWorld implements ProjectionObservationService.ObservationWorld {

        @Override public boolean chunkLoaded(int x, int z) { return false; }

        @Override public boolean observationAvailable(ObservedWorldCell cell, EffectivePlacementTarget target) {
            return false;
        }

        @Override public boolean stateMatches(ObservedWorldCell cell, EffectivePlacementTarget target) {
            return false;
        }

        @Override public boolean contentMatches(ObservedWorldCell cell, EffectivePlacementTarget target) {
            return false;
        }
    }

    /** 保留 import 的占位使用：地图只用于说明"每格一个事实"的口径。 */
    @SuppressWarnings("unused")
    private static final Map<Long, ObservedWorldCell> UNUSED = new HashMap<Long, ObservedWorldCell>();
}
