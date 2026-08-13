package club.heiqi.qz_architect.client;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashSet;
import java.util.Set;

import org.junit.Test;

public class ClientPlacementWiringStructureTest {

    @Test
    public void screensUseOnlyPublicSceneBridgeControlsAndTransparentBackground() throws Exception {
        String browser = source("club/heiqi/qz_architect/client/screen/BlueprintBrowserScreen.java");
        String placement = source("club/heiqi/qz_architect/client/screen/BlueprintPlacementScreen.java");

        assertTrue(browser.contains("extends McScreenBridge"));
        assertTrue(browser.contains("extends AbstractSceneHostWidget"));
        assertTrue(browser.contains("new LwjglInputSource(new LwjglStateReader())"));
        assertTrue(browser.contains("SceneScrollContainer.attach"));
        assertTrue(browser.contains("public void drawDefaultBackground() {}"));
        assertTrue(placement.contains("extends McScreenBridge"));
        assertTrue(placement.contains("extends AbstractSceneHostWidget"));
        assertTrue(placement.contains("SceneToggle.create"));
        assertTrue(placement.contains("editableSignal"));
        assertTrue(placement.contains("session.isSubmitting()"));
        assertTrue(placement.contains("public void drawDefaultBackground() {}"));
        assertFalse(browser.contains("uilib.internal"));
        assertFalse(placement.contains("uilib.internal"));
    }

    @Test
    public void clientOnlySendsOneFinalRequestFromSubmit() throws Exception {
        String controller = source("club/heiqi/qz_architect/client/ClientBlueprintPlacementController.java");
        int move = controller.indexOf("public void movePlayerSpace(");
        int submit = controller.indexOf("public void submitPlacement()");
        int cancel = controller.indexOf("public void cancelPlacement()");

        assertTrue(move >= 0 && submit > move && cancel > submit);
        assertFalse(controller.substring(move, submit).contains("sendRequest"));
        assertEquals(1, occurrences(controller, "BlueprintPlacementNetwork.sendRequest("));
        assertTrue(controller.substring(submit, cancel).contains("session.getDimension()"));
        assertTrue(controller.substring(submit, cancel).contains("session.isForce()"));
        assertTrue(controller.substring(submit, cancel).contains("session.getQzbp()"));
        assertTrue(controller.substring(move, submit).contains("minecraft.thePlayer.rotationYaw"));
    }

    @Test
    public void networkCopiesTheFrameThenDispatchesOnTheSideMainThread() throws Exception {
        String network = source("club/heiqi/qz_architect/network/BlueprintPlacementNetwork.java");
        int copy = network.indexOf("message.getBody().getBytes()");
        int enqueue = network.indexOf("context.runOnMainThread");
        int dispatch = network.indexOf("dispatchOnMainThread(frame, side, sender)");

        assertTrue(copy >= 0 && enqueue > copy && dispatch > enqueue);
        assertTrue(network.contains("side == NetSide.SERVER"));
        assertTrue(network.contains("sender instanceof EntityPlayerMP"));
        assertTrue(network.contains("side == NetSide.CLIENT"));
    }

