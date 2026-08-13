package club.heiqi.qz_architect.integration.minecraft.client;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import club.heiqi.qz_architect.blueprint.ghost.GhostMesh;
import net.minecraft.util.IIcon;

public class MinecraftGhostModelGeometryTest {

    private static final float EPSILON = 0.00001F;
    private static final IIcon ICON = new LinearIcon();

    @Test
    public void ladderMetadataSelectsEachInsetPlane() {
        for (int metadata = 2; metadata <= 5; metadata++) {
            GhostMesh.Builder builder = GhostMesh.builder();
            assertTrue(MinecraftGhostModelResolver.appendLadderGeometry(
                builder, ICON, 2.0D, 3.0D, 4.0D, metadata));
            GhostMesh mesh = builder.build();
            assertEquals(1, mesh.getQuadCount());
            if (metadata < 4) {
                assertConstant(mesh, 2, metadata == 2 ? 4.95F : 4.05F);
            } else {
                assertConstant(mesh, 0, metadata == 4 ? 2.95F : 2.05F);
            }
        }
        assertFalse(MinecraftGhostModelResolver.appendLadderGeometry(
            GhostMesh.builder(), ICON, 0.0D, 0.0D, 0.0D, 1));
    }

    @Test
    public void everyRailShapeIsDoubleSidedAndAscendingShapesRiseOneBlock() {
        for (int shape = 0; shape <= 9; shape++) {
            GhostMesh.Builder builder = GhostMesh.builder();
            assertTrue(MinecraftGhostModelResolver.appendRailGeometry(
                builder, ICON, 2.0D, 3.0D, 4.0D, shape));
            GhostMesh mesh = builder.build();
            assertEquals(2, mesh.getQuadCount());
            for (int vertex = 0; vertex < 4; vertex++) {
                assertVertexEquals(mesh, vertex, mesh, 7 - vertex);
            }
            float expectedMaxY = shape >= 2 && shape <= 5 ? 4.0625F : 3.0625F;
            assertEquals(expectedMaxY, maximum(mesh, 1), EPSILON);
        }
    }

    @Test
    public void torchUsesVanillaFallbackAndWallLift() {
        GhostMesh fallback = torch(0);
        GhostMesh standing = torch(5);
        GhostMesh highBits = torch(15);
        assertEquals(6, standing.getQuadCount());
        assertMeshEquals(fallback, standing);
        assertMeshEquals(highBits, standing);

        GhostMesh wall = torch(1);
        assertEquals(6, wall.getQuadCount());
        assertEquals(1.2F, maximum(wall, 1), EPSILON);
        assertEquals(1.0F, maximum(standing, 1), EPSILON);
    }

    private static GhostMesh torch(int metadata) {
        GhostMesh.Builder builder = GhostMesh.builder();
        assertTrue(MinecraftGhostModelResolver.appendTorchGeometry(
            builder, ICON, 0.0D, 0.0D, 0.0D, metadata));
        return builder.build();
    }

    private static void assertConstant(GhostMesh mesh, int component, float expected) {
        for (int vertex = 0; vertex < mesh.getVertexCount(); vertex++) {
            assertEquals(expected, mesh.get(vertex, component), EPSILON);
        }
    }

    private static float maximum(GhostMesh mesh, int component) {
        float maximum = -Float.MAX_VALUE;
        for (int vertex = 0; vertex < mesh.getVertexCount(); vertex++) {
            maximum = Math.max(maximum, mesh.get(vertex, component));
        }
        return maximum;
    }

    private static void assertVertexEquals(GhostMesh left, int leftVertex, GhostMesh right, int rightVertex) {
        for (int component = 0; component < GhostMesh.FLOATS_PER_VERTEX; component++) {
            assertEquals(left.get(leftVertex, component), right.get(rightVertex, component), EPSILON);
        }
    }

    private static void assertMeshEquals(GhostMesh left, GhostMesh right) {
        assertEquals(left.getVertexCount(), right.getVertexCount());
        for (int vertex = 0; vertex < left.getVertexCount(); vertex++) {
            assertVertexEquals(left, vertex, right, vertex);
        }
    }

    private static final class LinearIcon implements IIcon {

        @Override
        public int getIconWidth() { return 16; }

        @Override
        public int getIconHeight() { return 16; }

        @Override
        public float getMinU() { return 0.0F; }

        @Override
        public float getMaxU() { return 1.0F; }

        @Override
        public float getInterpolatedU(double value) { return (float) (value / 16.0D); }

        @Override
        public float getMinV() { return 0.0F; }

        @Override
        public float getMaxV() { return 1.0F; }

        @Override
        public float getInterpolatedV(double value) { return (float) (value / 16.0D); }

        @Override
        public String getIconName() { return "test"; }
    }
}
