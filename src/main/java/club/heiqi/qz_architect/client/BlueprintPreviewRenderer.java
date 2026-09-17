package club.heiqi.qz_architect.client;

import java.util.Objects;

import org.lwjgl.opengl.GL11;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.client.capture.CaptureRegion;
import club.heiqi.qz_architect.client.placement.ClientPlacementSession;
import club.heiqi.qz_architect.client.placement.PlacementGhostPreview;
import club.heiqi.qz_architect.blueprint.placement.PlacementBounds;
import club.heiqi.qz_architect.blueprint.model.Blueprint;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.entity.RenderManager;
import net.minecraft.client.renderer.texture.ITextureObject;
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraftforge.client.event.RenderWorldLastEvent;
import net.minecraftforge.client.event.TextureStitchEvent;
import net.minecraftforge.common.MinecraftForge;

/** 绘制捕获外壳，以及 placement 的 cell-batched ghost 与冲突层。 */
@SideOnly(Side.CLIENT)
public final class BlueprintPreviewRenderer {

    private static final float RED = 0.10F;
    private static final float GREEN = 0.78F;
    private static final float BLUE = 1.00F;
    /**
     * 每 tick 冲突扫描的时间预算（纳秒）。
     *
     * <p>预算是主线程耗时的硬上限，不假定机器快慢：定得过小只会让大蓝图的扫描慢下来，
     * 定得过大则表现为客户端卡顿。2 ms 相当于 50 TPS 下 10% 的 tick 预算，先按此值实机校准。</p>
     */
    private static final long GHOST_SCAN_BUDGET_NANOS = 2_000_000L;
    /**
     * 每帧网格编译的时间预算（纳秒）。
     *
     * <p>编译跑在渲染阶段且含 GL 显示列表构建，比扫描贵；同样先取 2 ms 再按实机帧时校准。</p>
     */
    private static final long GHOST_COMPILE_BUDGET_NANOS = 2_000_000L;

    private final ClientBlueprintCaptureController controller;
    private final ClientBlueprintPlacementController placementController;
    private PlacementGhostPreview ghostPreview;
    private ClientPlacementSession failedGhostSession;
    private Blueprint failedGhostBlueprint;

    public BlueprintPreviewRenderer(
        ClientBlueprintCaptureController controller,
        ClientBlueprintPlacementController placementController) {
        this.controller = Objects.requireNonNull(controller, "controller");
        this.placementController = Objects.requireNonNull(placementController, "placementController");
    }

