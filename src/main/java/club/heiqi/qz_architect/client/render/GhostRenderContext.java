package club.heiqi.qz_architect.client.render;

import java.util.Objects;

import club.heiqi.qz_architect.blueprint.ghost.TargetRenderState;

import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;

/** 一帧 ghost 绘制所需的扫描和 shader 参数；固定管线使用 null shader。 */
@SideOnly(Side.CLIENT)
public final class GhostRenderContext {

    private static final GhostRenderContext FIXED_FUNCTION = new GhostRenderContext(
        null, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 1.0F, 0.75F, 0.0F, 0.10F, 0.78F, 1.0F, null);

    private final PlacementGhostShader shader;
    private final float scanOriginX;
    private final float scanOriginY;
    private final float scanOriginZ;
    private final float scanAxisX;
    private final float scanAxisY;
    private final float scanAxisZ;
    private final float scanBand;
    private final float scanStrength;
    private final float scanColorR;
    private final float scanColorG;
    private final float scanColorB;
    private final TargetRenderState targetState;

    private GhostRenderContext(
        PlacementGhostShader shader,
        float scanOriginX,
        float scanOriginY,
        float scanOriginZ,
        float scanAxisX,
        float scanAxisY,
        float scanAxisZ,
        float scanBand,
        float scanStrength,
        float scanColorR,
        float scanColorG,
        float scanColorB,
        TargetRenderState targetState) {
        this.shader = shader;
        this.scanOriginX = scanOriginX;
        this.scanOriginY = scanOriginY;
        this.scanOriginZ = scanOriginZ;
        this.scanAxisX = scanAxisX;
        this.scanAxisY = scanAxisY;
        this.scanAxisZ = scanAxisZ;
        this.scanBand = scanBand;
        this.scanStrength = scanStrength;
        this.scanColorR = scanColorR;
        this.scanColorG = scanColorG;
        this.scanColorB = scanColorB;
        this.targetState = targetState;
    }

    public static GhostRenderContext fixedFunction() {
        return FIXED_FUNCTION;
    }

    public static GhostRenderContext shader(
        PlacementGhostShader shader,
        float scanOriginX,
        float scanOriginY,
        float scanOriginZ,
        float scanAxisX,
        float scanAxisY,
        float scanAxisZ,
        float scanBand,
        float scanStrength,
        float scanColorR,
        float scanColorG,
        float scanColorB) {
        return new GhostRenderContext(
            Objects.requireNonNull(shader, "shader"),
            scanOriginX, scanOriginY, scanOriginZ,
            scanAxisX, scanAxisY, scanAxisZ,
            scanBand, scanStrength, scanColorR, scanColorG, scanColorB, null);
    }

    public PlacementGhostShader shader() {
        return shader != null && shader.isUsable() ? shader : null;
    }

    public GhostRenderContext withTargetState(TargetRenderState state) {
        return new GhostRenderContext(shader, scanOriginX, scanOriginY, scanOriginZ,
            scanAxisX, scanAxisY, scanAxisZ, scanBand, scanStrength,
            scanColorR, scanColorG, scanColorB, state);
    }

    public TargetRenderState targetState() {
        return targetState;
    }

    public float scanOriginX() { return scanOriginX; }
    public float scanOriginY() { return scanOriginY; }
    public float scanOriginZ() { return scanOriginZ; }
    public float scanAxisX() { return scanAxisX; }
    public float scanAxisY() { return scanAxisY; }
    public float scanAxisZ() { return scanAxisZ; }
    public float scanBand() { return scanBand; }
    public float scanStrength() { return scanStrength; }
    public float scanColorR() { return scanColorR; }
    public float scanColorG() { return scanColorG; }
    public float scanColorB() { return scanColorB; }
}
