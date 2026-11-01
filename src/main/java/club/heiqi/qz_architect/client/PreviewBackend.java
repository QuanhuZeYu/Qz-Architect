package club.heiqi.qz_architect.client;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureMap;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL20;

/** 自有 backend 回放 CPU 外观指令；RenderBlocks、TESR、Entity 与 Tessellator 生命周期归宿主。 */
public final class PreviewBackend {

    private final club.heiqi.qz_architect.client.appearance.VanillaBlockAppearance appearance = new club.heiqi.qz_architect.client.appearance.VanillaBlockAppearance();
    private final StateScope state = new StateScope();
    private final List<Mesh> commands = new ArrayList<>(), drawCommands = new ArrayList<>();
    private final PreviewVertexBatch batch = new PreviewVertexBatch();
    private static final int[][] VERTICES = { { 0, 0, 0, 1, 0, 0, 1, 0, 1, 0, 0, 1 },
        { 0, 1, 1, 1, 1, 1, 1, 1, 0, 0, 1, 0 }, { 0, 0, 0, 0, 1, 0, 1, 1, 0, 1, 0, 0 },
        { 1, 0, 1, 1, 1, 1, 0, 1, 1, 0, 0, 1 }, { 0, 0, 1, 0, 1, 1, 0, 1, 0, 0, 0, 0 },
        { 1, 0, 0, 1, 1, 0, 1, 1, 1, 1, 0, 1 } };

    public PreviewBackend() {
        club.heiqi.qz_architect.client.appearance.MalisisDoorsAppearance.install(appearance);
    }

    /** 模型与资料能力共用网格代次，来源缓存只依赖资料能力版本。 */
    long appearanceRevision() {
        return Math.addExact(
            appearance.registry()
                .revision(),
            Math.addExact(
                club.heiqi.qz_architect.client.appearance.AppearanceSnapshots.revision(),
                club.heiqi.qz_architect.client.appearance.MalisisDoorsResources.revision()));
    }

    Builder begin(PreviewOrientation part, PreviewSession session) {
        return new Builder(part, session);
    }

    /** 客户端每 cell、占位格或合并矩形让出；单 cell 材质解析不可抢占，预算是协作式截止。 */
    public final class Builder {

        private final PreviewPart part;
        private final PreviewOrientation orientation;
        private final PreviewSession session;
        private final boolean terrain;
        private final List<Face> faces = new ArrayList<>();
        // 拾取集合保存全部实际占位格，合并面的代表格负责面定位。
        private final java.util.Set<PreviewPart.Key> cells = new java.util.LinkedHashSet<>();
        private PreviewPlaceholderMesh placeholders;
        private final Map<PreviewPart.Key, Boolean> opaque = new java.util.HashMap<>();
        private final PreviewFaceOcclusion occlusion = new PreviewFaceOcclusion(opaque);
        private java.util.Iterator<Map.Entry<PreviewPart.Key, club.heiqi.qz_architect.core.content.ContentRecord>> halo;
        private final Map<String, Problem> reasons = new LinkedHashMap<>();
        private int cursor, entityCursor, pruneCursor, retainedFaces;
        private int countCells, countEntities, remainingCells, visibleEntities, entityCapacity, emittedEntities;
        private int cellLimit, pendingPlaceholderFaces;
        private boolean budgeted, limited;
        private final int faceLimit;
        private boolean pruned;
        private PreviewSection section;
        private boolean ready;

        private Builder(PreviewOrientation part, PreviewSession session) {
            this.orientation = part;
            this.part = part.source;
            this.session = session;
            terrain = session.mode == PreviewSession.Mode.TERRAIN;
            faceLimit = Math.max(6, session.workset.faceBudget());
        }

