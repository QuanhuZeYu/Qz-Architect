/*
 * The MIT License (MIT) Copyright (c) 2014 Ordinastie
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */
package club.heiqi.qz_architect.client.appearance;

import net.minecraft.block.Block;
import net.minecraft.block.BlockGrass;
import net.minecraft.init.Blocks;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.IIcon;
import net.minecraftforge.common.util.ForgeDirection;

import club.heiqi.qz_architect.client.appearance.MalisisDoorsSpecialGeometry.Matrix;

/**
 * 从 MalisisDoors 1.19.11-GTNH 的特殊方块和 renderer 移植静态外观语义。
 * 几何写入自有网格，门动画按已保存状态选择端点；实时计时与现场 TE 归宿主。
 */
final class MalisisDoorsSpecialModels {

    private MalisisDoorsSpecialModels() {}

    static boolean append(MalisisDoorsModelContext c, AppearanceMesh.Builder output) {
        switch (c.identity) {
            case "malisisdoors:player_sensor":
                sensor(c, output);
                return true;
            case "malisisdoors:vanishing_block":
            case "malisisdoors:vanishing_block_diamond":
                vanishing(c, output);
                return true;
            case "malisisdoors:block_mixer":
            case "malisisdoors:door_factory":
                machine(c, output);
                return true;
            case "malisisdoors:mixed_block":
                mixed(c, output);
                return true;
            case "malisisdoors:rustyHatch":
                hatch(c, output);
                return true;
            case "malisisdoors:rustyLadder":
                ladder(c, output);
                return true;
            case "malisisdoors:carriage_door":
            case "malisisdoors:medieval_door":
                bigDoor(c, output);
                return true;
            // CollisionHelperBlock.getRenderType()=-1；只有主格绘制整扇门。
            case "malisisdoors:carriage_door_collisionHelper_CARRIAGE":
            case "malisisdoors:medieval_door_collisionHelper_MEDIEVAL":
                return true;
            case "malisisdoors:forcefieldDoor":
                forcefield(c, output);
                return true;
            default:
                return false;
        }
    }

    private static void sensor(MalisisDoorsModelContext c, AppearanceMesh.Builder out) {
        IIcon icon = c.icon("player_sensor");
        switch (c.metadata & 7) {
            case 0:
                c.box(out, icon, .375, .9375, .375, .625, 1, .625);
                break;
            case 1:
                c.box(out, icon, .375, 0, .375, .625, .0625, .625);
                break;
            case 2:
                c.box(out, icon, .125, .125, .875, .875, .25, 1);
                break;
            case 3:
                c.box(out, icon, .125, .125, 0, .875, .25, .125);
                break;
            case 4:
                c.box(out, icon, .875, .125, .125, 1, .25, .875);
                break;
            case 5:
                c.box(out, icon, 0, .125, .125, .125, .25, .875);
                break;
            default:
                throw new IllegalArgumentException("玩家传感器朝向无效: " + c.metadata);
        }
    }

    /** 两种机器的源码即六面整块，正面由 metadata 指定。 */
    private static void machine(MalisisDoorsModelContext c, AppearanceMesh.Builder out) {
        String name = c.identity.substring("malisisdoors:".length());
        int front = c.metadata == 0 ? 3 : c.metadata;
        for (int side = 0; side < 6; side++) VanillaGhostGeometry
            .face(c.context, out, c.icon(name + (side == front ? "" : "_side")), side, 0, 0, 0, 1, 1, 1);
    }

