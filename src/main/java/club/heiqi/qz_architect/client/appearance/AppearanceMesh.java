package club.heiqi.qz_architect.client.appearance;

import java.util.Arrays;

/** 平台独立的不可变四边形网格；顶点保存模型颜色与 alpha，实例不透明度由 backend 调制。 */
public final class AppearanceMesh {

    public static final int FLOATS_PER_VERTEX = 9;
    private static final int VERTICES_PER_QUAD = 4;

    private final float[] vertices;

    private AppearanceMesh(float[] vertices) {
        this.vertices = vertices;
    }

    public int getVertexCount() {
        return vertices.length / FLOATS_PER_VERTEX;
    }

    public int getQuadCount() {
        return getVertexCount() / VERTICES_PER_QUAD;
    }

    public float get(int vertexIndex, int componentIndex) {
        if (vertexIndex < 0 || vertexIndex >= getVertexCount()) {
            throw new IndexOutOfBoundsException("Ghost vertex index: " + vertexIndex);
        }
        if (componentIndex < 0 || componentIndex >= FLOATS_PER_VERTEX) {
            throw new IndexOutOfBoundsException("Ghost vertex component: " + componentIndex);
        }
        return vertices[vertexIndex * FLOATS_PER_VERTEX + componentIndex];
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {

        private float[] vertices = new float[FLOATS_PER_VERTEX * 64];
        private int size;

        public Builder vertex(float x, float y, float z, float u, float v, float red, float green, float blue,
            float alpha) {
            ensureCapacity(FLOATS_PER_VERTEX);
            vertices[size++] = x;
            vertices[size++] = y;
            vertices[size++] = z;
            vertices[size++] = u;
            vertices[size++] = v;
            vertices[size++] = red;
            vertices[size++] = green;
            vertices[size++] = blue;
            vertices[size++] = alpha;
            return this;
        }

        public int getVertexCount() {
            return size / FLOATS_PER_VERTEX;
        }

        public Builder append(AppearanceMesh mesh) {
            if (mesh == null) {
                throw new NullPointerException("mesh");
            }
            ensureCapacity(mesh.vertices.length);
            System.arraycopy(mesh.vertices, 0, vertices, size, mesh.vertices.length);
            size += mesh.vertices.length;
            return this;
        }

        public AppearanceMesh build() {
            if (getVertexCount() % VERTICES_PER_QUAD != 0) {
                throw new IllegalStateException("Ghost mesh must contain complete quads");
            }
            return new AppearanceMesh(Arrays.copyOf(vertices, size));
        }

        private void ensureCapacity(int additional) {
            int required = size + additional;
            if (required > vertices.length) {
                vertices = Arrays.copyOf(vertices, Math.max(required, vertices.length * 2));
            }
        }
    }
}
