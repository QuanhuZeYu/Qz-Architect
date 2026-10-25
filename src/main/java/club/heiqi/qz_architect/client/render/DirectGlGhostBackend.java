package club.heiqi.qz_architect.client.render;

import java.nio.FloatBuffer;
import java.util.BitSet;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GLContext;

import club.heiqi.qz_architect.client.config.QzArchitectClientConfig;
import club.heiqi.qz_architect.blueprint.ghost.GhostFrustum;
import club.heiqi.qz_architect.blueprint.ghost.GhostMesh;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.CubicCell;
import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;

/** 直接使用 LWJGL 管理 cell display list 的客户端 GL 适配器。 */
@SideOnly(Side.CLIENT)
public final class DirectGlGhostBackend {

    private static final int MODEL = 0;
    private static final int UNSUPPORTED = 1;
    private static final int OCCUPIED = 2;
    private static final int UNKNOWN = 3;
    private static final int LAYERS = 4;
    private static final double MODEL_MARGIN_XZ = 0.25D;
    private static final double MODEL_MARGIN_DOWN = 0.201D;
    private static final double MODEL_MARGIN_UP = 0.201D;
    private static final float[] IDENTITY = {
        1, 0, 0, 0,
        0, 1, 0, 0,
        0, 0, 1, 0,
        0, 0, 0, 1
    };


    /** 只收集已有 GPU 几何的 cell；列表替换/释放同步更新，不缓存相机或资源状态。 */
    private final BitSet drawableCells = new BitSet();
    private final int[][] lists;
    private final long[][] generations;
    private final FloatBuffer modelViewBuffer = BufferUtils.createFloatBuffer(16);
    private final FloatBuffer projectionBuffer = BufferUtils.createFloatBuffer(16);
    private final FloatBuffer opacityColor = BufferUtils.createFloatBuffer(4);
    private final float[] modelMatrix = new float[16];
    private final float[] projectionMatrix = new float[16];
    private final GhostFrustum frustum = GhostFrustum.from(IDENTITY, IDENTITY);
    private final int[] visibleCells;
    private final double[] visibleX;
    private final double[] visibleY;
    private final double[] visibleZ;

    public DirectGlGhostBackend(long cellCount) {
        if (cellCount < 1 || cellCount > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Ghost cell count is outside int range");
        }
        lists = new int[(int) cellCount][LAYERS];
        generations = new long[(int) cellCount][LAYERS];
        visibleCells = new int[(int) cellCount];
        visibleX = new double[(int) cellCount];
        visibleY = new double[(int) cellCount];
        visibleZ = new double[(int) cellCount];
    }

    /** 标记复用 MODEL cell 存储；调用方每格提交十二条边，颜色和 alpha 来自顶点。 */
    public void compileMarkers(int cellIndex, GhostMesh mesh, long generation) {
        replace(cellIndex, MODEL, mesh, true, generation, GL11.GL_LINES);
    }

    public void compileModel(int cellIndex, GhostMesh model, GhostMesh unsupported, long generation) {
        replace(cellIndex, MODEL, model, true, generation);
        replace(cellIndex, UNSUPPORTED, unsupported, false, generation);
    }

    public void compileConflict(
        int cellIndex,
        GhostMesh occupied,
        GhostMesh unknown,
        long generation) {
        replace(cellIndex, OCCUPIED, occupied, false, generation);
        replace(cellIndex, UNKNOWN, unknown, false, generation);
    }

    public void render(
        BlueprintHeader header,
        int originX,
        int originY,
        int originZ,
        double renderX,
        double renderY,
        double renderZ,
        int atlasTexture,
        boolean force,
        long modelGeneration,
        long conflictGeneration) {
        render(header, originX, originY, originZ, renderX, renderY, renderZ, atlasTexture, force,
            GhostRenderContext.fixedFunction(), modelGeneration, conflictGeneration);
    }