    private static void vanishing(MalisisDoorsModelContext c, AppearanceMesh.Builder out) {
        NBTTagCompound d = c.data;
        boolean transition = d.getBoolean("InTransition");
        boolean powered = d.hasKey("Powered") ? d.getBoolean("Powered") : (c.metadata & 4) != 0;
        if (powered && !transition) return;
        int frame = d.hasKey("FrameType") ? d.getInteger("FrameType") : c.metadata & 3;
        c.requireModel(frame >= 0 && frame <= 3);
        IIcon icon = c.icon("vanishing_block_" + new String[] { "wood", "iron", "gold", "diamond" }[frame]);
        AppearanceMesh.Builder source = AppearanceMesh.builder();
        Block copied = c.material("BlockID");
        boolean hasCopy = d.hasKey("BlockID") && d.getInteger("BlockID") != 0;
        if (hasCopy) {
            c.requireModel(copied != null && copied != Blocks.air && copied != c.block);
            c.requireModel(c.appendCopied(source, copied, d.getInteger("BlockMetadata")));
        } else c.box(source, icon, 0, 0, 0, 1, 1, 1);
        AppearanceMesh mesh = source.build();
        if (!transition) {
            out.append(d.getBoolean("Vibrating") ? MalisisDoorsSpecialGeometry.alpha(mesh, 200D / 255D) : mesh);
            return;
        }
        int duration = d.hasKey("Duration") ? d.getInteger("Duration") : 8;
        if (duration <= 0) throw new IllegalArgumentException("消失方块 Duration 必须为正数");
        double scale = Math.max(0, Math.min(1, (duration - (double) d.getInteger("TransitionTimer")) / duration));
        if (scale == 0) return;
        Matrix transform = new Matrix().translate(.5, .5, .5)
            .scale(hasCopy ? scale : Math.max(0, scale - .001))
            .translate(-.5, -.5, -.5);
        c.transform(out, MalisisDoorsSpecialGeometry.alpha(mesh, scale), transform.values);
        if (hasCopy && scale < 1) {
            AppearanceMesh.Builder overlay = AppearanceMesh.builder();
            for (int q = 0; q < mesh.getVertexCount(); q += 4) {
                int face = side(mesh, q);
                // 复制模型可能使用箱子等专用 sprite，覆盖材质按面几何投影，独立于 block.getIcon 的 UV。
                for (int i = 0; i < 4; i++) {
                    int v = q + i;
                    double u = face < 4 ? mesh.get(v, 0) : mesh.get(v, 2);
                    if (face == 2 || face == 5) u = 1 - u;
                    double w = face < 2 ? mesh.get(v, 2) : 1 - mesh.get(v, 1);
                    u = Math.max(0, Math.min(1, u));
                    w = Math.max(0, Math.min(1, w));
                    overlay.vertex(
                        mesh.get(v, 0),
                        mesh.get(v, 1),
                        mesh.get(v, 2),
                        icon.getInterpolatedU(u * 16),
                        icon.getInterpolatedV(w * 16),
                        mesh.get(v, 5),
                        mesh.get(v, 6),
                        mesh.get(v, 7),
                        (float) (1 - scale));
                }
            }
            c.transform(out, overlay.build(), transform.values);
        }
    }

    /** 混合块使用两组缺面的 Cube；第二层逐顶点渐变，第一层背缘微缩以分离表面。 */
    private static void mixed(MalisisDoorsModelContext c, AppearanceMesh.Builder out) {
        Block a = c.material("block1"), b = c.material("block2");
        c.requireModel(a != null && b != null && a != Blocks.air && b != Blocks.air);
        int direction = c.metadata;
        if (direction < 0 || direction > 5) throw new IllegalArgumentException("混合方块朝向无效: " + direction);
        boolean transparent = a.canRenderInPass(1) || b.canRenderInPass(1)
            || a == Blocks.glass
            || b == Blocks.glass
            || a == Blocks.leaves
            || b == Blocks.leaves
            || a == Blocks.leaves2
            || b == Blocks.leaves2;
        mixedPass(c, out, a, c.data.getInteger("metadata1"), direction ^ 1, true, transparent);
        mixedPass(c, out, b, c.data.getInteger("metadata2"), direction, false, true);
    }