        public boolean advance(long deadlineNanos) {
            if (ready) return true;
            if (!prepareBudget(deadlineNanos)) return false;
            while (cursor < part.cells.size()) {
                if (System.nanoTime() >= deadlineNanos) return false;
                cell(part.cells.get(cursor++));
            }
            while (entityCursor < part.entities.size()) {
                if (System.nanoTime() >= deadlineNanos) return false;
                PreviewPart.EntityMark source = part.entities.get(entityCursor);
                PreviewPart.EntityMark target = orientation.target.entities.get(entityCursor++);
                // 实体按共同 point 变换后的连续锚点世界层归属，不套用方块 cell 的负轴偏移。
                if (session.visibleEntity(source.x, source.y, source.z) && emittedEntities < entityCapacity) {
                    entity(target);
                    emittedEntities++;
                }
            }
            // 邻域也经过实际外观解释；未知内容成为占位后，跨分区边界同样提供遮挡。
            if (halo == null) halo = part.neighbors.entrySet()
                .iterator();
            while (halo.hasNext()) {
                if (System.nanoTime() >= deadlineNanos) return false;
                Map.Entry<PreviewPart.Key, club.heiqi.qz_architect.core.content.ContentRecord> entry = halo.next();
                PreviewPart.Key key = entry.getKey();
                if (session.visibleCell(key.x, key.y, key.z) && !opaque.containsKey(key) && adjacent(key))
                    model(new PreviewPart.Cell(key.x, key.y, key.z, entry.getValue()), Integer.MAX_VALUE);
            }
            if (placeholders != null) {
                if (!placeholders.advance(faces, occlusion, deadlineNanos)) return false;
                placeholders = null;
            }
            // 地形模式不按完成事实过滤；按预算压实内部面，避免常驻不可见顶点。
            if (terrain && !pruned) {
                while (pruneCursor < faces.size()) {
                    if (System.nanoTime() >= deadlineNanos) return false;
                    Face face = faces.get(pruneCursor++);
                    if (occlusion.neighbor(face) == null) faces.set(retainedFaces++, face);
                }
                while (faces.size() > retainedFaces) {
                    if (System.nanoTime() >= deadlineNanos) return false;
                    faces.remove(faces.size() - 1);
                }
                pruned = true;
            }
            if (section == null) {
                if (System.nanoTime() >= deadlineNanos) return false;
                section = new PreviewSection(part.key, part.edge, faces, occlusion);
            }
            ready = section.build(deadlineNanos);
            return ready;
        }

        public Mesh finish() {
            if (!ready) throw new IllegalStateException("局部外观尚未完成");
            if (part.entityReason != null) reasons.put(
                Problem.key("entity-limit", "entity", part.entityReason),
                new Problem("entity-limit", "entity", part.entityReason, "part=" + part.key));
            return new Mesh(faces, reasons, section, cells, limited || part.entityReason != null);
        }

        /** 先按实际可见主体保留六面占位，再将剩余额度用于实际实体，整分区始终可接纳。 */
        private boolean prepareBudget(long deadline) {
            if (budgeted) return true;
            while (countCells < part.cells.size()) {
                if (System.nanoTime() >= deadline) return false;
                PreviewPart.Cell cell = part.cells.get(countCells++);
                if (session.visibleCell(cell.x, cell.y, cell.z)) remainingCells++;
            }
            while (countEntities < part.entities.size()) {
                if (System.nanoTime() >= deadline) return false;
                PreviewPart.EntityMark entity = part.entities.get(countEntities++);
                if (session.visibleEntity(entity.x, entity.y, entity.z)) visibleEntities++;
            }
            int minimum = Math.multiplyExact(remainingCells, PreviewPart.CELL_FACES);
            if (minimum > faceLimit) throw new IllegalStateException("渲染请求超过最小主体额度 part=" + part.key);
            entityCapacity = Math.min(visibleEntities, (faceLimit - minimum) / PreviewPart.ENTITY_FACES);
            cellLimit = faceLimit - entityCapacity * PreviewPart.ENTITY_FACES;
            if (entityCapacity < visibleEntities) {
                limited = true;
                String reason = "当前图形工作集仅容纳部分实体标记，主体继续可用";
                reasons.put(Problem.key("entity-limit", "entity", reason),
                    new Problem("entity-limit", "entity", reason, "part=" + part.key + " visible=" + visibleEntities
                        + " admitted=" + entityCapacity));
            }
            budgeted = true;
            return true;
        }

        /** 遮挡解释限于与分区共面的第一层邻格；更外层资料供模型查询。 */
        private boolean adjacent(PreviewPart.Key key) {
            int edge = part.edge;
            long x = key.x - part.key.x * edge, y = key.y - part.key.y * edge,
                z = key.z - part.key.z * edge;
            if (x < -1 || x > edge || y < -1 || y > edge || z < -1 || z > edge) return false;
            return (x < 0 || x >= edge ? 1 : 0) + (y < 0 || y >= edge ? 1 : 0) + (z < 0 || z >= edge ? 1 : 0) == 1;
        }

