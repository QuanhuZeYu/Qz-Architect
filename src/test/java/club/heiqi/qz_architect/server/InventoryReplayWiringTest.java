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
        lock.invoke(null, projection, OWNER, Long.valueOf(7L));

        assertEquals(ProjectionState.CLOSING, projection.getState());
        assertEquals(Long.valueOf(10L), projection.getClosingOpeningBalance().get(ITEM));
        assertTrue(projection.getInventoryLedger().pendingSettlements(3L).isEmpty());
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