    private static void mixedPass(MalisisDoorsModelContext c, AppearanceMesh.Builder out, Block block, int metadata,
        int removed, boolean shrink, boolean fade) {
        int color = block.colorMultiplier(c.access, x(c), y(c), z(c));
        float red = ((color >> 16) & 255) / 255F, green = ((color >> 8) & 255) / 255F, blue = (color & 255) / 255F;
        for (int face = 0; face < 6; face++) {
            if (face == removed) continue;
            AppearanceMesh.Builder builder = AppearanceMesh.builder();
            IIcon icon = c.icon(block, metadata, face);
            VanillaGhostGeometry.face(c.context, builder, icon, face, 0, 0, 0, 1, 1, 1);
            AppearanceMesh mesh = builder.build();
            boolean tint = !(block instanceof BlockGrass) || face == 1;
            for (int v = 0; v < 4; v++) {
                double[] p = { mesh.get(v, 0), mesh.get(v, 1), mesh.get(v, 2) };
                int axis = removed < 2 ? 1 : removed < 4 ? 2 : 0;
                boolean edge = p[axis] == (removed % 2 == 0 ? 0 : 1);
                float alpha = fade && edge ? 0 : 1;
                if (shrink && edge) for (int i = 0; i < 3; i++) if (i != axis) p[i] = .5 + (p[i] - .5) * .999;
                double u = face < 4 ? p[0] : p[2];
                if (face == 2 || face == 5) u = 1 - u;
                double w = face < 2 ? p[2] : 1 - p[1];
                out.vertex(
                    (float) p[0],
                    (float) p[1],
                    (float) p[2],
                    icon.getInterpolatedU(u * 16),
                    icon.getInterpolatedV(w * 16),
                    mesh.get(v, 5) * (tint ? red : 1),
                    mesh.get(v, 6) * (tint ? green : 1),
                    mesh.get(v, 7) * (tint ? blue : 1),
                    alpha);
            }
        }
    }

    private static void bigDoor(MalisisDoorsModelContext c, AppearanceMesh.Builder out) {
        // 副格可能保留主体身份，整门绘制按 multiBlock 原点去重。
        if (c.data.hasKey("mbOffsetX") && !origin(c.data)) return;
        Block frame = c.material("block");
        if (frame == null && !c.data.hasKey("block")) frame = Blocks.stonebrick;
        c.requireModel(frame != null && frame != Blocks.air);
        int frameMetadata = c.data.getInteger("metadata");
        IIcon base = c.icon(frame, frameMetadata, 1);
        AppearanceMesh frameMesh = c.obj("malisisdoors:models/big_door.obj", "frame", base);
        AppearanceMesh.Builder textured = AppearanceMesh.builder();
        // OBJ 的 UV 保留；框架材质的六面纹理按原模型法线选择。
        for (int q = 0; q < frameMesh.getVertexCount(); q += 4) {
            IIcon faceIcon = c.icon(frame, frameMetadata, side(frameMesh, q));
            for (int i = 0; i < 4; i++) {
                int v = q + i;
                double u = (frameMesh.get(v, 3) - base.getMinU()) / (base.getMaxU() - base.getMinU());
                double w = (frameMesh.get(v, 4) - base.getMinV()) / (base.getMaxV() - base.getMinV());
                textured.vertex(
                    frameMesh.get(v, 0),
                    frameMesh.get(v, 1),
                    frameMesh.get(v, 2),
                    faceIcon.getInterpolatedU(u * 16),
                    faceIcon.getInterpolatedV(w * 16),
                    frameMesh.get(v, 5),
                    frameMesh.get(v, 6),
                    frameMesh.get(v, 7),
                    frameMesh.get(v, 8));
            }
        }
        double facing = bigAngle(c.metadata & 3);
        c.transform(
            out,
            textured.build(),
            new Matrix().translate(.5, .5, .5)
                .rotateY(facing)
                .translate(-.5, -.5, -.5).values);
        IIcon door = c.icon(c.identity.substring("malisisdoors:".length()));
        boolean opened = opened(c.data, c.metadata);
        for (int right = 0; right < 2; right++) {
            double hinge = right == 0 ? 0 : 3;
            Matrix matrix = new Matrix().translate(.5, .5, .5)
                .rotateY(facing)
                .translate(hinge, 0, .40625)
                .rotateY(opened ? right == 0 ? 105 : -105 : 0)
                .translate(-hinge, 0, -.40625)
                .translate(-.5, -.5, -.5);
            c.transform(
                out,
                c.obj("malisisdoors:models/big_door.obj", right == 0 ? "left" : "right", door),
                matrix.values);
        }
    }

    private static void ladder(MalisisDoorsModelContext c, AppearanceMesh.Builder out) {
        double angle;
        switch (c.metadata) {
            case 2:
                angle = -90;
                break;
            case 3:
                angle = 90;
                break;
            case 5:
                angle = 180;
                break;
            default:
                angle = 0;
        }
        Matrix matrix = new Matrix().translate(.5, .5, .5)
            .rotateY(angle)
            .translate(-1, 0, 0)
            .translate(-.5, -.5, -.5);
        c.transform(
            out,
            c.obj("malisisdoors:models/rustyhatch.obj", "ladder", c.icon("rusty_hatch_handle")),
            matrix.values);
    }

