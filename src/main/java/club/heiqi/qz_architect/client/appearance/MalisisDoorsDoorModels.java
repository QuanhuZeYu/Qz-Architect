/*
 * The MIT License (MIT) Copyright (c) 2014 Ordinastie
 * Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated
 * documentation files (the "Software"), to deal in the Software without restriction, including without limitation
 * the rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the Software,
 * and to permit persons to whom the Software is furnished to do so, subject to the following conditions:
 * The above copyright notice and this permission notice shall be included in all copies or substantial portions
 * of the Software. THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING
 * BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT.
 * IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY,
 * WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE
 * OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
 */
package club.heiqi.qz_architect.client.appearance;

import static club.heiqi.qz_architect.client.appearance.MalisisDoorsDoorMovement.*;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.IIcon;

/** 消费局部快照与资源缓存，模型与终态取自 MalisisDoors 1.19.11-GTNH。 */
final class MalisisDoorsDoorModels {

    private static final int[][][] CORNERS = { { { 1, 0, 0 }, { 1, 0, 1 }, { 0, 0, 1 }, { 0, 0, 0 } },
        { { 0, 1, 0 }, { 0, 1, 1 }, { 1, 1, 1 }, { 1, 1, 0 } }, { { 1, 1, 0 }, { 1, 0, 0 }, { 0, 0, 0 }, { 0, 1, 0 } },
        { { 0, 1, 1 }, { 0, 0, 1 }, { 1, 0, 1 }, { 1, 1, 1 } }, { { 0, 1, 0 }, { 0, 0, 0 }, { 0, 0, 1 }, { 0, 1, 1 } },
        { { 1, 1, 1 }, { 1, 0, 1 }, { 1, 0, 0 }, { 1, 1, 0 } } };
    private static final double[][] STANDARD_UV = { { 0, 0 }, { 0, 1 }, { 1, 1 }, { 1, 0 } };

    private MalisisDoorsDoorModels() {}

    static boolean append(MalisisDoorsModelContext c, AppearanceMesh.Builder out) {
        String id = c.identity;
        boolean vanilla = id.startsWith("minecraft:");
        if (!vanilla && !id.startsWith("malisisdoors:")) return false;
        String name = id.substring(id.indexOf(':') + 1);
        if (vanilla && !c.block.getClass()
            .getName()
            .startsWith("net.malisis.doors.")) return false;
        if (name.equals("trapdoor") || name.equals("iron_trapdoor")
            || name.equals("sliding_trapdoor")
            || name.matches("trapdoor_(acacia|birch|dark_oak|jungle|spruce)")) return trapdoor(c, out, name);
        if (name.equals("fence_gate") || name.matches("(acacia|birch|darkOak|jungle|spruce|camo)FenceGate"))
            return fenceGate(c, out);
        if (name.equals("garage_door")) return garage(c, out);
        boolean custom = name.equals("null");
        if (!(custom || name.equals("wooden_door")
            || name.equals("iron_door")
            || name.equals("saloon")
            || name.matches("door_(acacia|birch|dark_oak|jungle|spruce)")
            || name.equals("wood_sliding_door")
            || name.equals("iron_sliding_door")
            || name.equals("jail_door")
            || name.equals("shoji_door")
            || name.equals("laboratory_door")
            || name.equals("factory_door")
            || name.matches(
                "curtain_(white|orange|magenta|light_blue|yellow|lime|pink|gray|silver|cyan|purple|blue|brown|green|red|black)")))
            return false;
        int x = x(c), y = y(c), z = z(c);
        boolean top = (c.metadata & 8) != 0;
        int companionY = y + (top ? -1 : 1);
        c.requireModel(
            c.access.getBlock(x, companionY, z) == c.block
                && ((c.access.getBlockMetadata(x, companionY, z) & 8) != 0) != top);
        int bottomMeta = top ? c.access.getBlockMetadata(x, y - 1, z) : c.metadata;
        int topMeta = top ? c.metadata : c.access.getBlockMetadata(x, y + 1, z);
        int metadata = (bottomMeta & 7) | (top ? 8 : 0) | ((topMeta & 1) != 0 ? 16 : 0);
        NBTTagCompound data = top ? c.access.fields(x, y - 1, z) : c.data;
        if (data == null) data = new NBTTagCompound();
        boolean reversed = (metadata & 16) != 0;
        boolean open = opened(data, metadata);
        double[] setup = orientation(metadata & 3);
        if (data.getBoolean("centered")) setup = multiply(setup, translate(0, 0, .5 - WIDTH / 2));
        if (name.equals("saloon")) {
            // 底部实体绘制整扇 OBJ；摆动段累计角度归零，端态沿用固定 setup。
            if (top) return true;
            IIcon icon = c.icon(c.block, metadata, 2);
            if (icon == null) return false;
            AppearanceMesh mesh = c.obj("malisisdoors:models/saloon_door.obj", "Plane", icon);
            if (mesh == null) return false;
            if (reversed) setup = multiply(setup, rotate(180, 1, .5, .5, .5));
            c.transform(out, mesh, setup);
            return true;
        }
        String movement = data.getString("movement");
        if (movement.isEmpty()) movement = defaultMovement(name);
        c.requireModel(supported(movement));
        if (invisible(movement, open)) return true;
        AppearanceMesh mesh = custom ? custom(c, data, top) : panel(c, metadata);
        if (mesh == null) return false;
        if (movement.equals("curtain") && open) mesh = curtain(mesh, top, reversed);
        int half = top ? 1 : 0;
        double[] matrix = multiply(
            translate(0, -half, 0),
            multiply(setup, multiply(door(movement, open, reversed, top), translate(0, half, 0))));
        c.transform(out, mesh, matrix);
        return true;
    }

