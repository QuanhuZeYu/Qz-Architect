package club.heiqi.qz_architect.client.render;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.InputStream;

import org.junit.Test;

public class PlacementGhostShaderResourceTest {

    @Test
    public void shaderResourcesArePackagedAndReadable() throws Exception {
        assertReadable("/assets/qz_architect/shaders/placement_ghost.vert");
        assertReadable("/assets/qz_architect/shaders/placement_ghost.frag");
    }

    private static void assertReadable(String resource) throws Exception {
        try (InputStream stream = PlacementGhostShaderResourceTest.class.getResourceAsStream(resource)) {
            assertNotNull(resource, stream);
            assertTrue("shader 资源不能是空文件", stream.read() >= 0);
        }
    }
}
