package club.heiqi.qz_architect.client;

import java.util.List;
import java.util.Objects;

import org.lwjgl.opengl.GL11;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.client.capture.CaptureRegion;
import club.heiqi.qz_architect.client.config.QzArchitectClientConfig;
import club.heiqi.qz_architect.blueprint.model.StateValue;
import club.heiqi.qz_architect.client.placement.ClientPlacementSession;
import club.heiqi.qz_architect.client.placement.PlacementGhostPreview;
import club.heiqi.qz_architect.client.placement.ProjectionObservationClient;
import club.heiqi.qz_architect.client.placement.ProjectionTargetView;
import club.heiqi.qz_architect.blueprint.ghost.TargetRenderState;
import club.heiqi.qz_architect.client.render.GhostRenderContext;
import club.heiqi.qz_architect.client.render.PlacementGhostShader;
import club.heiqi.qz_architect.client.render.PlacementBoundsRenderer;
import club.heiqi.qz_architect.client.render.PlacementScanContext;
import club.heiqi.qz_architect.client.placement.ProjectionVisibility;
import club.heiqi.qz_architect.blueprint.placement.RegionBounds;
import club.heiqi.qz_architect.blueprint.placement.LayerOrder;
import club.heiqi.qz_architect.blueprint.transform.OrthogonalTransform;
import club.heiqi.qz_architect.blueprint.model.Blueprint;
import club.heiqi.qz_architect.blueprint.projection.ProjectionState;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProjectionBox;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.ProjectionReadout;
import club.heiqi.qz_architect.network.BlueprintPlacementProtocol.View;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.entity.RenderManager;
import net.minecraft.client.renderer.texture.ITextureObject;
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraftforge.client.event.RenderWorldLastEvent;
import net.minecraftforge.client.event.TextureStitchEvent;
import net.minecraftforge.common.MinecraftForge;

/** 绘制捕获外壳，以及 placement 的 cell-batched ghost 与冲突层。 */
@SideOnly(Side.CLIENT)
public final class BlueprintPreviewRenderer {

    /**
     * 已放置投影的框色，按投影状态取。
     *
     * <p>刻意<b>避开</b>本地会话外壳那支青蓝（{@link #RED} / {@link #GREEN} / {@link #BLUE}）：
     * 一个是"我要放的"，一个是"已经放下的"，同色会让人分不清哪份还没交付。</p>
     */
    private static final float[] BOX_MARKED = { 1.00F, 0.85F, 0.35F };
    private static final float[] BOX_BUILDING = { 1.00F, 0.55F, 0.15F };
    private static final float[] BOX_COMPLETE = { 0.45F, 0.95F, 0.45F };
    private static final float[] BOX_CLOSING = { 1.00F, 0.30F, 0.25F };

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
    /** 逐格 marker 以轮转方式绘制，避免投影体积直接变成每帧全量扫描。 */
    private static final int PROJECTION_MARKERS_PER_FRAME = 256;
    private int projectionMarkerViewCursor;
    private PlacementGhostPreview renderedModels;
    private long authoritativeViewRevision = Long.MIN_VALUE;

    private final ClientBlueprintCaptureController controller;
    private final ClientBlueprintPlacementController placementController;
    private PlacementGhostPreview ghostPreview;
    private ClientPlacementSession failedGhostSession;
    private Blueprint failedGhostBlueprint;
    private PlacementGhostShader ghostShader;
    private WorldClient ghostShaderWorld;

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