    private static String defaultMovement(String name) {
        if (name.contains("sliding_door") || name.equals("jail_door") || name.equals("shoji_door"))
            return "sliding_door";
        if (name.equals("laboratory_door")) return "sliding_up_door";
        if (name.equals("factory_door")) return "sliding_split_door";
        if (name.startsWith("curtain_")) return "curtain";
        return "rotating_door";
    }

    private static AppearanceMesh panel(MalisisDoorsModelContext c, int metadata) {
        AppearanceMesh.Builder mesh = AppearanceMesh.builder();
        // 门 renderer 按整图取样：侧面 clipped icon 已覆盖完整薄边，几何缩薄时保留该 UV 范围。
        for (int side = 0; side < 6; side++) {
            IIcon icon = c.icon(c.block, metadata, side);
            if (icon == null) return null;
            sourceFace(c, mesh, new SnapshotIcon(icon), 0xFFFFFF, side, false, side < 2 ? 1 : 0, 0, 0, 0, 1, 1, 1);
        }
        AppearanceMesh.Builder result = AppearanceMesh.builder();
        c.transform(
            result,
            mesh.build(),
            new double[] { 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, WIDTH * .995D, .5D * (1 - .995D) });
        return result.build();
    }

    private static AppearanceMesh custom(MalisisDoorsModelContext c, NBTTagCompound data, boolean top) {
        Block frame = c.material(data, "frame"), fill = c.material(data, top ? "topMaterial" : "bottomMaterial");
        if (frame == null || fill == null) return null;
        IIcon frameIcon = c.icon(frame, data.getInteger("frameMetadata"), 2);
        IIcon fillIcon = fill == Blocks.air ? null
            : c.icon(fill, data.getInteger(top ? "topMaterialMetadata" : "bottomMaterialMetadata"), 2);
        if (frameIcon == null || (fill != Blocks.air && fillIcon == null)) return null;
        AppearanceMesh.Builder mesh = AppearanceMesh.builder();
        double minZ = .5D * (1 - .995D), maxZ = .5 + (WIDTH - .5) * .995D;
        int frameColor = color(c, frame), fillColor = color(c, fill);
        boxFaces(c, mesh, frameIcon, frameColor, 63, 0, 0, minZ, .125, 1, maxZ);
        boxFaces(c, mesh, frameIcon, frameColor, 63, .875, 0, minZ, 1, 1, maxZ);
        // 横框保留上下与南北面，内嵌材料保留上与南北面，沿用源码面集合。
        boxFaces(c, mesh, frameIcon, frameColor, 15, .125, top ? .875 : 0, minZ, .875, top ? 1 : .125, maxZ);
        if (fillIcon != null) boxFaces(
            c,
            mesh,
            fillIcon,
            fillColor,
            14,
            .125,
            top ? 0 : .125,
            WIDTH * .2,
            .875,
            top ? .875 : 1,
            WIDTH * .8);
        return mesh.build();
    }

