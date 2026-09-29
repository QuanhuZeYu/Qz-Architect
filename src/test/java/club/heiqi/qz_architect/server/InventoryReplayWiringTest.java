package club.heiqi.qz_architect.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.placement.LayerOrder;
import club.heiqi.qz_architect.blueprint.placement.PlacementMode;
import club.heiqi.qz_architect.blueprint.projection.InventoryAction;
import club.heiqi.qz_architect.blueprint.projection.MaterialIdentity;
import club.heiqi.qz_architect.blueprint.projection.PersistentInventoryLedger;
import club.heiqi.qz_architect.blueprint.projection.Projection;
import club.heiqi.qz_architect.blueprint.projection.ProjectionState;
import club.heiqi.qz_architect.blueprint.projection.SettlementRecord;
import club.heiqi.qz_architect.blueprint.projection.SettlementState;
import club.heiqi.qz_architect.blueprint.projection.TransferKey;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.integration.minecraft.MaterialTestValues;

/** 注册表在装载与冻结终结责任前先重放库存责任：重启撤回未尝试扣款，取消冻结的是重放后的 B。 */
public class InventoryReplayWiringTest {

    private static final MaterialIdentity ITEM = MaterialTestValues.identity("minecraft:cobblestone", 0, null);
    private static final SettlementRecord.Origin ORIGIN = new SettlementRecord.Origin("minecraft:chest", "none", 1L);
    private static final String OWNER = "00000000-0000-0000-0000-0000000000aa";

    private static Projection projection(long id, long buffered) {
        Projection projection = new Projection(id, OWNER, "Owner", 0, 0, 64, 0, OrthogonalTransform.identity(),
            LayerOrder.DEFAULT, PlacementMode.STRICT, false, new byte[] {1}, 1L);
        projection.getBuffer().deposit(ITEM, buffered);
        return projection;
    }

    @Test
    public void loadingReplaysResponsibilityBeforeChoosingTheExecutablePhaseAndPersistsIt() throws Exception {
        File world = Files.createTempDirectory("qz-inventory-replay").toFile();
        Projection reserved = projection(1L, 10L);
        reserved.getInventoryLedger().reserve(TransferKey.of("a"), InventoryAction.DELIVERY, 4L, ITEM, ORIGIN);
        Projection attempting = projection(2L, 10L);
        PersistentInventoryLedger ledger = attempting.getInventoryLedger();
        ledger.reserve(TransferKey.of("b"), InventoryAction.DELIVERY, 5L, ITEM, ORIGIN);
        ledger.beginAttempt(TransferKey.of("b"));
        ledger.commitDelivery(TransferKey.of("b"), 1L);
        attempting.setState(ProjectionState.BUILDING);
        assertTrue(ProjectionStore.save(world, reserved));
        assertTrue(ProjectionStore.save(world, attempting));

        ServerProjectionRegistry registry = registry(world);
        invoke(registry, "loadProjections");

        Map<Long, Projection> loaded = projections(registry);
        assertEquals(10L, loaded.get(Long.valueOf(1L)).getBuffer().amountOf(ITEM));
        assertTrue(loaded.get(Long.valueOf(1L)).getSuppliedTotals().isEmpty());
        Projection interrupted = loaded.get(Long.valueOf(2L));
        assertEquals(ProjectionState.MARKED, interrupted.getState());
        assertEquals(5L, interrupted.getBuffer().amountOf(ITEM));
        assertEquals(SettlementState.SETTLING,
            interrupted.getInventoryLedger().pendingSettlements(2L).get(0).state());

        // 落盘的是重放后的账：再换一次世界会话不会再撤回一次。
        List<Projection> reloaded = ProjectionStore.loadAll(world);
        assertEquals(10L, reloaded.get(0).getBuffer().amountOf(ITEM));
        assertTrue(reloaded.get(0).getInventoryLedger().pendingSettlements(1L).isEmpty());
        assertEquals(SettlementState.SETTLING,
            reloaded.get(1).getInventoryLedger().pendingSettlements(2L).get(0).state());
    }