        private void entity(PreviewPart.EntityMark entity) {
            String key = entity.droppedItem ? (entity.item == null ? "item-unknown" : "minecraft:item")
                : "entity-unknown";
            String reason = club.heiqi.qz_architect.client.appearance.EntityAppearance.reason(entity);
            reasons.putIfAbsent(
                Problem.key(key, "entity", reason),
                new Problem(key, "entity", reason, "entity=" + entity.id));
            // 实体以带缺能力原因的小盒和方向条呈现。
            for (int side = 0; side < PreviewPart.ENTITY_FACES; side++) {
                double[] vertices = club.heiqi.qz_architect.client.appearance.EntityAppearance.face(entity, side);
                orientation.sourceEntityVertex(vertices);
                faces.add(new Face(vertices, null, true, null, entity.id));
            }
        }

        private club.heiqi.qz_architect.client.appearance.AppearanceMesh model(PreviewPart.Cell cell, int maximum) {
            PreviewPart.Key key = new PreviewPart.Key(cell.x, cell.y, cell.z);
            PreviewPart.Cell target = orientation.cell(cell);
            String problem = orientation.target.appearanceProblems
                .get(new PreviewPart.Key(target.x, target.y, target.z));
            String stage = part.appearanceProblems.containsKey(key) ? "source"
                : problem == null ? "model" : "transform";
            club.heiqi.qz_architect.client.appearance.AppearanceMesh model = null;
            if (problem == null && faces.size() >= maximum) {
                limited = true;
                problem = "当前图形工作集容量不足，局部以占位显示";
            }
            if (problem == null) try {
                // 分层时先保留模型内部面，再按可见主体及 halo 统一裁剪剖面。
                model = appearance.compile(orientation.target, target, terrain && (session.view == null || !session.view.layered));
                if (model != null && model.getQuadCount() > maximum - faces.size()) {
                    limited = true;
                    model = null;
                    problem = "单格外观超过当前图形工作集容量，保留语义并显示占位";
                }
            } catch (club.heiqi.qz_architect.client.appearance.VanillaBlockAppearance.Unavailable unavailable) {
                problem = unavailable.getMessage();
            } catch (RuntimeException | LinkageError error) {
                throw new IllegalStateException(
                    "预览单格外观失败 session=" + session.id + " cell=" + key + " contract=" + cell.record.contract,
                    error);
            }
            opaque.put(key, model == null || appearance.opaque(orientation.target, target.record));
            if (model == null) {
                String identity = club.heiqi.qz_architect.client.appearance.VanillaBlockAppearance
                    .identity(target.record);
                if (identity == null) identity = target.record.contract;
                String reason = problem == null ? "尚无该内容状态的外观解释" : problem;
                String reportKey = Problem.key(identity, stage, reason);
                if (!reasons.containsKey(reportKey)) reasons.put(
                    reportKey,
                    new Problem(
                        identity,
                        stage,
                        reason,
                        "source=" + key
                            + " target="
                            + target.x
                            + ","
                            + target.y
                            + ","
                            + target.z
                            + " record="
                            + target.record.value));
            }
            return model;
        }

        private void cell(PreviewPart.Cell cell) {
            if (!session.visibleCell(cell.x, cell.y, cell.z)) return;
            PreviewPart.Key key = new PreviewPart.Key(cell.x, cell.y, cell.z);
            remainingCells--;
            int maximum = cellLimit - remainingCells * PreviewPart.CELL_FACES - pendingPlaceholderFaces;
            club.heiqi.qz_architect.client.appearance.AppearanceMesh model = model(cell, maximum);
            if (model == null) {
                cells.add(key);
                if (terrain) {
                    if (placeholders == null) placeholders = new PreviewPlaceholderMesh(part.key, part.edge, VERTICES);
                    placeholders.add(key);
                    pendingPlaceholderFaces += PreviewPart.CELL_FACES;
                    return;
                }
                // BLOCKS 保留逐格六面，完成过滤后才能正确显露相邻格的洞壁。
                for (int side = 0; side < 6; side++) {
                    double[] vertices = new double[12];
                    for (int i = 0; i < 4; i++) {
                        vertices[i * 3] = cell.x + VERTICES[side][i * 3];
                        vertices[i * 3 + 1] = cell.y + VERTICES[side][i * 3 + 1];
                        vertices[i * 3 + 2] = cell.z + VERTICES[side][i * 3 + 2];
                    }
                    faces.add(new Face(vertices, null, true, key, null));
                }
                return;
            }
            if (model.getVertexCount() > 0) cells.add(key);
            for (int first = 0; first < model.getVertexCount(); first += 4) {
                double[] vertices = new double[12];
                float[] uv = new float[8], colors = new float[16];
                for (int i = 0; i < 4; i++) {
                    int vertex = first + (orientation.reflected ? 3 - i : i);
                    orientation.sourceVertex(
                        vertices,
                        i,
                        cell.x,
                        cell.y,
                        cell.z,
                        model.get(vertex, 0),
                        model.get(vertex, 1),
                        model.get(vertex, 2));
                    uv[i * 2] = model.get(vertex, 3);
                    uv[i * 2 + 1] = model.get(vertex, 4);
                    for (int c = 0; c < 4; c++) colors[i * 4 + c] = model.get(vertex, 5 + c);
                }
                faces.add(new Face(vertices, uv, colors, key, null));
            }
        }
    }