    private static int color(MalisisDoorsModelContext c, Block block) {
        return block == Blocks.grass ? 0xFFFFFF : block.colorMultiplier(c.access, x(c), y(c), z(c));
    }

    private static void boxFaces(MalisisDoorsModelContext c, AppearanceMesh.Builder out, IIcon icon, int color,
        int mask, double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        for (int side = 0; side < 6; side++) if ((mask & (1 << side)) != 0)
            sourceFace(c, out, icon, color, side, true, 0, minX, minY, minZ, maxX, maxY, maxZ);
    }

    /** 复用四边形 backend，显式解释宿主 Face 的整图/插值、NORTH/EAST 翻转和 icon 旋转。 */
    private static void sourceFace(MalisisDoorsModelContext c, AppearanceMesh.Builder out, IIcon icon, int color,
        int side, boolean interpolate, int rotation, double minX, double minY, double minZ, double maxX, double maxY,
        double maxZ) {
        double[][] points = new double[4][3], uv = new double[4][2];
        for (int i = 0; i < 4; i++) {
            int[] corner = CORNERS[side][i];
            double px = corner[0] == 0 ? minX : maxX, py = corner[1] == 0 ? minY : maxY;
            double pz = corner[2] == 0 ? minZ : maxZ;
            points[i] = new double[] { px, py, pz };
            double u = interpolate ? (side >= 4 ? pz : px) : STANDARD_UV[i][0];
            double v = interpolate ? (side < 2 ? pz : 1 - py) : STANDARD_UV[i][1];
            u = Math.max(0, Math.min(1, u));
            v = Math.max(0, Math.min(1, v));
            if (side == 2 || side == 5) u = 1 - u;
            uv[(i + rotation) % 4] = new double[] { u, v };
        }
        AppearanceMesh.Builder face = AppearanceMesh.builder();
        VanillaGhostGeometry.quad(c.context, face, icon, points, uv, color, false);
        AppearanceMesh mesh = face.build();
        float shade = VanillaGhostGeometry.shade(side);
        for (int i = 0; i < mesh.getVertexCount(); i++) out.vertex(
            mesh.get(i, 0),
            mesh.get(i, 1),
            mesh.get(i, 2),
            mesh.get(i, 3),
            mesh.get(i, 4),
            mesh.get(i, 5) * shade,
            mesh.get(i, 6) * shade,
            mesh.get(i, 7) * shade,
            mesh.get(i, 8));
    }

    private static AppearanceMesh curtain(AppearanceMesh source, boolean top, boolean reversed) {
        AppearanceMesh.Builder result = AppearanceMesh.builder();
        for (int v = 0; v < source.getVertexCount(); v++) {
            double x = source.get(v, 0), y = source.get(v, 1);
            // 顶半移动下方铰边，底半移动整条铰边；帘顶保持悬挂位置，收拢时沿用原 UV。
            if ((reversed ? x > .5 : x < .5) && (!top || y < .5)) x += reversed ? WIDTH - 1 : 1 - WIDTH;
            result.vertex(
                (float) x,
                (float) y,
                source.get(v, 2),
                source.get(v, 3),
                source.get(v, 4),
                source.get(v, 5),
                source.get(v, 6),
                source.get(v, 7),
                source.get(v, 8));
        }
        return result.build();
    }

    private static boolean trapdoor(MalisisDoorsModelContext c, AppearanceMesh.Builder out, String name) {
        boolean sliding = name.equals("sliding_trapdoor"), top = (c.metadata & 8) != 0;
        boolean open = opened(c.data, c.metadata);
        AppearanceMesh.Builder mesh = AppearanceMesh.builder();
        for (int side = 0; side < 6; side++) {
            IIcon icon = c.icon(c.block, c.metadata, side);
            if (icon == null) return false;
            sourceFace(c, mesh, icon, 0xFFFFFF, side, true, 0, 0, 0, 0, 1, sliding ? WIDTH / 2 : WIDTH, 1);
        }
        int dir = c.metadata & 3;
        double[] matrix = rotate(dir == 1 ? 180 : dir == 2 ? 90 : dir == 3 ? 270 : 0, 1, .5, .5, .5);
        if (top) matrix = multiply(matrix, translate(0, 1 - WIDTH, 0));
        if (open) matrix = multiply(
            matrix,
            sliding ? translate(0, 0, 1 - WIDTH) : rotate(top ? -90 : 90, 0, .5, WIDTH / 2, 1 - WIDTH / 2));
        c.transform(out, mesh.build(), matrix);
        return true;
    }