    public void unregister() {
        MinecraftForge.EVENT_BUS.unregister(this);
        FMLCommonHandler.instance().bus().unregister(this);
    }

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        Minecraft minecraft = Minecraft.getMinecraft();
        placementController.getProjectionObservationClient().drain(64);
        if (minecraft == null || minecraft.theWorld == null
            || !placementController.hasPreviewFor(minecraft.theWorld)) {
            scanSession = null;
            scanBounds = null;
            scanTransform = null;
            scanLayerOrder = null;
            scanContext = null;
            scanElapsedNanos = 0L;
            scanLastNanos = 0L;
        } else if (minecraft.isGamePaused() || controller.hasPreviewFor(minecraft.theWorld)) {
            scanLastNanos = 0L;
        }
        PlacementGhostPreview preview = ensureGhostPreview();
        syncAuthoritativeTargetView(preview);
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
        if (isBlockAtlas(event.map)) {
            if (ghostPreview != null) ghostPreview.invalidateModels();
            disposeGhostShader();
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
        renderedModels = null;
        Minecraft minecraft = Minecraft.getMinecraft();
        if (minecraft == null || minecraft.theWorld == null || minecraft.thePlayer == null) {
            return;
        }
        if (!placementController.hasPreviewFor(minecraft.theWorld)) {
            disposeGhostShader();
            ghostShaderWorld = null;
        }
        if (controller.hasPreviewFor(minecraft.theWorld)) {
            CaptureRegion region = controller.getPreviewRegion();
            if (region != null) {
                renderShell(region.minX(), region.minY(), region.minZ(), region.maxX(), region.maxY(), region.maxZ());
            }
        } else if (placementController.hasPreviewFor(minecraft.theWorld)) {
            RegionBounds bounds = placementController.getPreviewBounds();
            if (bounds != null) {
                ClientPlacementSession session = placementController.getSession();
                updatePlacementScan(bounds, session);
                try {
                    PlacementGhostPreview preview = ensureGhostPreview();
                    syncAuthoritativeTargetView(preview);
                    if (preview != null) {
                        try {
                            preview.compileUntil(System.nanoTime() + GHOST_COMPILE_BUDGET_NANOS);
                            renderGhostPreview(preview, minecraft, bounds, session);
                        } catch (RuntimeException | LinkageError failure) {
                            failGhostPreview(failure);
                        }
                    }
                } finally {
                    // 使用 ghost 写入的深度遮挡背边；模型或 shader 失败也仍可定位范围。
                    PlacementBoundsRenderer.render(bounds,
                        RenderManager.renderPosX, RenderManager.renderPosY, RenderManager.renderPosZ,
                        RED, GREEN, BLUE, (float) QzArchitectClientConfig.blueprintOutlineWidth());
                }
            }
        }
        // 已放置投影的框与"当前会话"无关：提交成功后会话就结束了，而投影留在世界里。
        // 不画的话，玩家唯一的成功凭据就是聊天栏那一句回执。
        renderProjectionBoxes(minecraft);
        renderProjectionMarkers(minecraft);
    }

    /**
     * 世界里的投影框：指明"这里有一份蓝图"，以及它处在哪一档状态。
     *
     * <p><b>可见性判据</b>：投影 AABB 与玩家可视范围（半径 ＝ 客户端可视区块距离 × 16）相交才画。
     * 取舍放在客户端，因为"画不画"是渲染决定；服务端只负责说清楚"这里有一份投影、它占哪几格"
     * （见 {@link ProjectionBox}）。</p>
     *
     * <p>只描边不铺面：它是标记，不是预览内容。铺面会让多份投影叠在一起时糊成一片。</p>
     */
    private void renderProjectionBoxes(Minecraft minecraft) {
        View view = placementController.getProjectionView();
        if (view == null) {
            return;
        }
        int dimension = minecraft.theWorld.provider.dimensionId;
        double playerX = minecraft.thePlayer.posX;
        double playerY = minecraft.thePlayer.posY;
        double playerZ = minecraft.thePlayer.posZ;
        double reach = ProjectionVisibility.reachOf(minecraft.gameSettings.renderDistanceChunks);
        for (ProjectionReadout readout : view.getProjections()) {
            ProjectionBox box = readout.getBox();
            if (box == null || readout.getDimension() != dimension
                || !ProjectionVisibility.withinReach(box, playerX, playerY, playerZ, reach)) {
                continue;
            }
            float[] color = boxColor(readout.getState());
            renderBox(
                box.getMinX(), box.getMinY(), box.getMinZ(), box.getMaxX(), box.getMaxY(), box.getMaxZ(),
                color[0], color[1], color[2], false, 2.0F);
        }
    }