    private final long scanEpoch = System.nanoTime();
    private final PreviewFrustum frustum = new PreviewFrustum();
    private final Runnable sceneDraw = this::drawScene, sectionDraw = this::drawSections;
    private Collection<PreviewSession> renderingSessions;
    private double cameraX, cameraY, cameraZ;
    private long preparationDeadline, renderNanos, maxRenderNanos, candidateFaces, submittedFaces;
    private int drawCalls, prepareCursor, totalSections, culledSections;

    public String inspect() {
        return "分区draw=" + drawCalls
            + "，可见分区="
            + (totalSections - culledSections)
            + "/"
            + totalSections
            + "，视锥剔除="
            + culledSections
            + "，视锥内候选面="
            + candidateFaces
            + "，提交面="
            + submittedFaces
            + "，本帧绘制ns="
            + renderNanos
            + "，最长绘制ns="
            + maxRenderNanos;
    }

    void close() {
        batch.close();
        drawCommands.clear();
        previousCandidates.clear();
        frustum.ready = false;
    }

    boolean partVisible(club.heiqi.qz_architect.core.space.SpatialTransform transform, PreviewPart.Key key, int edge, long sx,
        long sy, long sz, double margin) {
        if (!frustum.ready) return true;
        double[] a = transform.point(key.x * edge, key.y * edge, key.z * edge);
        double[] b = transform.point(
            Math.min(sx, (key.x + 1) * edge),
            Math.min(sy, (key.y + 1) * edge),
            Math.min(sz, (key.z + 1) * edge));
        return frustum.intersects(
            Math.min(a[0], b[0]) - cameraX - margin,
            Math.min(a[1], b[1]) - cameraY - margin,
            Math.min(a[2], b[2]) - cameraZ - margin,
            Math.max(a[0], b[0]) - cameraX + margin,
            Math.max(a[1], b[1]) - cameraY + margin,
            Math.max(a[2], b[2]) - cameraZ + margin);
    }

    private final List<Mesh> previousCandidates = new ArrayList<>();
    private double sortedX = Double.NaN, sortedY, sortedZ;
    private long viewRevision;
    private int viewWidth, viewHeight;
    private float viewFov;

    long viewRevision() {
        return viewRevision;
    }

    public void render(Collection<PreviewSession> sessions, double cx, double cy, double cz, long budgetNanos) {
        long start = System.nanoTime(), deadline = start + budgetNanos;
        drawCalls = totalSections = culledSections = 0;
        candidateFaces = submittedFaces = 0;
        renderingSessions = sessions;
        cameraX = cx;
        cameraY = cy;
        cameraZ = cz;
        commands.clear();
        try {
            double scanPhase = ((start - scanEpoch) % 4_000_000_000L) / 4_000_000_000.0;
            Minecraft mc = Minecraft.getMinecraft();
            if (!frustum.ready || viewWidth != mc.displayWidth
                || viewHeight != mc.displayHeight
                || viewFov != mc.gameSettings.fovSetting) {
                viewWidth = mc.displayWidth;
                viewHeight = mc.displayHeight;
                viewFov = mc.gameSettings.fovSetting;
                viewRevision++;
            }
            frustum.capture();
            boolean moved = false;
            for (PreviewSession s : sessions) if (s.active && s.transform != null && s.opacity > 0) {
                s.syncOrientation();
                s.bounds.update(s.transform, s.sx, s.sy, s.sz);
                s.scanPosition = s.bounds
                    .scanPosition(s.construction.axis.ordinal(), s.construction.reverse, scanPhase);
                for (Mesh mesh : s.meshes.values()) {
                    totalSections++;
                    moved |= mesh.section.prepare(s, cx, cy, cz);
                    // 可见分区参与排序、上传与绘制；重返视野后接续有界推进。
                    if (!mesh.section.visible(frustum, cx, cy, cz)) {
                        culledSections++;
                        continue;
                    }
                    candidateFaces += mesh.section.faceCount();
                    commands.add(mesh);
                }
            }
            preparationDeadline = deadline;
            boolean candidatesChanged = !commands.equals(previousCandidates);
            if (candidatesChanged) {
                drawCommands.clear();
                drawCommands.addAll(commands);
                previousCandidates.clear();
                previousCandidates.addAll(commands);
            }
            // 分区距离也随格内位移变化；实例变换由 prepare 的返回值单独触发失效。
            if (candidatesChanged || moved || cx != sortedX || cy != sortedY || cz != sortedZ) {
                sortCommands();
                sortedX = cx;
                sortedY = cy;
                sortedZ = cz;
            }
            state.run(sceneDraw);
        } finally {
            renderingSessions = null;
            commands.clear();
            renderNanos = System.nanoTime() - start;
            maxRenderNanos = Math.max(maxRenderNanos, renderNanos);
        }
    }