    private static boolean fenceGate(MalisisDoorsModelContext c, AppearanceMesh.Builder out) {
        IIcon icon = c.icon(c.block, c.metadata, 0);
        if (icon == null) return false;
        int dir = c.metadata & 3, x = x(c), y = y(c), z = z(c);
        boolean alongZ = dir == 1 || dir == 3, open = opened(c.data, c.metadata);
        int dx = alongZ ? 0 : 1, dz = alongZ ? 1 : 0;
        int partner = gateMatches(c, x + dx, y, z + dz) ? 1 : gateMatches(c, x - dx, y, z - dz) ? -1 : 0;
        boolean wall = c.access.getBlock(x + (alongZ ? 1 : 0), y, z + (alongZ ? 0 : 1)) == Blocks.cobblestone_wall
            || c.access.getBlock(x - (alongZ ? 1 : 0), y, z - (alongZ ? 0 : 1)) == Blocks.cobblestone_wall;
        int gateColor = 0xFFFFFF;
        if (c.identity.endsWith("camoFenceGate")) {
            Block first = c.access.getBlock(x + dx * (partner == 1 ? 2 : 1), y, z + dz * (partner == 1 ? 2 : 1));
            Block second = c.access.getBlock(x - dx * (partner == -1 ? 2 : 1), y, z - dz * (partner == -1 ? 2 : 1));
            int firstMeta = c.access
                .getBlockMetadata(x + dx * (partner == 1 ? 2 : 1), y, z + dz * (partner == 1 ? 2 : 1));
            int secondMeta = c.access
                .getBlockMetadata(x - dx * (partner == -1 ? 2 : 1), y, z - dz * (partner == -1 ? 2 : 1));
            int firstColor = first
                .colorMultiplier(c.access, x + dx * (partner == 1 ? 2 : 1), y, z + dz * (partner == 1 ? 2 : 1));
            int secondColor = second
                .colorMultiplier(c.access, x - dx * (partner == -1 ? 2 : 1), y, z - dz * (partner == -1 ? 2 : 1));
            if (first != Blocks.air && first == second && firstMeta == secondMeta && firstColor == secondColor) {
                icon = c.icon(first, 0, 0);
                gateColor = firstColor;
            }
        }
        AppearanceMesh.Builder right = AppearanceMesh.builder();
        boxFaces(c, right, icon, gateColor, 63, 0, .3125, .4375, .125, 1, .5625);
        boxFaces(c, right, icon, gateColor, 63, .375, .375, .4375, .5, .9375, .5625);
        boxFaces(c, right, icon, gateColor, 63, .125, .375, .4375, .375, .5625, .5625);
        boxFaces(c, right, icon, gateColor, 63, .125, .75, .4375, .375, .9375, .5625);
        AppearanceMesh rightMesh = right.build();
        double[] setup = rotate(alongZ ? 90 : 0, 1, .5, .5, .5);
        if (wall) setup = multiply(setup, translate(0, -.19D, 0));
        if (partner != 0) {
            AppearanceMesh.Builder both = AppearanceMesh.builder();
            both.append(rightMesh);
            c.transform(both, rightMesh, rotate(180, 1, .5, .5, .5));
            boolean left = alongZ ? partner > 0 : partner < 0;
            c.transform(out, both.build(), multiply(setup, gateMotion(dir, left, open)));
        } else {
            c.transform(out, rightMesh, multiply(setup, gateMotion(dir, false, open)));
            c.transform(
                out,
                rightMesh,
                multiply(setup, multiply(gateMotion(dir, true, open), rotate(180, 1, .5, .5, .5))));
        }
        return true;
    }