    @Test
    public void closingFreezesTheReplayedBalance() throws Exception {
        Projection projection = projection(3L, 10L);
        projection.getInventoryLedger().reserve(TransferKey.of("c"), InventoryAction.DELIVERY, 4L, ITEM, ORIGIN);

        Method lock = ServerProjectionRegistry.class.getDeclaredMethod("lockClosing",
            Projection.class, String.class, long.class);
        lock.setAccessible(true);
        assertEquals(Boolean.TRUE, lock.invoke(null, projection, OWNER, Long.valueOf(7L)));

        assertEquals(ProjectionState.CLOSING, projection.getState());
        assertEquals(Long.valueOf(10L), projection.getClosingOpeningBalance().get(ITEM));
        assertTrue(projection.getInventoryLedger().pendingSettlements(3L).isEmpty());
    }

    @Test
    public void closingIsNotFrozenWhenTheReplayCannotCreditItsReturns() throws Exception {
        Projection projection = projection(4L, Long.MAX_VALUE - 4L);
        PersistentInventoryLedger ledger = projection.getInventoryLedger();
        ledger.reserve(TransferKey.of("d"), InventoryAction.DELIVERY, 4L, ITEM, ORIGIN);
        ledger.beginAttempt(TransferKey.of("d"));
        ledger.recordNoEffect(TransferKey.of("d"), 4L);
        projection.getBuffer().deposit(ITEM, 8L);
        ProjectionState before = projection.getState();

        Method lock = ServerProjectionRegistry.class.getDeclaredMethod("lockClosing",
            Projection.class, String.class, long.class);
        lock.setAccessible(true);

        // 返还入账溢出：不能冻结一份永远存不下来的 CLOSING，调用方据此回报存储不可用。
        assertEquals(Boolean.FALSE, lock.invoke(null, projection, OWNER, Long.valueOf(8L)));
        assertEquals(before, projection.getState());
        assertTrue(projection.getClosingOpeningBalance().isEmpty());
        assertEquals(Long.MAX_VALUE, projection.getBuffer().amountOf(ITEM));
    }

    @Test
    public void closingKeepsTheArchiveWhileAnEffectIsStillUnknown() throws Exception {
        Projection projection = projection(5L, 10L);
        PersistentInventoryLedger ledger = projection.getInventoryLedger();
        ledger.reserve(TransferKey.of("e"), InventoryAction.DELIVERY, 4L, ITEM, ORIGIN);
        ledger.beginAttempt(TransferKey.of("e"));
        ledger.markUnknown(TransferKey.of("e"), 4L, "timeout");

        Method retains = ServerProjectionRegistry.class.getDeclaredMethod("retainsUnresolvedTransfers",
            Projection.class);
        retains.setAccessible(true);
        assertEquals("删档会丢掉已扣款、效果未知的责任", Boolean.TRUE, retains.invoke(null, projection));

        ledger.resolveUnknownDelivered(TransferKey.of("e"), 4L);
        assertEquals(Boolean.FALSE, retains.invoke(null, projection));
    }

    private static ServerProjectionRegistry registry(File directory) throws Exception {
        Constructor<ServerProjectionRegistry> constructor = ServerProjectionRegistry.class.getDeclaredConstructor();
        constructor.setAccessible(true);
        ServerProjectionRegistry registry = constructor.newInstance();
        Field field = ServerProjectionRegistry.class.getDeclaredField("worldDirectory");
        field.setAccessible(true);
        field.set(registry, directory);
        return registry;
    }

    private static void invoke(ServerProjectionRegistry registry, String name) throws Exception {
        Method method = ServerProjectionRegistry.class.getDeclaredMethod(name);
        method.setAccessible(true);
        method.invoke(registry);
    }

    @SuppressWarnings("unchecked")
    private static Map<Long, Projection> projections(ServerProjectionRegistry registry) throws Exception {
        Field field = ServerProjectionRegistry.class.getDeclaredField("projections");
        field.setAccessible(true);
        return (Map<Long, Projection>) field.get(registry);
    }
}
