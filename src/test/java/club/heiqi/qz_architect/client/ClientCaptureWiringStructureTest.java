package club.heiqi.qz_architect.client;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import org.junit.Test;

public class ClientCaptureWiringStructureTest {

    @Test
    public void controllerRejectsSameActualKeyCodeBeforeDispatch() throws Exception {
        String source = source("club/heiqi/qz_architect/client/ClientBlueprintCaptureController.java");

        assertTrue(source.contains("int first = firstCornerKey.getKeyCode()"));
        assertTrue(source.contains("hasKeyConflict() && (firstEdge || secondEdge || placementEdge)"));
        assertTrue(source.contains("setFirstCorner(world)"));
        assertTrue(source.indexOf("hasKeyConflict() && (firstEdge || secondEdge || placementEdge)")
            < source.indexOf("setFirstCorner(world)"));
    }

    @Test
    public void controllerChecksTheActualClientChunkWithoutLoading() throws Exception {
        String source = source("club/heiqi/qz_architect/client/ClientBlueprintCaptureController.java");

        assertTrue(source.contains("getClass() != ChunkProviderClient.class"));
        assertTrue(source.contains("provider.provideChunk"));
        assertTrue(source.contains("chunk.isEmpty()"));
        assertTrue(source.contains("!chunk.isChunkLoaded"));
        assertTrue(source.contains("!chunk.isAtLocation"));
        assertFalse(source.contains(".chunkExists("));
        assertFalse(source.contains(".loadChunk("));
        assertFalse(source.contains(".getChunkFromChunkCoords("));
    }

    @Test
    public void secondCornerPreviewsBeforeAnyWorldReadOrSave() throws Exception {
        String source = source("club/heiqi/qz_architect/client/ClientBlueprintCaptureController.java");
        int enterPreview = source.indexOf("private void enterPreview");
        int confirmPreview = source.indexOf("private void confirmPreview");
        int save = source.indexOf("store.save");

        assertTrue(enterPreview >= 0);
        assertTrue(confirmPreview > enterPreview);
        assertTrue(save > confirmPreview);
        String enterPreviewBody = source.substring(enterPreview, confirmPreview);
        assertTrue(source.contains("confirmPreview(world)"));
        assertTrue(source.contains("cancelPreview()"));
        assertTrue(source.contains("previewSession.begin(new CapturePreview"));
        assertTrue(source.contains("previewSession.confirm()"));
        assertTrue(source.contains("previewSession.clear()"));
        assertFalse(enterPreviewBody.contains("stateAdapter.read"));
        assertFalse(enterPreviewBody.contains("allChunksLoaded"));
        assertFalse(enterPreviewBody.contains("store.save"));
    }

    @Test
    public void rendererUsesForgeWorldEventAndRestoresGlState() throws Exception {
        String source = source("club/heiqi/qz_architect/client/BlueprintPreviewRenderer.java");

        assertTrue(source.contains("MinecraftForge.EVENT_BUS.register(this)"));
        assertTrue(source.contains("RenderWorldLastEvent"));
        assertTrue(source.contains("glPushAttrib(GL11.GL_ALL_ATTRIB_BITS)"));
        assertTrue(source.contains("glPopAttrib()"));
        assertTrue(source.contains("glPushClientAttrib(GL11.GL_CLIENT_VERTEX_ARRAY_BIT)"));
        assertTrue(source.contains("glPopClientAttrib()"));
        assertTrue(source.contains("glPushMatrix()"));
        assertTrue(source.contains("glPopMatrix()"));
        assertTrue(source.contains("startDrawingQuads()"));
        assertTrue(source.contains("startDrawing(GL11.GL_LINES)"));
        assertTrue(source.contains("glDepthMask(false)"));
        assertTrue(source.contains("region.minX() - RenderManager.renderPosX"));
    }

    @Test
    public void clientWiringDoesNotLeakIntoCommonProxy() throws Exception {
        String clientProxy = source("club/heiqi/qz_architect/ClientProxy.java");
        String commonProxy = source("club/heiqi/qz_architect/CommonProxy.java");

        assertTrue(clientProxy.contains("new ClientBlueprintCaptureController("));
        assertTrue(clientProxy.contains("captureController.register()"));
        assertTrue(clientProxy.contains("new BlueprintPreviewRenderer(captureController, placementController).register()"));
        assertFalse(commonProxy.contains("net.minecraft.client"));
        assertFalse(commonProxy.contains("ClientBlueprintCaptureController"));
    }

    @Test
    public void integratedCaptureUsesServerStreamAndClientOnlyCaptureIsExplicitFallback() throws Exception {
        String controller = source("club/heiqi/qz_architect/client/ClientBlueprintCaptureController.java");
        String network = source("club/heiqi/qz_architect/network/BlueprintCaptureNetwork.java");
        String server = source("club/heiqi/qz_architect/server/ServerBlueprintCaptureManager.java");

        assertTrue(controller.contains("minecraft.isSingleplayer()"));
        assertTrue(controller.contains("requestServerCapture(world, region, identity, name)"));
        assertTrue(controller.contains("captureLocally(world, region, identity, name)"));
        assertTrue(controller.contains("store.saveBytes(qzbp"));
        assertTrue(network.contains("NetStreamEndpoint"));
        assertTrue(network.contains("runOnMainThread"));
        assertTrue(server.contains("tileEntityAdapter.capture"));
        assertFalse(server.contains("net.minecraft.client"));
    }

    @Test
    public void namingPopupPrecedesSamplingAndBothPathsCarryTheName() throws Exception {
        String controller = source("club/heiqi/qz_architect/client/ClientBlueprintCaptureController.java");
        int confirmPreview = controller.indexOf("private void confirmPreview");
        int captureLocally = controller.indexOf("private void captureLocally");
        int requestServerCapture = controller.indexOf("private void requestServerCapture");
        int dispatch = controller.indexOf("private void dispatchNamedCapture");
        int targetedBlock = controller.indexOf("private MovingObjectPosition targetedBlock");

        assertTrue(confirmPreview >= 0);
        assertTrue(captureLocally > confirmPreview);
        assertTrue(requestServerCapture > captureLocally);
        assertTrue(dispatch > requestServerCapture);
        assertTrue(targetedBlock > dispatch);

        String confirmBody = controller.substring(confirmPreview, captureLocally);
        assertTrue(confirmBody.contains("BlueprintNameScreen"));
        assertTrue(confirmBody.contains("BlueprintNameRules.defaultName"));
        assertTrue(confirmBody.contains("dispatchNamedCapture(world, region, dimension, identity"));
        assertFalse(confirmBody.contains("requestServerCapture(world, region, identity"));
        assertFalse(confirmBody.contains("captureLocally(world, region, identity"));
        assertFalse(confirmBody.contains("stateAdapter.read"));
        assertFalse(confirmBody.contains("store.save"));

        String dispatchBody = controller.substring(dispatch, targetedBlock);
        assertTrue(dispatchBody.contains("requestServerCapture(world, region, identity, name)"));
        assertTrue(dispatchBody.contains("captureLocally(world, region, identity, name)"));
        assertTrue(dispatchBody.contains("previewSession.getPreview()"));

        assertFalse(controller.contains("\"Capture \" + identity.displayTime"));
    }

    private static String source(String relativePath) throws IOException {
        Path path = Paths.get("src", "main", "java").resolve(relativePath);
        return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
    }
}