    public void render(
        BlueprintHeader header,
        int originX,
        int originY,
        int originZ,
        double renderX,
        double renderY,
        double renderZ,
        int atlasTexture,
        boolean force,
        GhostRenderContext context,
        long modelGeneration,
        long conflictGeneration) {
        render(header, originX, originY, originZ, renderX, renderY, renderZ, atlasTexture, force, context,
            modelGeneration, conflictGeneration, false);
    }

    public void renderMarkers(BlueprintHeader header, int originX, int originY, int originZ,
        double renderX, double renderY, double renderZ, long generation) {
        render(header, originX, originY, originZ, renderX, renderY, renderZ, 0, false,
            GhostRenderContext.fixedFunction(), generation, generation, true);
    }

    /** marker 与 ghost 共用可见 cell 和 GL 状态隔离，只切换 MODEL 的无纹理线条通道。 */
    private void render(BlueprintHeader header, int originX, int originY, int originZ,
        double renderX, double renderY, double renderZ, int atlasTexture, boolean force,
        GhostRenderContext context, long modelGeneration, long conflictGeneration, boolean markers) {
        modelViewBuffer.clear();
        projectionBuffer.clear();
        GL11.glGetFloat(GL11.GL_MODELVIEW_MATRIX, modelViewBuffer);
        GL11.glGetFloat(GL11.GL_PROJECTION_MATRIX, projectionBuffer);
        modelViewBuffer.rewind();
        projectionBuffer.rewind();
        modelViewBuffer.get(modelMatrix);
        projectionBuffer.get(projectionMatrix);
        frustum.update(modelMatrix, projectionMatrix);
        int visibleCount = collectVisible(
            header, originX, originY, originZ, renderX, renderY, renderZ);

        int matrixMode = GL11.glGetInteger(GL11.GL_MATRIX_MODE);
        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        try {
            int activeTexture = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
            boolean supportsPrograms = GLContext.getCapabilities().OpenGL20;
            int previousProgram = supportsPrograms ? GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM) : 0;
            PlacementGhostShader shader = context == null ? null : context.shader();
            try {
                // program 不属于 attrib 栈；固定管线和冲突线框必须显式选择 program 0。
                if (supportsPrograms) GL20.glUseProgram(0);
                GL11.glMatrixMode(GL11.GL_MODELVIEW);
                // lightmap 单元不能参与深度预通道；降级颜色通道会借用它调制统一 alpha。
                GL13.glActiveTexture(GL13.GL_TEXTURE1);
                GL11.glDisable(GL11.GL_TEXTURE_2D);
                GL13.glActiveTexture(GL13.GL_TEXTURE0);
                GL11.glDisable(GL11.GL_LIGHTING);
                GL11.glDisable(GL11.GL_FOG);
                GL11.glEnable(GL11.GL_CULL_FACE);
                GL11.glFrontFace(GL11.GL_CCW);
                GL11.glCullFace(GL11.GL_BACK);
                GL11.glEnable(GL11.GL_DEPTH_TEST);
                GL11.glDepthMask(false);
                GL11.glEnable(GL11.GL_BLEND);
                GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
                GL11.glEnable(GL11.GL_ALPHA_TEST);
                GL11.glAlphaFunc(GL11.GL_GREATER, 0.05F);

                float opacity = QzArchitectClientConfig.blueprintHologramOpacity();
                // 完全透明时连深度也不提交，避免不可见模型遮挡冲突提示或后续渲染。
                if (!markers && atlasTexture > 0 && opacity > 0.0F) {
                    GL11.glPolygonMode(GL11.GL_FRONT_AND_BACK, GL11.GL_FILL);
                    GL11.glEnable(GL11.GL_TEXTURE_2D);
                    GL11.glBindTexture(GL11.GL_TEXTURE_2D, atlasTexture);
                    GL11.glTexEnvi(GL11.GL_TEXTURE_ENV, GL11.GL_TEXTURE_ENV_MODE, GL11.GL_MODULATE);
                    if (shader != null) {
                        shader.bind();
                        shader.setAtlasUnit(0);
                        shader.setScanOrigin(context.scanOriginX(), context.scanOriginY(), context.scanOriginZ());
                        shader.setScanAxis(context.scanAxisX(), context.scanAxisY(), context.scanAxisZ());
                        shader.setScanBand(context.scanBand());
                        shader.setScanStrength(context.scanStrength());
                        shader.setScanColor(context.scanColorR(), context.scanColorG(), context.scanColorB(), 1.0F);
                        if (context.targetState() == null) {
                            shader.setStateTint(1.0F, 1.0F, 1.0F, 1.0F);
                        } else {
                            shader.setTargetState(context.targetState());
                        }
                        shader.setGlobalOpacity(1.0F);
                    }
                    // 先写最近投影面的深度，保留纹理 alpha test 的镂空；真实世界深度也参与遮挡。
                    // 所有 cell 先完成深度，再着色，避免 cell 提交顺序影响前后面亮度。
                    GL11.glColorMask(false, false, false, false);
                    GL11.glDepthMask(true);
                    GL11.glDepthFunc(GL11.GL_LEQUAL);
                    renderLayer(MODEL, modelGeneration, visibleCount, 1.0F, 1.0F, 1.0F, 1.0F, context);
                    GL11.glColorMask(true, true, true, true);
                    GL11.glDepthMask(false);
                    GL11.glDepthFunc(GL11.GL_LEQUAL);
                    GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
                    // 颜色与深度使用同一材质镂空阈值，不随全息透明度改变孔洞形状。
                    GL11.glAlphaFunc(GL11.GL_GREATER, 0.05F * opacity);
                    if (shader != null) {
                        shader.setGlobalOpacity(opacity);
                    } else {
                        applyFixedFunctionOpacity(atlasTexture, opacity);
                    }
                    renderLayer(MODEL, modelGeneration, visibleCount, 1.0F, 1.0F, 1.0F, 1.0F, context);
                    if (shader != null) shader.unbind();
                    GL13.glActiveTexture(GL13.GL_TEXTURE1);
                    GL11.glDisable(GL11.GL_TEXTURE_2D);
                    GL13.glActiveTexture(GL13.GL_TEXTURE0);
                }

                GL11.glDepthMask(false);
                GL11.glAlphaFunc(GL11.GL_GREATER, 0.05F);
                GL11.glDepthFunc(GL11.GL_LEQUAL);
                GL11.glDisable(GL11.GL_TEXTURE_2D);
                GL11.glDisable(GL11.GL_CULL_FACE);
                GL11.glPolygonMode(GL11.GL_FRONT_AND_BACK, GL11.GL_LINE);
                if (markers) {
                    GL11.glDisable(GL11.GL_LINE_STIPPLE);
                    GL11.glDisable(GL11.GL_LINE_SMOOTH);
                    GL11.glColorMask(true, true, true, true);
                    GL11.glLineWidth(1.0F);
                    renderLayer(MODEL, modelGeneration, visibleCount, 1.0F, 1.0F, 1.0F, 1.0F, null);
                } else {
                    GL11.glLineWidth(1.8F);
                    renderLayer(UNSUPPORTED, modelGeneration, visibleCount, 1.0F, 0.05F, 0.8F, 0.9F, null);
                    renderLayer(OCCUPIED, conflictGeneration, visibleCount,
                        1.0F, force ? 0.55F : 0.0F, 0.0F, 0.95F, null);
                    renderLayer(UNKNOWN, conflictGeneration, visibleCount, 1.0F, 0.85F, 0.0F, 0.8F, null);
                }
            } finally {
                try {
                    if (supportsPrograms) GL20.glUseProgram(previousProgram);
                } finally {
                    try {
                        GL13.glActiveTexture(activeTexture);
                    } finally {
                        GL11.glMatrixMode(matrixMode);
                    }
                }
            }
        } finally {
            GL11.glPopAttrib();
        }
    }

    /**
     * 释放某个 cell 的全部显示列表。
     *
     * <p>作用域裁剪后域外 cell 不再被编译；若只递增 generation，旧列表会一直留在 GPU 上，
     * 因此域外 cell 必须显式释放（缓存纪律：有界、可释放）。</p>
     *
     * @param cellIndex cell 线性索引
     */
    public void clearCell(int cellIndex) {
        requireCell(cellIndex);
        for (int layer = 0; layer < LAYERS; layer++) {
            delete(cellIndex, layer);
        }
    }

    public void dispose() {
        for (int cell = 0; cell < lists.length; cell++) {
            clearCell(cell);
        }
    }

    /**
     * 固定管线的第二纹理单元只乘统一 alpha，RGB 原样传递；不采样第二份材质。
     * display list 的逐顶点 glColor 会覆盖外部颜色，因此不能用外层 glColor 设置不透明度。
     * 本方法所有纹理状态受 render 的 GL_ALL_ATTRIB_BITS 保护；退出模型通道即禁用第二单元。
     */
    private void applyFixedFunctionOpacity(int atlasTexture, float opacity) {
        GL13.glActiveTexture(GL13.GL_TEXTURE1);
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, atlasTexture);
        GL11.glTexEnvi(GL11.GL_TEXTURE_ENV, GL11.GL_TEXTURE_ENV_MODE, GL13.GL_COMBINE);
        GL11.glTexEnvi(GL11.GL_TEXTURE_ENV, GL13.GL_COMBINE_RGB, GL11.GL_REPLACE);
        GL11.glTexEnvi(GL11.GL_TEXTURE_ENV, GL13.GL_SOURCE0_RGB, GL13.GL_PREVIOUS);
        GL11.glTexEnvi(GL11.GL_TEXTURE_ENV, GL13.GL_OPERAND0_RGB, GL11.GL_SRC_COLOR);
        GL11.glTexEnvi(GL11.GL_TEXTURE_ENV, GL13.GL_RGB_SCALE, 1);
        GL11.glTexEnvi(GL11.GL_TEXTURE_ENV, GL13.GL_COMBINE_ALPHA, GL11.GL_MODULATE);
        GL11.glTexEnvi(GL11.GL_TEXTURE_ENV, GL13.GL_SOURCE0_ALPHA, GL13.GL_PREVIOUS);
        GL11.glTexEnvi(GL11.GL_TEXTURE_ENV, GL13.GL_OPERAND0_ALPHA, GL11.GL_SRC_ALPHA);
        GL11.glTexEnvi(GL11.GL_TEXTURE_ENV, GL13.GL_SOURCE1_ALPHA, GL13.GL_CONSTANT);
        GL11.glTexEnvi(GL11.GL_TEXTURE_ENV, GL13.GL_OPERAND1_ALPHA, GL11.GL_SRC_ALPHA);
        GL11.glTexEnvi(GL11.GL_TEXTURE_ENV, GL11.GL_ALPHA_SCALE, 1);
        opacityColor.clear();
        opacityColor.put(1.0F).put(1.0F).put(1.0F).put(opacity).flip();
        GL11.glTexEnv(GL11.GL_TEXTURE_ENV, GL11.GL_TEXTURE_ENV_COLOR, opacityColor);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
    }

    private int collectVisible(
        BlueprintHeader header,
        int originX,
        int originY,
        int originZ,
        double renderX,
        double renderY,
        double renderZ) {
        int count = 0;
        for (int cellIndex = drawableCells.nextSetBit(0); cellIndex >= 0;
            cellIndex = drawableCells.nextSetBit(cellIndex + 1)) {
            double x = originX + header.getCellX(cellIndex) * CubicCell.EDGE - renderX;
            double y = originY + header.getCellY(cellIndex) * CubicCell.EDGE - renderY;
            double z = originZ + header.getCellZ(cellIndex) * CubicCell.EDGE - renderZ;
            if (!frustum.intersects(
                x - MODEL_MARGIN_XZ,
                y - MODEL_MARGIN_DOWN,
                z - MODEL_MARGIN_XZ,
                x + CubicCell.EDGE + MODEL_MARGIN_XZ,
                y + CubicCell.EDGE + MODEL_MARGIN_UP,
                z + CubicCell.EDGE + MODEL_MARGIN_XZ)) {
                continue;
            }
            visibleCells[count] = cellIndex;
            visibleX[count] = x;
            visibleY[count] = y;
            visibleZ[count] = z;
            count++;
        }
        return count;
    }

    private void renderLayer(int layer, long generation, int visibleCount, float red, float green, float blue, float alpha, GhostRenderContext context) {
        GL11.glColor4f(red, green, blue, alpha);
        for (int visible = 0; visible < visibleCount; visible++) {
            int list = lists[visibleCells[visible]][layer];
            if (list == 0 || generations[visibleCells[visible]][layer] != generation) {
                continue;
            }
            GL11.glPushMatrix();
            try {
                GL11.glTranslated(visibleX[visible], visibleY[visible], visibleZ[visible]);
                PlacementGhostShader shader = context == null ? null : context.shader();
                if (shader != null) shader.setCellOrigin((float) visibleX[visible], (float) visibleY[visible], (float) visibleZ[visible]);
                GL11.glCallList(list);
            } finally {
                GL11.glPopMatrix();
            }
        }
    }

    private void replace(int cellIndex, int layer, GhostMesh mesh, boolean vertexColor, long generation) {
        replace(cellIndex, layer, mesh, vertexColor, generation, GL11.GL_QUADS);
    }

    private void replace(int cellIndex, int layer, GhostMesh mesh, boolean vertexColor, long generation, int primitive) {
        requireCell(cellIndex);
        if (mesh.getVertexCount() == 0) {
            delete(cellIndex, layer);
            generations[cellIndex][layer] = generation;
            return;
        }
        int list = GL11.glGenLists(1);
        if (list == 0) {
            throw new IllegalStateException("OpenGL could not allocate a ghost display list");
        }
        boolean compiled = false;
        boolean listOpen = false;
        try {
            GL11.glNewList(list, GL11.GL_COMPILE);
            listOpen = true;
            try {
                GL11.glBegin(primitive);
                try {
                    for (int vertex = 0; vertex < mesh.getVertexCount(); vertex++) {
                        if (vertexColor) {
                            GL11.glColor4f(mesh.get(vertex, 5), mesh.get(vertex, 6), mesh.get(vertex, 7), mesh.get(vertex, 8));
                        }
                        GL11.glTexCoord2f(mesh.get(vertex, 3), mesh.get(vertex, 4));
                        GL11.glVertex3f(mesh.get(vertex, 0), mesh.get(vertex, 1), mesh.get(vertex, 2));
                    }
                } finally {
                    GL11.glEnd();
                }
            } finally {
                if (listOpen) {
                    GL11.glEndList();
                    listOpen = false;
                }
            }
            // 编译成功才交替列表；失败仍由旧 cell 承担绘制，新句柄不能泄漏。
            delete(cellIndex, layer);
            lists[cellIndex][layer] = list;
            drawableCells.set(cellIndex);
            generations[cellIndex][layer] = generation;
            compiled = true;
        } finally {
            if (!compiled) {
                GL11.glDeleteLists(list, 1);
            }
        }
    }

    private void delete(int cellIndex, int layer) {
        int list = lists[cellIndex][layer];
        if (list != 0) {
            GL11.glDeleteLists(list, 1);
            lists[cellIndex][layer] = 0;
        }
        generations[cellIndex][layer] = 0L;
        for (int remaining : lists[cellIndex]) {
            if (remaining != 0) return;
        }
        drawableCells.clear(cellIndex);
    }

    private void requireCell(int cellIndex) {
        if (cellIndex < 0 || cellIndex >= lists.length) {
            throw new IndexOutOfBoundsException("Ghost cell index: " + cellIndex);
        }
    }

}