    /**
     * 逐格动态全息只消费 ProjectionTargetView 的状态位；摘要没有 delta 时全是 pending marker。
     * 每帧有界轮转，SATISFIED/IGNORED 从 renderable 位集消失。
     */
    private int nextProjectionMarkerCell(ProjectionTargetView targetView, int workLimit) {
        return targetView.nextMarkerCell(index -> renderedModels != null
            && renderedModels.getAuthoritativeTargetView() == targetView
            && renderedModels.hasCompiledModelAt(targetView.worldX(index), targetView.worldY(index), targetView.worldZ(index)),
            workLimit);
    }

    private void renderProjectionMarkers(Minecraft minecraft) {
        ProjectionObservationClient observationClient = placementController.getProjectionObservationClient();
        List<ProjectionTargetView> views = observationClient.visibleViews();
        if (views.isEmpty()) {
            projectionMarkerViewCursor = 0;
            return;
        }
        int remaining = PROJECTION_MARKERS_PER_FRAME;
        int dimension = minecraft.theWorld.provider.dimensionId;
        double reach = ProjectionVisibility.reachOf(minecraft.gameSettings.renderDistanceChunks);
        int start = Math.floorMod(projectionMarkerViewCursor, views.size());
        int cursor = start;
        int stalledViews = 0;
        while (remaining > 0 && stalledViews < views.size()) {
            ProjectionTargetView targetView = views.get(cursor);
            ProjectionReadout readout = targetView.getReadout();
            ProjectionBox box = readout == null ? null : readout.getBox();
            boolean visible = box != null && readout.getDimension() == dimension
                && ProjectionVisibility.withinReach(box, minecraft.thePlayer.posX, minecraft.thePlayer.posY,
                    minecraft.thePlayer.posZ, reach);
            int index = visible ? nextProjectionMarkerCell(targetView, remaining) : -1;
            if (visible) { remaining -= targetView.getLastMarkerProbeCount(); }
            if (index < 0) {
                stalledViews++;
            } else {
                stalledViews = 0;
                TargetRenderState state = targetView.stateAt(index);
                float[] color = PlacementScanContext.tintOf(state);
                int x = targetView.worldX(index);
                int y = targetView.worldY(index);
                int z = targetView.worldZ(index);
                renderBox(x, y, z, x + 1, y + 1, z + 1,
                    color[0], color[1], color[2], false, 1.0F);
            }
            cursor = (cursor + 1) % views.size();
        }
        projectionMarkerViewCursor = (start + 1) % views.size();
    }

    private static float[] boxColor(ProjectionState state) {
        switch (state) {
            case BUILDING:
                return BOX_BUILDING;
            case COMPLETE:
                return BOX_COMPLETE;
            case CLOSING:
                return BOX_CLOSING;
            default:
                return BOX_MARKED;
        }
    }

