package club.heiqi.qz_architect.integration.minecraft.client;

import club.heiqi.qz_architect.blueprint.interaction.ProjectionRay;
import net.minecraft.client.Minecraft;
import net.minecraft.util.MovingObjectPosition;
import net.minecraft.util.Vec3;

/** 平台仅提供视线和实体方块碰撞事实；投影目标及遮挡裁决归独立实体空间。 */
public final class ProjectionRaycast {
    private final ProjectionRay ray;
    private final double obstructionDistance;

    private ProjectionRaycast(ProjectionRay ray, double obstructionDistance) {
        this.ray = ray;
        this.obstructionDistance = obstructionDistance;
    }

    public static ProjectionRaycast capture(Minecraft minecraft, double reach) {
        // 与 Forge 玩家射线共用视点，避免本地 posY 被重复添加眼高。
        Vec3 eye = minecraft.thePlayer.getPosition(1.0f);
        Vec3 look = minecraft.thePlayer.getLookVec();
        ProjectionRay ray = new ProjectionRay(eye.xCoord, eye.yCoord, eye.zCoord,
            look.xCoord, look.yCoord, look.zCoord, reach);
        Vec3 end = Vec3.createVectorHelper(ray.xAt(reach), ray.yAt(reach), ray.zAt(reach));
        // 查询完整交互射线；不能借 objectMouseOver 的原版短触及范围判断远处是否有墙。
        // World 射线遍历会原地推进起点 Vec3；给它副本，保留 eye 作为真实距离原点。
        Vec3 traversalStart = Vec3.createVectorHelper(eye.xCoord, eye.yCoord, eye.zCoord);
        MovingObjectPosition collision = minecraft.theWorld.func_147447_a(traversalStart, end, false, true, false);
        double obstruction = collision == null || collision.hitVec == null
            ? Double.POSITIVE_INFINITY : eye.distanceTo(collision.hitVec);
        return new ProjectionRaycast(ray, obstruction);
    }

    public ProjectionRay getRay() { return ray; }
    public double getObstructionDistance() { return obstructionDistance; }
}
