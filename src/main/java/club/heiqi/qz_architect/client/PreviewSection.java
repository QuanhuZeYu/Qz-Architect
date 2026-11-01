package club.heiqi.qz_architect.client;

import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.List;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;

import club.heiqi.qz_architect.core.space.SpatialTransform;

/** 渲染分区持有静态顶点和动态索引；实例平移复用几何，姿态变化由会话重新准备。 */
final class PreviewSection {

    static final int STRIDE = 10 * Float.BYTES;
    private final double ox, oy, oz;
    private final int edge;
    private FloatBuffer vertices;
    private final IntBuffer indices;
    private OrderedFace[] order, scratch;
    private final OrderedFace[] candidates;
    private PreviewFaceOcclusion occlusion;
    private int activeFaces;
    private final List<PreviewBackend.Face> faces;
    private int buildCursor, phase, cursor, width, left, mid, end, i, j, k, pendingCount;
    private double lx, ly, lz, sortX, sortY, sortZ;
    private final double[] minimum = { Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY };
    private final double[] maximum = { Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY };
    private final double[] worldMinimum = new double[3], worldMaximum = new double[3];
    private final FloatBuffer matrix = BufferUtils.createFloatBuffer(16);
    private SpatialTransform transform;
    private PreviewSession session;
    private int[] basis;
    private double wx, wy, wz;
    private long completionRevision = -1;
    private PreviewSession.Mode mode;
    private int vertexBuffer, indexBuffer, indexCount;
    private boolean indicesDirty, reversed, orderChanged;
    double distance;
    float opacity;

    PreviewSection(PreviewPart.Key key, int edge, List<PreviewBackend.Face> faces, PreviewFaceOcclusion occlusion) {
        this.edge = edge;
        this.occlusion = occlusion;
        ox = key.x * edge;
        oy = key.y * edge;
        oz = key.z * edge;
        vertices = BufferUtils.createFloatBuffer(Math.multiplyExact(faces.size(), 40));
        indices = BufferUtils.createIntBuffer(Math.multiplyExact(faces.size(), 4));
        this.faces = faces;
        candidates = new OrderedFace[faces.size()];
        order = new OrderedFace[faces.size()];
        scratch = new OrderedFace[faces.size()];
    }

    boolean build(long deadline) {
        while (buildCursor < faces.size()) {
            if (System.nanoTime() >= deadline) return false;
            PreviewBackend.Face face = faces.get(buildCursor);
            candidates[buildCursor] = new OrderedFace(
                face,
                buildCursor,
                occlusion == null ? null : occlusion.neighbor(face));
            buildCursor++;
            for (int i = 0; i < 4; i++) {
                vertices.put(face.placeholder ? 0 : face.uv[i * 2])
                    .put(face.placeholder ? 0 : face.uv[i * 2 + 1])
                    .put(face.placeholder ? 1 : 0);
                if (face.placeholder) vertices.put(1)
                    .put(.15f)
                    .put(.7f)
                    .put(1);
                else for (int c = 0; c < 4; c++) vertices.put(face.colors[i * 4 + c]);
                double x = face.vertices[i * 3] - ox, y = face.vertices[i * 3 + 1] - oy,
                    z = face.vertices[i * 3 + 2] - oz;
                minimum[0] = Math.min(minimum[0], x);
                maximum[0] = Math.max(maximum[0], x);
                minimum[1] = Math.min(minimum[1], y);
                maximum[1] = Math.max(maximum[1], y);
                minimum[2] = Math.min(minimum[2], z);
                maximum[2] = Math.max(maximum[2], z);
                vertices.put((float) x)
                    .put((float) y)
                    .put((float) z);
            }
        }
        vertices.flip();
        occlusion = null;
        return true;
    }