    @Test
    public void serverJobKeepsPreflightBeforeWritesAndRollbackBeforeFailureResult() throws Exception {
        String server = source("club/heiqi/qz_architect/server/ServerBlueprintPlacementManager.java");

        assertTrue(server.contains("PREFLIGHT"));
        assertTrue(server.contains("SNAPSHOT"));
        assertTrue(server.contains("APPLY"));
        assertTrue(server.contains("FINALIZE"));
        assertTrue(server.contains("VERIFY"));
        assertTrue(server.contains("ROLLBACK_FINALIZE"));
        assertTrue(server.contains("ROLLBACK_VERIFY"));
        int preflight = server.indexOf("private void preflight");
        int snapshot = server.indexOf("private void snapshot");
        int apply = server.indexOf("private void apply");
        int finalizeStates = server.indexOf("private void finalizeStates");
        int verify = server.indexOf("private void verify");
        assertTrue(preflight < snapshot && snapshot < apply && apply < finalizeStates && finalizeStates < verify);
        assertTrue(server.indexOf("OriginalBlockState.capture(world")
            < server.indexOf("world.setBlock(x, y, z, desired.getBlock(), desired.getMetadata(), 0)"));
        assertTrue(server.contains("originalIndex = originals.size() - 1"));
        assertTrue(server.contains("if (!writesStarted)"));
        assertTrue(server.contains("state.getBlock().hasTileEntity(state.getMetadata())"));
        assertTrue(server.contains("!request.isForce() && targetState.isEmpty()"));
        assertTrue(server.contains("return world.isAirBlock(x, y, z)"));
        assertTrue(server.contains("world.setBlock(x, y, z, desired.getBlock(), desired.getMetadata(), 0)"));
        assertTrue(server.contains("world.setBlockMetadataWithNotify(x, y, z, desired.getMetadata(), 0)"));
        assertTrue(server.contains("TileEntity.createAndLoadEntity"));
        assertTrue(server.contains("rollbackFailed ? Status.ROLLBACK_FAILED : failureStatus"));
        assertTrue(server.contains("server.isSinglePlayer()"));
        assertFalse(server.contains("player.capabilities.isCreativeMode"));
        assertTrue(server.contains("PlacementModeAdapterFactory.forPlayer"));
        assertTrue(server.contains("Status.NOT_ENOUGH_ITEMS"));
        assertTrue(server.contains("Status.ADVENTURE_DENIED"));
        assertTrue(server.contains("Status.BLUEPRINT_TOO_LARGE"));
        assertTrue(server.contains("Status.MALFORMED_BLUEPRINT"));
        assertTrue(server.contains("ServerPlacementConfig.exceedsMaxQzbpBytes"));
        assertTrue(server.contains("ServerPlacementConfig.decodePolicy()"));
        assertTrue(server.contains("PlacementBlueprints.decode(qzbp, ServerPlacementConfig.decodePolicy())"));
        assertTrue(server.contains("catch (StackOverflowError"));
        int sizeGate = server.indexOf("ServerPlacementConfig.exceedsMaxQzbpBytes");
        int decodeCall = server.indexOf("PlacementBlueprints.decode(qzbp");
        assertTrue("the byte hard limit must run before any decode", sizeGate >= 0 && sizeGate < decodeCall);
        int preflightInventory = server.indexOf("modeAdapter.preflightInventory(player, requiredItems)");
        int snapshotStart = server.indexOf("stage = Stage.SNAPSHOT");
        assertTrue(preflightInventory >= 0 && preflightInventory < snapshotStart);
        int consumeCall = server.indexOf("modeAdapter.consume(player, requiredItems)");
        int successComplete = server.indexOf("complete(Status.SUCCESS)");
        assertTrue(consumeCall >= 0 && consumeCall < successComplete);
        int restoreTileEntity = server.indexOf("modeAdapter.restoreTileEntityData(");
        int applyTileEntityCall = server.indexOf("applyTileEntity(x, y, z, desiredTileEntity)");
        assertTrue("FINALIZE must gate the NBT write behind the mode adapter",
            restoreTileEntity >= 0 && applyTileEntityCall > restoreTileEntity);
        assertFalse(server.contains("net.minecraft.client"));
    }