    /** 将当前临时 blueprint mesh 绑定到控制台选中的授权投影；其它投影继续走 marker。 */
    private void syncAuthoritativeTargetView(PlacementGhostPreview preview) {
        if (preview == null) {
            authoritativeViewRevision = Long.MIN_VALUE;
            return;
        }
        ClientPlacementSession session = placementController.getSession();
        ProjectionObservationClient observationClient = placementController.getProjectionObservationClient();
        ProjectionTargetView targetView = observationClient.view(observationClient.selectedProjectionId());
        if (session == null || targetView == null || !session.acceptsProjectionTarget(targetView)) {
            preview.setAuthoritativeTargetView(null);
            authoritativeViewRevision = Long.MIN_VALUE;
            return;
        }
        if (preview.getAuthoritativeTargetView() != targetView) {
            preview.setAuthoritativeTargetView(targetView);
            authoritativeViewRevision = targetView.getRevision();
        } else if (authoritativeViewRevision != targetView.getRevision()) {
            preview.invalidateModels();
            authoritativeViewRevision = targetView.getRevision();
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

    private void renderGhostPreview(
        PlacementGhostPreview preview,
        Minecraft minecraft,
        RegionBounds bounds,
        ClientPlacementSession session) {
        int atlasTexture = blockAtlasTexture(minecraft);
        GhostRenderContext context = ghostRenderContext(minecraft, bounds, session, preview);
        try {
            preview.render(
                RenderManager.renderPosX,
                RenderManager.renderPosY,
                RenderManager.renderPosZ,
                atlasTexture,
                context);
        } catch (RuntimeException | LinkageError shaderFailure) {
            PlacementGhostShader shader = context.shader();
            if (shader == null) {
                throw shaderFailure;
            }
            shader.disable(shaderFailure);
            QzArchitect.LOG.warn("Blueprint ghost shader failed at runtime; retrying with fixed-function rendering", shaderFailure);
            try {
                // 后端恢复 program 自身也可能失败；先解绑，避免重试结束时重新绑定失败 program。
                shader.unbind();
                preview.render(
                    RenderManager.renderPosX,
                    RenderManager.renderPosY,
                    RenderManager.renderPosZ,
                    atlasTexture,
                    GhostRenderContext.fixedFunction());
            } catch (RuntimeException | LinkageError fallbackFailure) {
                fallbackFailure.addSuppressed(shaderFailure);
                throw fallbackFailure;
            } finally {
                try {
                    shader.dispose();
                } catch (RuntimeException | LinkageError disposeFailure) {
                    QzArchitect.LOG.warn("Unable to release the failed blueprint ghost shader", disposeFailure);
                }
            }
        }
        if (atlasTexture > 0 && QzArchitectClientConfig.blueprintHologramOpacity() > 0.0F) { renderedModels = preview; }
    }

    private void failGhostPreview(Throwable failure) {
        renderedModels = null;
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

    private GhostRenderContext ghostRenderContext(
        Minecraft minecraft, RegionBounds bounds, ClientPlacementSession session, PlacementGhostPreview preview) {
        if (session == null) return GhostRenderContext.fixedFunction();
        if (ghostShaderWorld != minecraft.theWorld) {
            disposeGhostShader();
            ghostShaderWorld = minecraft.theWorld;
        }
        if (ghostShader == null) {
            ghostShader = PlacementGhostShader.compile(minecraft.getResourceManager());
        }
        if (!ghostShader.isUsable() || scanContext == null) return GhostRenderContext.fixedFunction();
        StateValue.Direction direction = scanContext.axisDirection();
        float axisX = direction == StateValue.Direction.EAST ? 1.0F
            : direction == StateValue.Direction.WEST ? -1.0F : 0.0F;
        float axisY = direction == StateValue.Direction.UP ? 1.0F
            : direction == StateValue.Direction.DOWN ? -1.0F : 0.0F;
        float axisZ = direction == StateValue.Direction.SOUTH ? 1.0F
            : direction == StateValue.Direction.NORTH ? -1.0F : 0.0F;
        double scanCoordinate = scanContext.scanCoordinate(scanPhase);
        float scanX = axisX == 0.0F ? 0.0F : (float) (scanCoordinate - RenderManager.renderPosX);
        float scanY = axisY == 0.0F ? 0.0F : (float) (scanCoordinate - RenderManager.renderPosY);
        float scanZ = axisZ == 0.0F ? 0.0F : (float) (scanCoordinate - RenderManager.renderPosZ);
        GhostRenderContext context = GhostRenderContext.shader(ghostShader, scanX, scanY, scanZ,
            axisX, axisY, axisZ, 0.75F, 0.85F, RED, GREEN, BLUE);
        return preview != null && preview.getAuthoritativeTargetView() != null
            ? context.withTargetState(TargetRenderState.MISSING) : context;
    }

    private void disposeGhostShader() {
        if (ghostShader != null) {
            ghostShader.dispose();
            ghostShader = null;
        }
    }

    private ClientPlacementSession scanSession;
    private RegionBounds scanBounds;
    private OrthogonalTransform scanTransform;
    private LayerOrder scanLayerOrder;
    private PlacementScanContext scanContext;
    private long scanLastNanos;
    private long scanElapsedNanos;
    private double scanPhase;
    private static final long SCAN_PERIOD_NANOS = 2_400_000_000L;

    /** 扫描时钟仅驱动模型着色，与范围框的几何和绘制完全分离。 */
    private void updatePlacementScan(RegionBounds bounds, ClientPlacementSession session) {
        if (session == null) return;
        long now = System.nanoTime();
        OrthogonalTransform transform = session.getTransform();
        LayerOrder layerOrder = session.getLayerOrder();
        if (scanSession != session || !bounds.equals(scanBounds) || !transform.equals(scanTransform)
            || !layerOrder.equals(scanLayerOrder)) {
            scanSession = session;
            scanBounds = bounds;
            scanTransform = transform;
            scanLayerOrder = layerOrder;
            scanContext = PlacementScanContext.from(session);
            scanElapsedNanos = 0L;
            scanLastNanos = 0L;
        }
        // 只累计连续可见帧；暂停、退出和停止绘制后不补播消失期间的时间。
        long delta = now - scanLastNanos;
        if (scanLastNanos != 0L && delta >= 0L && delta < 250_000_000L
            && !Minecraft.getMinecraft().isGamePaused()) {
            scanElapsedNanos = (scanElapsedNanos + delta) % SCAN_PERIOD_NANOS;
        }
        scanLastNanos = now;
        scanPhase = scanContext.normalizedPosition(scanElapsedNanos, SCAN_PERIOD_NANOS);
    }

    /** 采集选区的外壳：默认色，铺面 + 描边。 */
    private static void renderShell(int worldMinX, int worldMinY, int worldMinZ, int worldMaxX, int worldMaxY, int worldMaxZ) {
        renderBox(worldMinX, worldMinY, worldMinZ, worldMaxX, worldMaxY, worldMaxZ, RED, GREEN, BLUE, true, 2.0F);
    }

    /**
     * 画一个世界坐标下的盒子。
     *
     * @param fill 是否铺半透明面。已放置的投影只描边——它是标记而不是预览内容，铺面会让多份投影叠在一起时糊成一片
     */
    private static void renderBox(
        int worldMinX,
        int worldMinY,
        int worldMinZ,
        int worldMaxX,
        int worldMaxY,
        int worldMaxZ,
        float red,
        float green,
        float blue,
        boolean fill,
        float lineWidth) {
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
                    GL11.glEnable(GL11.GL_DEPTH_TEST);
                    GL11.glDisable(GL11.GL_FOG);
                    GL11.glEnable(GL11.GL_BLEND);
                    GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
                    GL11.glDepthMask(false);
                    GL11.glLineWidth(lineWidth);

                    if (fill) {
                        drawFaces(minX, minY, minZ, maxX, maxY, maxZ, red, green, blue);
                    }
                    drawEdges(minX, minY, minZ, maxX, maxY, maxZ, red, green, blue);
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

    private static void drawFaces(
        double minX,
        double minY,
        double minZ,
        double maxX,
        double maxY,
        double maxZ,
        float red,
        float green,
        float blue) {
        GL11.glColor4f(red, green, blue, 0.10F);
        GL11.glBegin(GL11.GL_QUADS);

        addQuad(minX, minY, minZ, maxX, minY, minZ, maxX, minY, maxZ, minX, minY, maxZ);
        addQuad(minX, maxY, minZ, minX, maxY, maxZ, maxX, maxY, maxZ, maxX, maxY, minZ);
        addQuad(minX, minY, minZ, minX, maxY, minZ, maxX, maxY, minZ, maxX, minY, minZ);
        addQuad(minX, minY, maxZ, maxX, minY, maxZ, maxX, maxY, maxZ, minX, maxY, maxZ);
        addQuad(minX, minY, minZ, minX, minY, maxZ, minX, maxY, maxZ, minX, maxY, minZ);
        addQuad(maxX, minY, minZ, maxX, maxY, minZ, maxX, maxY, maxZ, maxX, minY, maxZ);

        GL11.glEnd();
    }

    private static void drawEdges(
        double minX,
        double minY,
        double minZ,
        double maxX,
        double maxY,
        double maxZ,
        float red,
        float green,
        float blue) {
        GL11.glColor4f(red, green, blue, 0.90F);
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