    /** 相邻距离没有逆序时复用原顺序；否则原地最小堆输出远到近顺序，复用列表存储。 */
    private void sortCommands() {
        int size = drawCommands.size(), ordered = 1;
        while (ordered < size
            && drawCommands.get(ordered - 1).section.distance >= drawCommands.get(ordered).section.distance) ordered++;
        if (ordered >= size) return;
        for (int i = size / 2 - 1; i >= 0; i--) siftCommands(i, size);
        for (int end = size - 1; end > 0; end--) {
            Mesh first = drawCommands.get(0);
            drawCommands.set(0, drawCommands.get(end));
            drawCommands.set(end, first);
            siftCommands(0, end);
        }
    }

    private void siftCommands(int root, int size) {
        Mesh value = drawCommands.get(root);
        while (root < size / 2) {
            int child = root * 2 + 1;
            if (child + 1 < size
                && drawCommands.get(child + 1).section.distance < drawCommands.get(child).section.distance) child++;
            if (value.section.distance <= drawCommands.get(child).section.distance) break;
            drawCommands.set(root, drawCommands.get(child));
            root = child;
        }
        drawCommands.set(root, value);
    }

    private void drawScene() {
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPushMatrix();
        try {
            GL13.glActiveTexture(GL13.GL_TEXTURE0);
            GL11.glEnable(GL11.GL_DEPTH_TEST);
            GL11.glDepthFunc(GL11.GL_LEQUAL);
            GL11.glDepthMask(false);
            GL11.glEnable(GL11.GL_BLEND);
            GL14.glBlendEquation(GL14.GL_FUNC_ADD);
            GL14.glBlendFuncSeparate(
                GL11.GL_SRC_ALPHA,
                GL11.GL_ONE_MINUS_SRC_ALPHA,
                GL11.GL_ONE,
                GL11.GL_ONE_MINUS_SRC_ALPHA);
            GL11.glDisable(GL11.GL_LIGHTING);
            GL11.glEnable(GL11.GL_CULL_FACE);
            GL11.glCullFace(GL11.GL_BACK);
            GL11.glFrontFace(GL11.GL_CCW);
            GL11.glEnable(GL11.GL_ALPHA_TEST);
            GL11.glAlphaFunc(GL11.GL_GREATER, 0);
            Minecraft.getMinecraft()
                .getTextureManager()
                .bindTexture(TextureMap.locationBlocksTexture);
            // 投影共面偏移只影响片元深度，保持世界遮挡。
            GL11.glEnable(GL11.GL_POLYGON_OFFSET_FILL);
            GL11.glPolygonOffset(-1f, -1f);
            if (!commands.isEmpty()) batch.run(sectionDraw);
            GL20.glUseProgram(0);
            GL11.glDisable(GL11.GL_POLYGON_OFFSET_FILL);
            GL11.glDisable(GL11.GL_TEXTURE_2D);
            for (PreviewSession s : renderingSessions) if (s.active && s.transform != null && s.opacity > 0) {
                s.bounds.overlay
                    .camera(cameraX, cameraY, cameraZ, Math.max(1f, Minecraft.getMinecraft().displayHeight / 720f));
                s.bounds.overlay.run();
            }
        } finally {
            GL11.glPopMatrix();
        }
    }