    @Test
    public void commonSideDoesNotImportClientOrGlAndLanguageKeysStayPaired() throws Exception {
        String common = source("club/heiqi/qz_architect/CommonProxy.java");
        String network = source("club/heiqi/qz_architect/network/BlueprintPlacementNetwork.java");
        String controller = source("club/heiqi/qz_architect/client/ClientBlueprintPlacementController.java");

        assertFalse(common.contains("net.minecraft.client"));
        assertFalse(common.contains("org.lwjgl"));
        assertFalse(network.contains("net.minecraft.client"));
        assertFalse(network.contains("org.lwjgl"));
        assertTrue(common.contains("ServerPlacementConfig.reload()"));

        Set<String> english = languageKeys("en_US.lang");
        Set<String> chinese = languageKeys("zh_CN.lang");
        assertEquals(english, chinese);
        assertTrue(english.contains("key.qz_architect.placement.open"));
        assertTrue(english.contains("qz_architect.placement.result.rollback_failed"));
        assertTrue(english.contains("qz_architect.placement.result.not_enough_items"));
        assertTrue(english.contains("qz_architect.placement.result.adventure_denied"));
        assertTrue(english.contains("qz_architect.placement.result.blueprint_too_large"));
        assertTrue(english.contains("qz_architect.placement.result.malformed_blueprint"));
        assertTrue(controller.contains("\"qz_architect.placement.result.blueprint_too_large\""));
        assertTrue(controller.contains("\"qz_architect.placement.result.malformed_blueprint\""));
    }

