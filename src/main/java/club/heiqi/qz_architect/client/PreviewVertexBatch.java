package club.heiqi.qz_architect.client;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;

/** 自有分区绘制作用域；材质和缺失标记共用程序，每个非空分区只有一次 draw。 */
final class PreviewVertexBatch {

    static final float SCAN_BAND = 1.5f;
    private int program, opacity, scanPlane;

    void run(Runnable draw) {
        ensureProgram();
        int binding = GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING);
        int elements = GL11.glGetInteger(GL15.GL_ELEMENT_ARRAY_BUFFER_BINDING);
        int texture = GL11.glGetInteger(GL13.GL_CLIENT_ACTIVE_TEXTURE);
        GL11.glPushClientAttrib(GL11.GL_CLIENT_VERTEX_ARRAY_BIT);
        try {
            int units = GL11.glGetInteger(GL13.GL_MAX_TEXTURE_UNITS);
            for (int unit = 0; unit < units; unit++) {
                GL13.glClientActiveTexture(GL13.GL_TEXTURE0 + unit);
                GL11.glDisableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
            }
            GL13.glClientActiveTexture(GL13.GL_TEXTURE0);
            GL11.glEnableClientState(GL11.GL_VERTEX_ARRAY);
            GL11.glEnableClientState(GL11.GL_COLOR_ARRAY);
            GL11.glEnableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
            GL11.glDisableClientState(GL11.GL_NORMAL_ARRAY);
            GL11.glDisableClientState(GL11.GL_INDEX_ARRAY);
            GL11.glDisableClientState(GL11.GL_EDGE_FLAG_ARRAY);
            GL20.glUseProgram(program);
            draw.run();
        } finally {
            try {
                GL11.glPopClientAttrib();
            } finally {
                GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, binding);
                GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, elements);
                GL13.glClientActiveTexture(texture);
            }
        }
    }

    void close() {
        if (program != 0) {
            GL20.glDeleteProgram(program);
            program = 0;
        }
    }

    boolean draw(PreviewSection section) {
        GL20.glUniform1f(opacity, section.opacity);
        int axis = section.scanAxis(), local = Math.abs(axis) - 1;
        float sign = axis < 0 ? -1 : 1;
        GL20.glUniform4f(
            scanPlane,
            local == 0 ? sign : 0,
            local == 1 ? sign : 0,
            local == 2 ? sign : 0,
            section.scanOffset());
        return section.draw();
    }

    private void ensureProgram() {
        if (program != 0) return;
        int vertex = 0, fragment = 0, candidate = 0;
        try {
            vertex = shader(
                GL20.GL_VERTEX_SHADER,
                "#version 120\n"
                    + "uniform vec4 scanPlane; varying vec3 uv; varying vec4 tint; varying float scanDistance; "
                    + "void main(){gl_Position=gl_ModelViewProjectionMatrix*gl_Vertex; uv=gl_MultiTexCoord0.xyz; tint=gl_Color; "
                    + "scanDistance=dot(gl_Vertex.xyz,scanPlane.xyz)+scanPlane.w;}");
            fragment = shader(
                GL20.GL_FRAGMENT_SHADER,
                "#version 120\n"
                    + "uniform sampler2D atlas; uniform float opacity; varying vec3 uv; varying vec4 tint; varying float scanDistance; "
                    + "void main(){vec4 base=(uv.z>0.5?vec4(1.0):texture2D(atlas,uv.xy))*tint; "
                    + "float highlight=1.0-smoothstep(0.0,"
                    + SCAN_BAND
                    + ",abs(scanDistance)); "
                    + "gl_FragColor=vec4(mix(base.rgb,vec3(0.3,0.9,1.0),highlight*0.75),base.a*opacity);}");
            candidate = GL20.glCreateProgram();
            GL20.glAttachShader(candidate, vertex);
            GL20.glAttachShader(candidate, fragment);
            GL20.glLinkProgram(candidate);
            if (GL20.glGetProgrami(candidate, GL20.GL_LINK_STATUS) == GL11.GL_FALSE)
                throw new IllegalStateException("预览程序链接失败：" + GL20.glGetProgramInfoLog(candidate, 8192));
            // sampler 使用默认 texture unit 0，程序初始化沿用调用方当前绑定。
            opacity = GL20.glGetUniformLocation(candidate, "opacity");
            scanPlane = GL20.glGetUniformLocation(candidate, "scanPlane");
            program = candidate;
            candidate = 0;
        } finally {
            if (vertex != 0) GL20.glDeleteShader(vertex);
            if (fragment != 0) GL20.glDeleteShader(fragment);
            if (candidate != 0) GL20.glDeleteProgram(candidate);
        }
    }

    private static int shader(int type, String source) {
        int shader = GL20.glCreateShader(type);
        GL20.glShaderSource(shader, source);
        GL20.glCompileShader(shader);
        if (GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
            String error = GL20.glGetShaderInfoLog(shader, 8192);
            GL20.glDeleteShader(shader);
            throw new IllegalStateException("预览着色器编译失败：" + error);
        }
        return shader;
    }
}
