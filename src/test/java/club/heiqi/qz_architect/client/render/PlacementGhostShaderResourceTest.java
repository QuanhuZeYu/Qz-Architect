package club.heiqi.qz_architect.client.render;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import org.junit.Test;

public class PlacementGhostShaderResourceTest {

    @Test
    public void resourcesDeclareTheGlsl120DepthAwareContract() throws Exception {
        String vertex = read("/assets/qz_architect/shaders/placement_ghost.vert");
        String fragment = read("/assets/qz_architect/shaders/placement_ghost.frag");

        assertTrue(vertex.contains("#version 120"));
        assertTrue(fragment.contains("#version 120"));
        assertTrue(vertex.contains("uniform vec3 uCellOrigin"));
        assertTrue(vertex.contains("uniform vec3 uScanOrigin"));
        assertTrue(vertex.contains("uniform vec3 uScanAxis"));
        assertTrue(vertex.contains("varying vec3 vWorldPosition"));
        assertTrue(fragment.contains("uniform float uScanBand"));
        assertTrue(fragment.contains("uniform vec4 uStateTint"));
        assertTrue(fragment.contains("varying vec3 vWorldPosition"));
        assertTrue(fragment.contains("gl_FragColor"));
        assertFalse(vertex.contains("sampler2D uFramebuffer"));
        assertFalse(fragment.contains("sampler2D uFramebuffer"));
        assertFalse(fragment.contains("gl_FragCoord"));
    }

    private static String read(String resource) throws Exception {
        InputStream stream = PlacementGhostShaderResourceTest.class.getResourceAsStream(resource);
        assertNotNull(resource, stream);
        try {
            byte[] bytes = new byte[8192];
            int length = stream.read(bytes);
            return new String(bytes, 0, length, StandardCharsets.UTF_8);
        } finally {
            stream.close();
        }
    }
}