    @Test
    public void ghostMeshIsMcFreeAndRenderingUsesDirectGlAdapters() throws Exception {
        String mesh = source("club/heiqi/qz_architect/blueprint/ghost/GhostMesh.java");
        String compiler = source("club/heiqi/qz_architect/blueprint/ghost/CellGhostMeshCompiler.java");
        String renderer = source("club/heiqi/qz_architect/client/BlueprintPreviewRenderer.java");
        String backend = source("club/heiqi/qz_architect/client/render/DirectGlGhostBackend.java");
        String preview = source("club/heiqi/qz_architect/client/placement/PlacementGhostPreview.java");
        String adapter = source(
            "club/heiqi/qz_architect/integration/minecraft/client/MinecraftGhostModelResolver.java");
        String mechanical = source(
            "club/heiqi/qz_architect/integration/minecraft/client/VanillaMechanicalGhostModels.java");
        String shaped = source(
            "club/heiqi/qz_architect/integration/minecraft/client/VanillaShapedGhostModels.java");
        String connected = source(
            "club/heiqi/qz_architect/integration/minecraft/client/VanillaConnectedGhostModels.java");

        assertFalse(mesh.contains("net.minecraft"));
        assertFalse(mesh.contains("org.lwjgl"));
        assertFalse(compiler.contains("net.minecraft"));
        assertFalse(compiler.contains("org.lwjgl"));
        assertFalse(renderer.contains("Tessellator"));
        assertFalse(backend.contains("RenderBlocks"));
        assertFalse(backend.contains("GLAllocation"));
        assertFalse(backend.contains("renderer.culling.Frustrum"));
        assertTrue(backend.contains("GL11.glGenLists(1)"));
        assertTrue(backend.contains("GL11.glDeleteLists"));
        assertTrue(renderer.contains("TextureStitchEvent.Pre"));
        assertTrue(renderer.contains("TextureStitchEvent.Post"));
        assertTrue(adapter.contains("if (renderType == 0)"));
        assertTrue(adapter.contains("else if (renderType == 1)"));
        assertTrue(adapter.contains("else if (renderType == 2)"));
        assertTrue(adapter.contains("else if (renderType == 8)"));
        assertTrue(adapter.contains("renderType == 9 && block instanceof BlockRailBase"));
        assertTrue(adapter.contains("renderType == 7"));
        assertTrue(adapter.contains("renderType == 10 && block instanceof BlockStairs"));
        assertTrue(adapter.contains("renderType == 11 && block instanceof BlockFence"));
        assertTrue(adapter.contains("renderType == 12 && block instanceof BlockLever"));
        assertTrue(adapter.contains("renderType == 14 && block instanceof BlockBed"));
        assertTrue(adapter.contains("renderType == 16 && block instanceof BlockPistonBase"));
        assertTrue(adapter.contains("renderType == 18 && block instanceof BlockPane"));
        assertTrue(adapter.contains("renderType == 32 && block instanceof BlockWall"));
        assertTrue(adapter.contains("renderType == 40 && block instanceof BlockDoublePlant"));
        assertTrue(adapter.contains("renderType == 41 && block instanceof BlockPane"));
        assertTrue(adapter.contains("BlockDoublePlant.func_149887_c"));
        assertTrue(adapter.contains("plant.func_149888_a"));
        assertTrue(adapter.contains("appendSunflower"));
        assertTrue(adapter.contains("block.setBlockBoundsBasedOnState"));
        assertTrue(adapter.contains("block.getIcon(access"));
        assertTrue(adapter.contains("block.colorMultiplier(access"));
        assertTrue(adapter.contains("BlockGrass.getIconSideOverlay()"));
        assertTrue(adapter.contains("\"grass_side\".equals"));
        assertTrue(adapter.contains("appendCrossedSquares"));
        assertTrue(adapter.contains("appendTorchAtAngle"));
        assertFalse(adapter.contains("if (metadata != 5) return false;"));
        assertTrue(adapter.contains("getBasicRailMetadata(access"));
        assertTrue(adapter.contains("getBlockTextureFromSide(0)"));
        assertFalse(adapter.contains("import net.minecraft.client.renderer.RenderBlocks"));
        assertFalse(adapter.contains("import net.minecraft.client.renderer.Tessellator"));
        assertFalse(mechanical.contains("import net.minecraft.client.renderer.RenderBlocks"));
        assertFalse(mechanical.contains("import net.minecraft.client.renderer.Tessellator"));
        assertFalse(shaped.contains("import net.minecraft.client.renderer.RenderBlocks"));
        assertFalse(shaped.contains("import net.minecraft.client.renderer.Tessellator"));
        assertFalse(connected.contains("import net.minecraft.client.renderer.RenderBlocks"));
        assertFalse(connected.contains("import net.minecraft.client.renderer.Tessellator"));
        assertFalse(mechanical.contains("org.lwjgl"));
        assertFalse(shaped.contains("org.lwjgl"));
        assertFalse(connected.contains("org.lwjgl"));
        assertTrue(adapter.contains("maxX <= 1.0D"));
        assertTrue(backend.contains("GL11.glFrontFace(GL11.GL_CCW)"));
        assertTrue(backend.contains("GL11.glCullFace(GL11.GL_BACK)"));
        assertTrue(backend.contains("GL11.glDisable(GL11.GL_CULL_FACE)"));
        assertTrue(backend.contains("GL11.glPolygonMode(GL11.GL_FRONT_AND_BACK, GL11.GL_LINE)"));
        assertTrue(backend.contains("MODEL_MARGIN_XZ"));
        assertTrue(backend.contains("MODEL_MARGIN_DOWN"));
        assertTrue(backend.contains("MODEL_MARGIN_UP"));
        assertTrue(backend.contains("y + CubicCell.EDGE + MODEL_MARGIN_UP"));
        assertTrue(preview.contains("initializeUnknown()"));
        assertTrue(preview.contains("Queue<Integer> conflictQueue"));
        assertTrue(preview.contains("compileQueuedConflict()"));
        assertTrue(preview.contains("Ghost conflict scan marked cell"));
    }

    private static int occurrences(String value, String needle) {
        int count = 0;
        int offset = 0;
        while ((offset = value.indexOf(needle, offset)) >= 0) {
            count++;
            offset += needle.length();
        }
        return count;
    }

    private static Set<String> languageKeys(String fileName) throws IOException {
        Path path = Paths.get("src", "main", "resources", "assets", "qz_architect", "lang", fileName);
        Set<String> keys = new HashSet<String>();
        for (String line : Files.readAllLines(path, StandardCharsets.UTF_8)) {
            int separator = line.indexOf('=');
            if (separator > 0) {
                keys.add(line.substring(0, separator));
            }
        }
        return keys;
    }

    private static String source(String relativePath) throws IOException {
        Path path = Paths.get("src", "main", "java").resolve(relativePath);
        return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
    }
}