    boolean prepare(PreviewSession session, double cx, double cy, double cz) {
        this.session = session;
        boolean moved = transform != session.transform;
        if (moved) {
            transform = session.transform;
            basis = transform.basis();
            double[] origin = transform.point(ox, oy, oz);
            wx = origin[0];
            wy = origin[1];
            wz = origin[2];
            matrix.clear();
            int parity = 1;
            for (int i = 0; i < 3; i++) {
                if (basis[i] < 0) parity = -parity;
                for (int j = i + 1; j < 3; j++) if (Math.abs(basis[i]) > Math.abs(basis[j])) parity = -parity;
            }
            reversed = parity < 0;
            for (int column = 0; column < 4; column++) for (int row = 0; row < 4; row++) matrix.put(
                column < 3 && row < 3 && Math.abs(basis[row]) - 1 == column ? (basis[row] < 0 ? -1 : 1)
                    : column == 3 && row == 3 ? 1 : 0);
            matrix.flip();
            for (int row = 0; row < 3; row++) {
                int axis = Math.abs(basis[row]) - 1;
                double originValue = row == 0 ? wx : row == 1 ? wy : wz;
                worldMinimum[row] = originValue + (basis[row] < 0 ? -maximum[axis] : minimum[axis]);
                worldMaximum[row] = originValue + (basis[row] < 0 ? -minimum[axis] : maximum[axis]);
            }
        }
        double dx = cx - wx, dy = cy - wy, dz = cz - wz;
        lx = local(0, dx, dy, dz) + ox;
        ly = local(1, dx, dy, dz) + oy;
        lz = local(2, dx, dy, dz) + oz;
        // 分区之间由中心距离排序；分区内部的透明面顺序保存在索引中。
        double half = edge * .5;
        distance = squared(
            dx - (basis[0] < 0 ? -half : half),
            dy - (basis[1] < 0 ? -half : half),
            dz - (basis[2] < 0 ? -half : half));
        opacity = session.opacity;
        matrix.put(12, (float) (wx - cx));
        matrix.put(13, (float) (wy - cy));
        matrix.put(14, (float) (wz - cz));
        return moved;
    }

    boolean visible(PreviewFrustum frustum, double cx, double cy, double cz) {
        return !faces.isEmpty() && frustum.intersects(
            worldMinimum[0] - cx,
            worldMinimum[1] - cy,
            worldMinimum[2] - cz,
            worldMaximum[0] - cx,
            worldMaximum[1] - cy,
            worldMaximum[2] - cz);
    }

    int faceCount() {
        return faces.size();
    }

    int submittedFaceCount() {
        return indexCount / 4;
    }

    // shader 在分区局部坐标求世界扫描平面；先做 double 差值，远离原点时也保留扫描精度。
    int scanAxis() {
        return basis[session.construction.axis.ordinal()];
    }

    float scanOffset() {
        int axis = session.construction.axis.ordinal();
        return (float) ((axis == 0 ? wx : axis == 1 ? wy : wz) - session.scanPosition);
    }

    /** 重排只修改候选索引；预算耗尽时保留 GPU 上的上一份有效顺序。 */
    void advanceOrder(long deadline) {
        if (indicesDirty) return;
        if (phase == 0) {
            // 面距离依赖真实局部坐标，格内移动也能换序；在途工作冻结起点，结束后再吸收新位置。
            if (lx == sortX && ly == sortY && lz == sortZ && mode == session.mode) {
                if (mode != PreviewSession.Mode.BLOCKS || completionRevision == session.completionRevision) return;
                beginFilter();
            } else {
                sortX = lx;
                sortY = ly;
                sortZ = lz;
                cursor = 0;
                if (mode == session.mode) {
                    orderChanged = false;
                    phase = 4;
                } else {
                    mode = session.mode;
                    activeFaces = 0;
                    phase = 1;
                }
            }
        }
        while (System.nanoTime() < deadline) {
            if (phase == 4) {
                if (cursor < activeFaces) {
                    OrderedFace face = order[cursor];
                    face.distance = squared(face.x - sortX, face.y - sortY, face.z - sortZ);
                    if (cursor > 0 && order[cursor - 1].distance < face.distance) orderChanged = true;
                    cursor++;
                    continue;
                }
                // 相邻距离仍远到近就复用原索引；细微移动不必触发归并与 GPU 上传。
                if (!orderChanged) {
                    phase = 0;
                    if (mode != PreviewSession.Mode.BLOCKS || completionRevision == session.completionRevision) return;
                    beginFilter();
                } else beginSort();
            }
            if (phase == 1) {
                if (cursor < candidates.length) {
                    OrderedFace face = candidates[cursor++];
                    // 地形遮挡固定不变；方块模式保留洞壁候选，完成变化只做线性过滤。
                    if (mode != PreviewSession.Mode.BLOCKS && face.occluder != null) continue;
                    face.distance = squared(face.x - sortX, face.y - sortY, face.z - sortZ);
                    order[activeFaces++] = face;
                    continue;
                }
                beginSort();
            }
            if (phase == 2) {
                if (width >= activeFaces) {
                    beginFilter();
                    continue;
                }
                if (left >= activeFaces) {
                    OrderedFace[] swap = order;
                    order = scratch;
                    scratch = swap;
                    width *= 2;
                    left = 0;
                    k = -1;
                    continue;
                }
                if (k < 0) {
                    mid = Math.min(left + width, activeFaces);
                    end = Math.min(left + width * 2, activeFaces);
                    i = left;
                    j = mid;
                    k = left;
                }
                if (k < end) {
                    scratch[k++] = i < mid && (j >= end || order[i].distance >= order[j].distance) ? order[i++]
                        : order[j++];
                    continue;
                }
                left = end;
                k = -1;
                continue;
            }
            if (phase == 3) {
                if (cursor < activeFaces) {
                    OrderedFace ordered = order[cursor++];
                    if (hidden(ordered)) continue;
                    for (int vertex = 0; vertex < 4; vertex++) indices.put(ordered.index * 4 + vertex);
                    continue;
                }
                indices.flip();
                pendingCount = indices.remaining();
                indicesDirty = true;
                phase = 0;
                return;
            }
        }
    }

