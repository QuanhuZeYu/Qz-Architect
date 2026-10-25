package club.heiqi.qz_architect.client.render;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL20;

import club.heiqi.qz_architect.blueprint.ghost.TargetRenderState;
import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;
import net.minecraft.client.resources.IResource;
import net.minecraft.client.resources.IResourceManager;
import net.minecraft.util.ResourceLocation;

/** 管理 placement ghost 的 GLSL 1.20 program；编译失败时保持固定管线可用。 */
@SideOnly(Side.CLIENT)
public final class PlacementGhostShader {

    private static final ResourceLocation VERTEX_RESOURCE =
        new ResourceLocation("qz_architect", "shaders/placement_ghost.vert");
    private static final ResourceLocation FRAGMENT_RESOURCE =
        new ResourceLocation("qz_architect", "shaders/placement_ghost.frag");

    private final int program;
    private final int atlas;
    private final int cellOrigin;
    private final int scanOrigin;
    private final int scanAxis;
    private final int scanBand;
    private final int scanStrength;
    private final int stateTint;
    private final int globalOpacity;
    private final int scanColor;
    private Throwable failure;
    private boolean disabled;
    private boolean disposed;

    private PlacementGhostShader(
        int program,
        int atlas,
        int cellOrigin,
        int scanOrigin,
        int scanAxis,
        int scanBand,
        int scanStrength,
        int stateTint,
        int globalOpacity,
        int scanColor) {
        this.program = program;
        this.atlas = atlas;
        this.cellOrigin = cellOrigin;
        this.scanOrigin = scanOrigin;
        this.scanAxis = scanAxis;
        this.scanBand = scanBand;
        this.scanStrength = scanStrength;
        this.stateTint = stateTint;
        this.globalOpacity = globalOpacity;
        this.scanColor = scanColor;
    }

    private PlacementGhostShader(Throwable failure) {
        this(0, -1, -1, -1, -1, -1, -1, -1, -1, -1);
        this.failure = failure;
    }

    public static PlacementGhostShader compile(IResourceManager resources) {
        if (resources == null) {
            return disabled(new IllegalArgumentException("Shader resource manager is null"));
        }
        int vertexShader = 0;
        int fragmentShader = 0;
        int program = 0;
        try {
            String vertexSource = read(resources.getResource(VERTEX_RESOURCE));
            String fragmentSource = read(resources.getResource(FRAGMENT_RESOURCE));
            vertexShader = compileShader(GL20.GL_VERTEX_SHADER, vertexSource);
            fragmentShader = compileShader(GL20.GL_FRAGMENT_SHADER, fragmentSource);
            program = GL20.glCreateProgram();
            if (program == 0) {
                throw new IllegalStateException("OpenGL could not allocate the ghost shader program");
            }
            GL20.glAttachShader(program, vertexShader);
            GL20.glAttachShader(program, fragmentShader);
            GL20.glLinkProgram(program);
            if (GL20.glGetProgrami(program, GL20.GL_LINK_STATUS) == GL11_FALSE) {
                throw new IllegalStateException("Ghost shader link failed: " + GL20.glGetProgramInfoLog(program, 4096));
            }
            PlacementGhostShader shader = new PlacementGhostShader(
                program,
                requireUniform(program, "uAtlas"),
                requireUniform(program, "uCellOrigin"),
                requireUniform(program, "uScanOrigin"),
                requireUniform(program, "uScanAxis"),
                requireUniform(program, "uScanBand"),
                requireUniform(program, "uScanStrength"),
                requireUniform(program, "uStateTint"),
                requireUniform(program, "uGlobalOpacity"),
                requireUniform(program, "uScanColor"));
            GL20.glDeleteShader(vertexShader);
            GL20.glDeleteShader(fragmentShader);
            return shader;
        } catch (Exception failure) {
            deleteProgram(program);
            deleteShader(vertexShader);
            deleteShader(fragmentShader);
            return disabled(failure);
        } catch (LinkageError failure) {
            deleteProgram(program);
            deleteShader(vertexShader);
            deleteShader(fragmentShader);
            return disabled(failure);
        }
    }

    public static PlacementGhostShader disabled(Throwable failure) {
        return new PlacementGhostShader(failure == null
            ? new IllegalStateException("Ghost shader is disabled") : failure);
    }

    public boolean isUsable() {
        return program != 0 && !disabled;
    }

    public Throwable failure() {
        return failure;
    }