    private static void hatch(MalisisDoorsModelContext c, AppearanceMesh.Builder out) {
        c.requireModel(c.data.hasKey("mbOffsetX"));
        int metadata = originMetadata(c), direction = (metadata & 3) + 2;
        boolean top = (metadata & 8) != 0;
        double angle = direction == 3 ? -90 : direction == 2 ? 90 : direction == 4 ? 180 : 0;
        if (!origin(c.data)) {
            ForgeDirection dir = ForgeDirection.getOrientation(direction);
            int dx = c.data.getInteger("mbOffsetX"), dz = c.data.getInteger("mbOffsetZ");
            if ((direction == 2 || direction == 3) && dz == 0 || (direction == 4 || direction == 5) && dx == 0) return;
            if (!c.access.isSideSolid(x(c) + dir.offsetX, y(c), z(c) + dir.offsetZ, dir.getOpposite(), false)) return;
            Matrix matrix = new Matrix().translate(.5, .5, .5)
                .translate(-dir.offsetX, top ? -1 : 0, -dir.offsetZ)
                .translate(0, top ? .875 : 0, 0)
                .rotateY(angle)
                .translate(-.5, -.5, -.5);
            c.transform(
                out,
                c.obj("malisisdoors:models/rustyhatch.obj", "ladder", c.icon("rusty_hatch_handle")),
                matrix.values);
            return;
        }
        Matrix frame = hatchSetup(top, angle);
        c.transform(
            out,
            c.obj("malisisdoors:models/rustyhatch.obj", "frame", c.icon(Blocks.furnace, 0, 1)),
            frame.translate(-.5, -.5, -.5).values);
        boolean opened = opened(c.data, metadata);
        Matrix door = hatchSetup(top, angle).translate(-.375, top ? -.375 : -.5, 0)
            .rotateZ(opened ? top ? 90 : -90 : 0)
            .translate(.375, top ? .375 : .5, 0);
        c.transform(
            out,
            c.obj("malisisdoors:models/rustyhatch.obj", "door", c.icon("rusty_hatch")),
            door.translate(-.5, -.5, -.5).values);
        // ParallelTransformation 先追加门的旋转，再追加手柄绕其自身轴的 400 度旋转。
        Matrix handle = hatchSetup(top, angle).translate(-.375, top ? -.375 : -.5, 0)
            .rotateZ(opened ? top ? 90 : -90 : 0)
            .translate(.375, top ? .375 : .5, 0)
            .translate(.5, 0, .5)
            .rotateY(opened ? 400 : 0)
            .translate(-.5, 0, -.5)
            .translate(-.5, -.5, -.5);
        c.transform(
            out,
            c.obj("malisisdoors:models/rustyhatch.obj", "handle", c.icon("rusty_hatch_handle")),
            handle.values);
    }

    private static Matrix hatchSetup(boolean top, double angle) {
        return new Matrix().translate(.5, .5, .5)
            .translate(0, top ? .875 : 0, 0)
            .rotateY(angle);
    }

