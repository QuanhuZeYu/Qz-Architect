package club.heiqi.qz_architect.client.render;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.io.OutputStream;

import club.heiqi.qz_architect.blueprint.io.QzbpCodec;
import club.heiqi.qz_architect.blueprint.model.Blueprint;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.model.CubicCell;
import club.heiqi.qz_architect.blueprint.model.PaletteIdVolume;
import club.heiqi.qz_architect.blueprint.placement.LayerOrder;
import club.heiqi.qz_architect.blueprint.placement.LayerSliceGrid;
import club.heiqi.qz_architect.client.placement.BlueprintFileLoader;
import club.heiqi.qz_architect.client.placement.ClientPlacementSession;

import club.heiqi.qz_architect.blueprint.model.StateValue;
import club.heiqi.qz_architect.blueprint.placement.RegionBounds;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;

public class PlacementScanContextTest {
    private club.heiqi.qz_architect.integration.minecraft.ContentRulesTestSupport rulesScope;

    @org.junit.Before
    public void publishContentRules() throws Exception {
        rulesScope = new club.heiqi.qz_architect.integration.minecraft.ContentRulesTestSupport();
        rulesScope.publish();
    }

    @org.junit.After
    public void restoreContentRules() {
        if (rulesScope != null) rulesScope.close();
    }

    @Rule
    public final TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void allSixOrdersFollowBuildLayersAcrossEveryRotationAndMirror() throws Exception {
        Path game = temporaryFolder.newFolder("scan-game").toPath();
        Path file = game.resolve("qz_architect/blueprints/scan.qzbp");
        Files.createDirectories(file.getParent());
        BlueprintHeader header = new BlueprintHeader(ContentId.parse("test:scan"), "Scan", 3, 5, 7);
        PaletteIdVolume.Builder ids = new PaletteIdVolume.Builder(CubicCell.VOLUME, 1);
        for (int index = 0; index < CubicCell.VOLUME; index++) ids.append(0);
        Blueprint blueprint = Blueprint.builder(header).append(new CubicCell(
            new BlueprintState[] { BlueprintState.empty() }, ids.freeze())).build();
        try (OutputStream output = Files.newOutputStream(file)) {
            QzbpCodec.write(blueprint, output);
        }
        BlueprintFileLoader loader = new BlueprintFileLoader(game);
        BlueprintFileLoader.LoadedBlueprint loaded = loader.load(loader.list().getEntries().get(0));
        StateValue.Direction[][] directions = {
            { StateValue.Direction.EAST, StateValue.Direction.WEST },
            { StateValue.Direction.UP, StateValue.Direction.DOWN },
            { StateValue.Direction.SOUTH, StateValue.Direction.NORTH } };
        for (OrthogonalTransform transform : allTransforms()) {
            ClientPlacementSession session = new ClientPlacementSession(loaded, 0,
                RegionBounds.at(-19, 20, -3, 3, 5, 7));
            session.applyTransform(transform);
            // 同一会话依次切换六向：旋转/镜像只改变范围，不得替换用户选定的世界方向。
            for (int axis = 0; axis < directions.length; axis++) {
                for (LayerOrder.Direction orderDirection : LayerOrder.Direction.values()) {
                    LayerOrder order = new LayerOrder(axis, orderDirection);
                    session.setLayerOrder(order);
                    PlacementScanContext context = PlacementScanContext.from(session);
                    RegionBounds bounds = session.scopedBounds();
                    StateValue.Direction direction = directions[axis][orderDirection.ordinal()];
                    assertEquals(direction, context.axisDirection());
                    assertEquals(expectedLayerCount(direction, bounds), context.layerCount());
                    assertEquals(expectedStart(direction, bounds), context.axisStart());
                    assertEquals(expectedStep(direction), context.axisStep());
                    LayerSliceGrid grid = new LayerSliceGrid(bounds, order);
                    for (long layer = 0; layer < context.layerCount(); layer++) {
                        assertEquals(grid.layerCoordinate(layer * grid.slicesPerLayer()),
                            context.axisCoordinate(layer));
                    }
                }
            }
        }
        assertEquals(48, allTransforms().size());
    }