    private static boolean gateMatches(MalisisDoorsModelContext c, int x, int y, int z) {
        if (c.data != null && c.data.hasKey("doubleDoor") && !c.data.getBoolean("doubleDoor")) return false;
        if (c.access.getBlock(x, y, z) != c.block) return false;
        int other = c.access.getBlockMetadata(x, y, z);
        return ((other & 1) == (c.metadata & 1)) && ((other & 4) == (c.metadata & 4));
    }

    private static double[] gateMotion(int direction, boolean left, boolean open) {
        if (!open) return identity();
        double angle = (direction == 1 || direction == 3) ? -90 : 90;
        if ((direction & 2) == 0) angle = -angle;
        if (left) angle = -angle;
        return rotate(angle, 1, left ? .9375 : .0625, .5, .5);
    }

    private static boolean garage(MalisisDoorsModelContext c, AppearanceMesh.Builder out) {
        int x = x(c), y = y(c), z = z(c), dir = c.metadata & 3;
        club.heiqi.qz_architect.client.PreviewPart.Garage structure = c.access.part.garages
            .get(new club.heiqi.qz_architect.client.PreviewPart.Key(x, y, z));
        if (structure == null || structure.problem != null)
            throw new MalisisDoorsModelContext.ModelUnavailable(structure == null ? "车库门完整结构关系未知" : structure.problem);
        if (structure.top.x != x || structure.top.z != z
            || structure.bottom.x != x
            || structure.bottom.z != z
            || structure.top.y < structure.bottom.y)
            throw new MalisisDoorsModelContext.ModelUnavailable("当前宿主无法呈现车库门目标结构轴");
        int top = Math.toIntExact(structure.top.y), bottom = Math.toIntExact(structure.bottom.y);
        NBTTagCompound data = MalisisDoorsSnapshot.data(structure.data);
        int topMetadata = c.access.part.blockContent.encode(structure.topState);
        if (topMetadata < 0) throw new MalisisDoorsModelContext.ModelUnavailable("当前宿主无法呈现车库门主格状态");
        boolean open = opened(data, topMetadata);
        AppearanceMesh.Builder mesh = AppearanceMesh.builder();
        for (int side = 0; side < 6; side++) {
            IIcon icon = c.icon(c.block, (c.metadata & 7) | (y == top ? 8 : 0), side);
            if (icon == null) return false;
            AppearanceMesh.Builder face = AppearanceMesh.builder();
            sourceFace(c, face, icon, 0xFFFFFF, side, false, 0, 0, 0, 0, 1, 1, 1);
            c.transform(mesh, face.build(), new double[] { WIDTH, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0 });
        }
        double[] setup = multiply(rotate(-90 * dir, 1, .5, .5, .5), translate(.5 - WIDTH / 2, 0, 0));
        if (open) {
            double[] motion = multiply(
                translate(0, 1, 0),
                multiply(rotate(-90, 2, 0, 0, .5), translate(0, y - bottom, 0)));
            setup = multiply(translate(0, top - y, 0), multiply(setup, motion));
        }
        c.transform(out, mesh.build(), setup);
        return true;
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

    /** 宿主 getIcon 会修改共享 MalisisIcon 的 flip；每面立即冻结 UV，保持纹理独立。 */
    private static final class SnapshotIcon implements IIcon {

        private final float minU, maxU, minV, maxV;
        private final int width, height;
        private final String name;

        SnapshotIcon(IIcon source) {
            minU = source.getMinU();
            maxU = source.getMaxU();
            minV = source.getMinV();
            maxV = source.getMaxV();
            width = source.getIconWidth();
            height = source.getIconHeight();
            name = source.getIconName();
        }

        @Override
        public int getIconWidth() {
            return width;
        }

        @Override
        public int getIconHeight() {
            return height;
        }

        @Override
        public float getMinU() {
            return minU;
        }

        @Override
        public float getMaxU() {
            return maxU;
        }

        @Override
        public float getMinV() {
            return minV;
        }

        @Override
        public float getMaxV() {
            return maxV;
        }

        @Override
        public String getIconName() {
            return name;
        }

        @Override
        public float getInterpolatedU(double value) {
            return (float) (minU + (maxU - minU) * value / 16);
        }

        @Override
        public float getInterpolatedV(double value) {
            return (float) (minV + (maxV - minV) * value / 16);
        }
    }
}
