package club.heiqi.qz_architect.client;

import java.nio.FloatBuffer;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;

/** 固定大小的客户端顶点暂存；仅合并排序后相邻的同类面，保持透明混合顺序。 */
final class PreviewVertexBatch {
    private static final int FLOATS = 9;
    private final FloatBuffer vertices = BufferUtils.createFloatBuffer(4096 * 4 * FLOATS);
    private final FloatBuffer textureCoordinates = view(0), colors = view(2), positions = view(6);
    private boolean placeholder;
    private FloatBuffer view(int offset) {
        FloatBuffer view = vertices.duplicate(); view.position(offset); return view.slice();
    }
    void run(Runnable append) {
        int binding = GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING);
        int texture = GL11.glGetInteger(GL13.GL_CLIENT_ACTIVE_TEXTURE);
        GL11.glPushClientAttrib(GL11.GL_CLIENT_VERTEX_ARRAY_BIT);
        try {
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
            int units = GL11.glGetInteger(GL13.GL_MAX_TEXTURE_UNITS);
            for (int unit = 0; unit < units; unit++) {
                GL13.glClientActiveTexture(GL13.GL_TEXTURE0 + unit); GL11.glDisableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
            }
            GL13.glClientActiveTexture(GL13.GL_TEXTURE0);
            GL11.glEnableClientState(GL11.GL_VERTEX_ARRAY); GL11.glEnableClientState(GL11.GL_COLOR_ARRAY);
            GL11.glEnableClientState(GL11.GL_TEXTURE_COORD_ARRAY); GL11.glDisableClientState(GL11.GL_NORMAL_ARRAY);
            GL11.glDisableClientState(GL11.GL_INDEX_ARRAY); GL11.glDisableClientState(GL11.GL_EDGE_FLAG_ARRAY);
            GL11.glVertexPointer(3, FLOATS * Float.BYTES, positions);
            GL11.glColorPointer(4, FLOATS * Float.BYTES, colors);
            GL11.glTexCoordPointer(2, FLOATS * Float.BYTES, textureCoordinates);
            vertices.clear(); append.run(); flush();
        } finally {
            vertices.clear();
            try { GL11.glPopClientAttrib(); }
            finally { GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, binding); GL13.glClientActiveTexture(texture); }
        }
    }
    void face(double[] position, float[] uv, float[] color, boolean reversed, float alpha, boolean missing,
            double cx, double cy, double cz) {
        if (vertices.position() != 0 && (missing != placeholder || vertices.remaining() < 4 * FLOATS)) flush();
        placeholder = missing;
        for (int vertex = 0; vertex < 4; vertex++) {
            int i = reversed ? 3 - vertex : vertex;
            vertices.put(missing ? 0 : uv[i * 2]).put(missing ? 0 : uv[i * 2 + 1]);
            if (missing) vertices.put(1).put(.15f).put(.7f).put(alpha);
            else vertices.put(color[i * 4]).put(color[i * 4 + 1]).put(color[i * 4 + 2]).put(color[i * 4 + 3] * alpha);
            // 先减相机双精度位置，再转 float，保持远离世界原点时的精度。
            vertices.put((float) (position[i * 3] - cx)).put((float) (position[i * 3 + 1] - cy)).put((float) (position[i * 3 + 2] - cz));
        }
    }
    private void flush() {
        if (vertices.position() == 0) return;
        vertices.flip();
        if (placeholder) GL11.glDisable(GL11.GL_TEXTURE_2D); else GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glDrawArrays(GL11.GL_QUADS, 0, vertices.remaining() / FLOATS);
        vertices.clear();
    }
}