    public void register() {
        MinecraftForge.EVENT_BUS.register(this);
        FMLCommonHandler.instance().bus().register(this);
    }

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        Minecraft minecraft = Minecraft.getMinecraft();
        PlacementGhostPreview preview = ensureGhostPreview();
        if (preview != null && minecraft != null && minecraft.theWorld != null
            && placementController.hasPreviewFor(minecraft.theWorld)) {
            try {
                preview.scanUntil(minecraft.theWorld, System.nanoTime() + GHOST_SCAN_BUDGET_NANOS);
                // 把只读读数推到控制台：界面每帧读它，不反查渲染器内部状态（避免 UI 依赖渲染生命周期）。
                placementController.publishGhostStats(preview.stats());
            } catch (RuntimeException | LinkageError failure) {
                failGhostPreview(failure);
            }
        }
    }

    @SubscribeEvent
    public void onTextureStitchPre(TextureStitchEvent.Pre event) {
        if (isBlockAtlas(event.map) && ghostPreview != null) {
            ghostPreview.invalidateModels();
        }
    }

    @SubscribeEvent
    public void onTextureStitchPost(TextureStitchEvent.Post event) {
        if (isBlockAtlas(event.map) && ghostPreview != null) {
            ghostPreview.invalidateModels();
        }
    }

    @SubscribeEvent
    public void onRenderWorldLast(RenderWorldLastEvent event) {
        Minecraft minecraft = Minecraft.getMinecraft();
        if (minecraft == null || minecraft.theWorld == null || minecraft.thePlayer == null) {
            return;
        }
        if (controller.hasPreviewFor(minecraft.theWorld)) {
            CaptureRegion region = controller.getPreviewRegion();
            if (region != null) {
                renderShell(region.minX(), region.minY(), region.minZ(), region.maxX(), region.maxY(), region.maxZ());
            }
        } else if (placementController.hasPreviewFor(minecraft.theWorld)) {
            PlacementBounds bounds = placementController.getPreviewBounds();
            if (bounds != null) {
                PlacementGhostPreview preview = ensureGhostPreview();
                if (preview != null) {
                    try {
                        preview.compileUntil(System.nanoTime() + GHOST_COMPILE_BUDGET_NANOS);
                        preview.render(
                            RenderManager.renderPosX,
                            RenderManager.renderPosY,
                            RenderManager.renderPosZ,
                            blockAtlasTexture(minecraft));
                    } catch (RuntimeException | LinkageError failure) {
                        failGhostPreview(failure);
                    }
                }
                renderShell(bounds.minX(), bounds.minY(), bounds.minZ(), bounds.maxX(), bounds.maxY(), bounds.maxZ());
            }
        }
    }

    private PlacementGhostPreview ensureGhostPreview() {
        ClientPlacementSession session = placementController.getSession();
        if (session == null) {
            disposeGhostPreview();
            failedGhostSession = null;
            failedGhostBlueprint = null;
            return null;
        }
        if (failedGhostSession == session && failedGhostBlueprint == session.getBlueprint()) {
            return null;
        }
        if (failedGhostSession == session) {
            failedGhostSession = null;
            failedGhostBlueprint = null;
        }
        if (ghostPreview == null || !ghostPreview.belongsTo(session)) {
            disposeGhostPreview();
            ghostPreview = new PlacementGhostPreview(session);
        }
        return ghostPreview;
    }

    private void failGhostPreview(Throwable failure) {
        failedGhostSession = placementController.getSession();
        failedGhostBlueprint = failedGhostSession == null ? null : failedGhostSession.getBlueprint();
        QzArchitect.LOG.error("Blueprint ghost preview was disabled for the current placement session", failure);
        disposeGhostPreview();
    }

    private void disposeGhostPreview() {
        if (ghostPreview != null) {
            ghostPreview.dispose();
            ghostPreview = null;
        }
    }

    private static boolean isBlockAtlas(TextureMap map) {
        Minecraft minecraft = Minecraft.getMinecraft();
        return minecraft != null && map == minecraft.getTextureMapBlocks();
    }

    private static int blockAtlasTexture(Minecraft minecraft) {
        ITextureObject texture = minecraft.getTextureManager().getTexture(TextureMap.locationBlocksTexture);
        return texture == null ? 0 : texture.getGlTextureId();
    }

    private static void renderShell(int worldMinX, int worldMinY, int worldMinZ, int worldMaxX, int worldMaxY, int worldMaxZ) {
        double minX = (double) worldMinX - RenderManager.renderPosX;
        double minY = (double) worldMinY - RenderManager.renderPosY;
        double minZ = (double) worldMinZ - RenderManager.renderPosZ;
        double maxX = (double) worldMaxX + 1.0D - RenderManager.renderPosX;
        double maxY = (double) worldMaxY + 1.0D - RenderManager.renderPosY;
        double maxZ = (double) worldMaxZ + 1.0D - RenderManager.renderPosZ;

        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        try {
            GL11.glPushClientAttrib(GL11.GL_CLIENT_VERTEX_ARRAY_BIT);
            try {
                GL11.glMatrixMode(GL11.GL_MODELVIEW);
                GL11.glPushMatrix();
                try {
                    GL11.glDisable(GL11.GL_TEXTURE_2D);
                    GL11.glDisable(GL11.GL_LIGHTING);
                    GL11.glDisable(GL11.GL_CULL_FACE);
                    GL11.glDisable(GL11.GL_ALPHA_TEST);
                    GL11.glDisable(GL11.GL_DEPTH_TEST);
                    GL11.glDisable(GL11.GL_FOG);
                    GL11.glEnable(GL11.GL_BLEND);
                    GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
                    GL11.glDepthMask(false);
                    GL11.glLineWidth(2.0F);

                    drawFaces(minX, minY, minZ, maxX, maxY, maxZ);
                    drawEdges(minX, minY, minZ, maxX, maxY, maxZ);
                } finally {
                    GL11.glPopMatrix();
                }
            } finally {
                GL11.glPopClientAttrib();
            }
        } finally {
            GL11.glPopAttrib();
        }
    }

    private static void drawFaces(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        GL11.glColor4f(RED, GREEN, BLUE, 0.10F);
        GL11.glBegin(GL11.GL_QUADS);

        addQuad(minX, minY, minZ, maxX, minY, minZ, maxX, minY, maxZ, minX, minY, maxZ);
        addQuad(minX, maxY, minZ, minX, maxY, maxZ, maxX, maxY, maxZ, maxX, maxY, minZ);
        addQuad(minX, minY, minZ, minX, maxY, minZ, maxX, maxY, minZ, maxX, minY, minZ);
        addQuad(minX, minY, maxZ, maxX, minY, maxZ, maxX, maxY, maxZ, minX, maxY, maxZ);
        addQuad(minX, minY, minZ, minX, minY, maxZ, minX, maxY, maxZ, minX, maxY, minZ);
        addQuad(maxX, minY, minZ, maxX, maxY, minZ, maxX, maxY, maxZ, maxX, minY, maxZ);

        GL11.glEnd();
    }

    private static void drawEdges(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        GL11.glColor4f(RED, GREEN, BLUE, 0.90F);
        GL11.glBegin(GL11.GL_LINES);

        addLine(minX, minY, minZ, maxX, minY, minZ);
        addLine(maxX, minY, minZ, maxX, minY, maxZ);
        addLine(maxX, minY, maxZ, minX, minY, maxZ);
        addLine(minX, minY, maxZ, minX, minY, minZ);
        addLine(minX, maxY, minZ, maxX, maxY, minZ);
        addLine(maxX, maxY, minZ, maxX, maxY, maxZ);
        addLine(maxX, maxY, maxZ, minX, maxY, maxZ);
        addLine(minX, maxY, maxZ, minX, maxY, minZ);
        addLine(minX, minY, minZ, minX, maxY, minZ);
        addLine(maxX, minY, minZ, maxX, maxY, minZ);
        addLine(maxX, minY, maxZ, maxX, maxY, maxZ);
        addLine(minX, minY, maxZ, minX, maxY, maxZ);

        GL11.glEnd();
    }

    private static void addQuad(
        double x1,
        double y1,
        double z1,
        double x2,
        double y2,
        double z2,
        double x3,
        double y3,
        double z3,
        double x4,
        double y4,
        double z4) {
        GL11.glVertex3d(x1, y1, z1);
        GL11.glVertex3d(x2, y2, z2);
        GL11.glVertex3d(x3, y3, z3);
        GL11.glVertex3d(x4, y4, z4);
    }

    private static void addLine(
        double x1,
        double y1,
        double z1,
        double x2,
        double y2,
        double z2) {
        GL11.glVertex3d(x1, y1, z1);
        GL11.glVertex3d(x2, y2, z2);
    }
}