    public void bind() {
        if (isUsable()) {
            GL20.glUseProgram(program);
        }
    }

    public void unbind() {
        // 禁用只阻止再次使用，失败 program 仍可能绑定；降级前必须能解绑。
        if (program != 0) {
            GL20.glUseProgram(0);
        }
    }

    public void setAtlasUnit(int textureUnit) {
        if (isUsable()) GL20.glUniform1i(atlas, textureUnit);
    }

    public void setCellOrigin(float x, float y, float z) {
        if (isUsable()) GL20.glUniform3f(cellOrigin, x, y, z);
    }

    public void setScanOrigin(float x, float y, float z) {
        if (isUsable()) GL20.glUniform3f(scanOrigin, x, y, z);
    }

    public void setScanAxis(float x, float y, float z) {
        if (isUsable()) GL20.glUniform3f(scanAxis, x, y, z);
    }

    public void setScanBand(float band) {
        if (isUsable()) GL20.glUniform1f(scanBand, band);
    }

    public void setScanStrength(float strength) {
        if (isUsable()) GL20.glUniform1f(scanStrength, strength);
    }

    public void setStateTint(float red, float green, float blue, float alpha) {
        if (isUsable()) GL20.glUniform4f(stateTint, red, green, blue, alpha);
    }

    public void setGlobalOpacity(float opacity) {
        if (isUsable()) GL20.glUniform1f(globalOpacity, opacity);
    }

    public void setScanColor(float red, float green, float blue, float alpha) {
        if (isUsable()) GL20.glUniform4f(scanColor, red, green, blue, alpha);
    }

    /** 根据权威逐格分类设置统一 tint；模型/marker 后端仍可在 shader 失败时降级。 */
    public void setTargetState(TargetRenderState state) {
        if (state == null) { return; }
        switch (state) {
            case MISSING:
                setStateTint(1.0F, 0.42F, 0.18F, 0.78F);
                break;
            case CONTENT_PENDING:
                setStateTint(0.30F, 0.82F, 1.0F, 0.64F);
                break;
            case UNOBSERVED:
                setStateTint(1.0F, 0.88F, 0.28F, 0.52F);
                break;
            case UNSUPPORTED:
                setStateTint(0.92F, 0.32F, 1.0F, 0.72F);
                break;
            case SATISFIED:
            case IGNORED:
                setStateTint(0.0F, 0.0F, 0.0F, 0.0F);
                break;
            default:
                throw new IllegalStateException("Unknown target render state");
        }
    }

    /** 禁用当前 program，让 renderer 在本帧改用 fixed-function。 */
    public void disable(Throwable failure) {
        disabled = true;
        this.failure = failure;
    }

    public void dispose() {
        if (disposed) {
            return;
        }
        disabled = true;
        if (program != 0) {
            // 删除仍绑定的 program 只会延迟释放；失败时保留可重试状态。
            if (GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM) == program) {
                GL20.glUseProgram(0);
            }
            GL20.glDeleteProgram(program);
        }
        disposed = true;
    }

    private static int compileShader(int type, String source) {
        int shader = GL20.glCreateShader(type);
        if (shader == 0) throw new IllegalStateException("OpenGL could not allocate a ghost shader");
        boolean transferred = false;
        try {
            GL20.glShaderSource(shader, source);
            GL20.glCompileShader(shader);
            if (GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) == GL11_FALSE) {
                throw new IllegalStateException("Ghost shader compile failed: " + GL20.glGetShaderInfoLog(shader, 4096));
            }
            transferred = true;
            return shader;
        } finally {
            // 返回前句柄仍归本方法；编译失败时外层赋值尚未发生，必须在这里释放。
            if (!transferred) deleteShader(shader);
        }
    }

    private static int requireUniform(int program, String name) {
        int location = GL20.glGetUniformLocation(program, name);
        if (location < 0) throw new IllegalStateException("Ghost shader uniform is missing: " + name);
        return location;
    }

    private static String read(IResource resource) throws IOException {
        InputStream stream = resource.getInputStream();
        try {
            BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) result.append(line).append('\n');
            return result.toString();
        } finally {
            stream.close();
        }
    }


    private static void deleteProgram(int program) {
        if (program != 0) GL20.glDeleteProgram(program);
    }

    private static void deleteShader(int shader) {
        if (shader != 0) GL20.glDeleteShader(shader);
    }

    private static final int GL11_FALSE = 0;
}