    /** 排序与上传共享同一软截止时间，已开始的单次 GL 上传允许自然完成。 */
    private void prepareSections(long deadline) {
        // 每个分区先提交上轮结果再排序；轮转游标让昂贵分区耗尽预算后仍能继续其它分区。
        for (int count = 0; count < commands.size() && System.nanoTime() < deadline; count++) {
            if (prepareCursor >= commands.size()) prepareCursor = 0;
            PreviewSection section = commands.get(prepareCursor++).section;
            section.upload(deadline);
            section.advanceOrder(deadline);
            section.upload(deadline);
        }
    }

    private void drawSections() {
        // 上传和绘制共用 batch 的 GL 绑定保存/恢复作用域。
        prepareSections(preparationDeadline);
        for (Mesh mesh : drawCommands) if (batch.draw(mesh.section)) {
            drawCalls++;
            submittedFaces += mesh.section.submittedFaceCount();
        }
    }

    private final CaptureSelectionRenderer captureSelection = new CaptureSelectionRenderer();

    /** tick 准备 CPU 几何，GL 回放归 render 阶段。 */
    void prepareSelection(ToolController.Selection selection,
        club.heiqi.qz_architect.core.capture.CaptureProgress progress, double cx, double cy, double cz, int distance) {
        captureSelection.prepare(selection, progress, cx, cy, cz, distance);
    }

    void clearSelection() {
        captureSelection.clear();
    }

    /** 几何批次由自身 backend 回放，并沿用预览的完整状态隔离。 */
    public void selection(double cx, double cy, double cz) {
        if (!captureSelection.prepared()) return;
        captureSelection.camera(cx, cy, cz, Math.max(1f, Minecraft.getMinecraft().displayHeight / 720f));
        state.run(captureSelection);
    }

    /** attrib 栈保存固定管线状态；program 由独立快照恢复。 */
    private static final class StateScope {

        void run(Runnable draw) {
            int matrix = GL11.glGetInteger(GL11.GL_MATRIX_MODE), unit = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
            int program = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
            GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
            try {
                GL20.glUseProgram(0);
                // 回放使用自身材质颜色，暂时关闭宿主 lightmap 纹理单元。
                GL13.glActiveTexture(GL13.GL_TEXTURE1);
                GL11.glDisable(GL11.GL_TEXTURE_2D);
                GL13.glActiveTexture(GL13.GL_TEXTURE0);
                GL11.glTexEnvi(GL11.GL_TEXTURE_ENV, GL11.GL_TEXTURE_ENV_MODE, GL11.GL_MODULATE);
                GL11.glDisable(GL11.GL_FOG);
                draw.run();
            } finally {
                try {
                    GL20.glUseProgram(program);
                } finally {
                    try {
                        GL13.glActiveTexture(unit);
                        GL11.glMatrixMode(matrix);
                    } finally {
                        GL11.glPopAttrib();
                    }
                }
            }
        }
    }

    /** 每种内容、阶段与原因保留一个样本；模型准备时生成，绘制热路径直接消费网格。 */
    static final class Problem {

        final String identity, stage, reason, details;

        Problem(String identity, String stage, String reason, String details) {
            this.identity = identity;
            this.stage = stage;
            this.reason = reason;
            this.details = details;
        }

        static String key(String identity, String stage, String reason) {
            return identity + "\n" + stage + "\n" + reason;
        }

        @Override
        public String toString() {
            return identity + "：" + reason;
        }
    }

    public static final class Mesh {

        final List<Face> faces;
        final Map<String, Problem> reasons;
        final java.util.Set<PreviewPart.Key> cells;
        final PreviewSection section;
        final boolean limited;

        Mesh(List<Face> faces, Map<String, Problem> reasons, PreviewSection section,
            java.util.Set<PreviewPart.Key> cells, boolean limited) {
            this.limited = limited;
            this.faces = faces;
            this.reasons = Collections.unmodifiableMap(reasons);
            this.section = section;
            this.cells = Collections.unmodifiableSet(cells);
        }

        void close() {
            section.close();
        }
    }

    static final class Face {

        final double[] vertices;
        final float[] uv, colors;
        final boolean placeholder;
        final PreviewPart.Key cell;
        final Long entity;

        Face(double[] vertices, float[] uv, boolean placeholder, PreviewPart.Key cell, Long entity) {
            this.vertices = vertices;
            this.uv = uv;
            this.colors = null;
            this.placeholder = placeholder;
            this.cell = cell;
            this.entity = entity;
        }

        Face(double[] vertices, float[] uv, float[] colors, PreviewPart.Key cell, Long entity) {
            this.vertices = vertices;
            this.uv = uv;
            this.colors = colors;
            this.placeholder = false;
            this.cell = cell;
            this.entity = entity;
        }
    }
}