    @Test
    public void scanCoordinateStartsAtTheFirstLayerCenterForBothDirections() {
        RegionBounds bounds = RegionBounds.at(10, 20, 30, 3, 5, 7);
        for (int axis = 0; axis < 3; axis++) {
            for (LayerOrder.Direction direction : LayerOrder.Direction.values()) {
                PlacementScanContext context = PlacementScanContext.from(new LayerOrder(axis, direction), bounds);
                double expectedStart = context.axisStart() + 0.5D;
                assertEquals(expectedStart, context.scanCoordinate(0.0D), 0.0D);
                assertEquals(expectedStart + context.axisStep() * context.layerCount() * 0.5D,
                    context.scanCoordinate(0.5D), 0.0D);
            }
        }
    }

    @Test
    public void normalizedPositionWrapsAndStaysWithinTheScanDomain() {
        RegionBounds bounds = RegionBounds.at(0, 0, 0, 2, 3, 4);
        PlacementScanContext context = PlacementScanContext.from(
            LayerOrder.DEFAULT, bounds);
        long periodNanos = 2_400_000_000L;
        assertEquals(0.0D, context.normalizedPosition(0L, periodNanos), 0.0D);
        assertEquals(0.5D, context.normalizedPosition(1_200_000_000L, periodNanos), 0.0D);
        assertEquals(0.0D, context.normalizedPosition(periodNanos, periodNanos), 0.0D);
        assertTrue(context.normalizedPosition(-1L, periodNanos) >= 0.0D);
        assertTrue(context.normalizedPosition(-1L, periodNanos) < 1.0D);
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsNonPositiveAnimationPeriod() {
        PlacementScanContext.from(LayerOrder.DEFAULT,
            RegionBounds.at(0, 0, 0, 1, 1, 1)).normalizedPosition(0L, 0L);
    }

    private static long expectedLayerCount(StateValue.Direction direction, RegionBounds bounds) {
        switch (direction) {
            case DOWN:
            case UP:
                return bounds.sizeY();
            case NORTH:
            case SOUTH:
                return bounds.sizeZ();
            case WEST:
            case EAST:
                return bounds.sizeX();
            default:
                throw new AssertionError(direction);
        }
    }

    private static int expectedStart(StateValue.Direction direction, RegionBounds bounds) {
        switch (direction) {
            case DOWN: return bounds.maxY();
            case UP: return bounds.minY();
            case NORTH: return bounds.maxZ();
            case SOUTH: return bounds.minZ();
            case WEST: return bounds.maxX();
            case EAST: return bounds.minX();
            default: throw new AssertionError(direction);
        }
    }

    private static int expectedStep(StateValue.Direction direction) {
        switch (direction) {
            case DOWN:
            case NORTH:
            case WEST:
                return -1;
            case UP:
            case SOUTH:
            case EAST:
                return 1;
            default:
                throw new AssertionError(direction);
        }
    }

    private static Set<OrthogonalTransform> allTransforms() {
        OrthogonalTransform[] generators = {
            OrthogonalTransform.quarterTurnX(), OrthogonalTransform.quarterTurnY(),
            OrthogonalTransform.quarterTurnZ(), OrthogonalTransform.mirrorX() };
        Set<OrthogonalTransform> result = new HashSet<>();
        ArrayDeque<OrthogonalTransform> pending = new ArrayDeque<>();
        result.add(OrthogonalTransform.identity());
        pending.add(OrthogonalTransform.identity());
        while (!pending.isEmpty()) {
            OrthogonalTransform current = pending.removeFirst();
            for (OrthogonalTransform generator : generators) {
                OrthogonalTransform next = current.then(generator);
                if (result.add(next)) pending.addLast(next);
            }
        }
        return result;
    }
}