    private void beginSort() {
        width = 1;
        left = 0;
        k = -1;
        phase = 2;
    }

    private void beginFilter() {
        // 本轮过滤完成后发布索引；revision 保留起点事实，跨帧更新在下一轮复用排序重新过滤。
        completionRevision = session.completionRevision;
        indices.clear();
        cursor = 0;
        phase = 3;
    }

    private boolean hidden(OrderedFace ordered) {
        if (mode != PreviewSession.Mode.BLOCKS) return ordered.occluder != null;
        PreviewBackend.Face face = ordered.face;
        if (face.cell == null) return session.completedEntities.contains(face.entity);
        return session.completed.contains(face.cell)
            || ordered.occluder != null && !session.completed.contains(ordered.occluder);
    }

    private double local(int axis, double x, double y, double z) {
        for (int row = 0; row < 3; row++)
            if (Math.abs(basis[row]) - 1 == axis) return (basis[row] < 0 ? -1 : 1) * (row == 0 ? x : row == 1 ? y : z);
        throw new IllegalStateException("非法预览轴映射");
    }

    private static double squared(double x, double y, double z) {
        return x * x + y * y + z * z;
    }

    void upload(long deadline) {
        if (!indicesDirty || System.nanoTime() >= deadline) return;
        if (vertexBuffer == 0) {
            vertexBuffer = GL15.glGenBuffers();
            indexBuffer = GL15.glGenBuffers();
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vertexBuffer);
            GL15.glBufferData(GL15.GL_ARRAY_BUFFER, vertices, GL15.GL_STATIC_DRAW);
            vertices = null;
        }
        GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, indexBuffer);
        GL15.glBufferData(GL15.GL_ELEMENT_ARRAY_BUFFER, indices, GL15.GL_DYNAMIC_DRAW);
        indexCount = pendingCount;
        indicesDirty = false;
    }

    boolean draw() {
        if (indexCount == 0) return false;
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vertexBuffer);
        GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, indexBuffer);
        GL11.glTexCoordPointer(3, GL11.GL_FLOAT, STRIDE, 0L);
        GL11.glColorPointer(4, GL11.GL_FLOAT, STRIDE, 3L * Float.BYTES);
        GL11.glVertexPointer(3, GL11.GL_FLOAT, STRIDE, 7L * Float.BYTES);
        GL11.glFrontFace(reversed ? GL11.GL_CW : GL11.GL_CCW);
        GL11.glPushMatrix();
        try {
            GL11.glMultMatrix(matrix);
            GL11.glDrawElements(GL11.GL_QUADS, indexCount, GL11.GL_UNSIGNED_INT, 0L);
        } finally {
            GL11.glPopMatrix();
        }
        return true;
    }

    void close() {
        if (vertexBuffer != 0) GL15.glDeleteBuffers(vertexBuffer);
        if (indexBuffer != 0) GL15.glDeleteBuffers(indexBuffer);
        vertexBuffer = indexBuffer = 0;
    }

    private static final class OrderedFace {

        final PreviewBackend.Face face;
        final PreviewPart.Key occluder;
        final int index;
        final double x, y, z;
        double distance;

        OrderedFace(PreviewBackend.Face face, int index, PreviewPart.Key occluder) {
            this.face = face;
            this.index = index;
            this.occluder = occluder;
            x = (face.vertices[0] + face.vertices[3] + face.vertices[6] + face.vertices[9]) * .25;
            y = (face.vertices[1] + face.vertices[4] + face.vertices[7] + face.vertices[10]) * .25;
            z = (face.vertices[2] + face.vertices[5] + face.vertices[8] + face.vertices[11]) * .25;
        }
    }
}