    private static void forcefield(MalisisDoorsModelContext c, AppearanceMesh.Builder out) {
        c.requireModel(c.data.hasKey("mbOffsetX"));
        int metadata = originMetadata(c);
        if ((metadata & 4) != 0) return;
        double[] min = { c.data.getDouble("mbMinX"), c.data.getDouble("mbMinY"), c.data.getDouble("mbMinZ") };
        double[] max = { c.data.getDouble("mbMaxX"), c.data.getDouble("mbMaxY"), c.data.getDouble("mbMaxZ") };
        int direction = c.data.getInteger("mbDirection");
        if (direction == 4 || direction == 5) {
            double t = min[0];
            min[0] = min[2];
            min[2] = t;
            t = max[0];
            max[0] = max[2];
            max[2] = t;
        }
        double shiftX = 1 - max[0] - min[0], shiftZ = 1 - max[2] - min[2];
        if (direction == 3 || direction == 4) {
            min[0] += shiftX;
            max[0] += shiftX;
        }
        if (direction == 2 || direction == 4) {
            min[2] += shiftZ;
            max[2] += shiftZ;
        }
        for (int i = 0; i < 3; i++) if (!Double.isFinite(min[i]) || !Double.isFinite(max[i]) || max[i] - min[i] < 1)
            throw new IllegalArgumentException("力场多格边界无效");
        int axis = max[1] - min[1] == 1 ? 1 : max[0] - min[0] == 1 ? 0 : max[2] - min[2] == 1 ? 2 : -1;
        if (axis < 0) throw new IllegalArgumentException("力场必须有单格厚度的平面");
        double[] offset = { c.data.getInteger("mbOffsetX"), c.data.getInteger("mbOffsetY"),
            c.data.getInteger("mbOffsetZ") };
        double fixed = min[axis] + .5 + offset[axis];
        if (fixed < 0 || fixed > 1) return;
        int uAxis = axis == 0 ? 2 : 0, vAxis = axis == 1 ? 2 : 1;
        double u0 = Math.max(0, min[uAxis] + offset[uAxis]), u1 = Math.min(1, max[uAxis] + offset[uAxis]);
        double v0 = Math.max(0, min[vAxis] + offset[vAxis]), v1 = Math.min(1, max[vAxis] + offset[vAxis]);
        if (u1 <= u0 || v1 <= v0) return;
        MalisisDoorsSpecialGeometry.forcefield(
            out,
            c.icon("forcefield/forcefield00"),
            axis,
            fixed,
            u0,
            v0,
            u1,
            v1,
            (u0 - offset[uAxis] - min[uAxis]) / 3,
            (v0 - offset[vAxis] - min[vAxis]) / 3,
            (u1 - offset[uAxis] - min[uAxis]) / 3,
            (v1 - offset[vAxis] - min[vAxis]) / 3,
            axis == 1 && max[2] - min[2] > max[0] - min[0]);
    }

    private static int originMetadata(MalisisDoorsModelContext c) {
        if (origin(c.data)) return c.metadata;
        int ox = Math.addExact(x(c), c.data.getInteger("mbOffsetX"));
        int oy = Math.addExact(y(c), c.data.getInteger("mbOffsetY"));
        int oz = Math.addExact(z(c), c.data.getInteger("mbOffsetZ"));
        c.requireModel(c.access.getBlock(ox, oy, oz) == c.block);
        return c.access.getBlockMetadata(ox, oy, oz);
    }

    private static boolean origin(NBTTagCompound d) {
        return d.getInteger("mbOffsetX") == 0 && d.getInteger("mbOffsetY") == 0 && d.getInteger("mbOffsetZ") == 0;
    }

    private static boolean opened(NBTTagCompound d, int metadata) {
        if (!d.hasKey("state")) return (metadata & 4) != 0;
        int state = d.getInteger("state");
        if (state < 0 || state > 3) throw new IllegalArgumentException("门保存状态无效: " + state);
        // 动画相位归宿主运行状态，OPENING/CLOSING 按保存状态选择运动目标端点。
        return state == 2 || state == 3;
    }

    private static double bigAngle(int direction) {
        return direction == 0 ? 90 : direction == 2 ? -90 : direction == 3 ? 180 : 0;
    }

    private static int side(AppearanceMesh mesh, int q) {
        double ax = mesh.get(q + 1, 0) - mesh.get(q, 0), ay = mesh.get(q + 1, 1) - mesh.get(q, 1),
            az = mesh.get(q + 1, 2) - mesh.get(q, 2);
        double bx = mesh.get(q + 2, 0) - mesh.get(q, 0), by = mesh.get(q + 2, 1) - mesh.get(q, 1),
            bz = mesh.get(q + 2, 2) - mesh.get(q, 2);
        double nx = ay * bz - az * by, ny = az * bx - ax * bz, nz = ax * by - ay * bx;
        if (Math.abs(ny) >= Math.abs(nx) && Math.abs(ny) >= Math.abs(nz)) return ny < 0 ? 0 : 1;
        if (Math.abs(nz) >= Math.abs(nx)) return nz < 0 ? 2 : 3;
        return nx < 0 ? 4 : 5;
    }

    private static int x(MalisisDoorsModelContext c) {
        return Math.toIntExact(c.context.getLocalX());
    }

    private static int y(MalisisDoorsModelContext c) {
        return Math.toIntExact(c.context.getLocalY());
    }

    private static int z(MalisisDoorsModelContext c) {
        return Math.toIntExact(c.context.getLocalZ());
    }
}
