package club.heiqi.qz_architect.client.appearance;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.IIcon;

import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;

/** 已提取的独立外观字段生成原版方块实体的静态四边形，世界与 TileEntity 生命周期归宿主。 */
@SideOnly(Side.CLIENT)
final class VanillaTileGhostModels {

    private static final int[] OFFSET_X = { 0, 0, 0, 0, -1, 1 };
    private static final int[] OFFSET_Y = { -1, 1, 0, 0, 0, 0 };
    private static final int[] OFFSET_Z = { 0, 0, -1, 1, 0, 0 };
    private static final int[] SHADE = { 0x808080, 0xFFFFFF, 0xCCCCCC, 0xCCCCCC, 0x999999, 0x999999 };
    private static final String[] SKULL_TEXTURES = { "minecraft:textures/entity/skeleton/skeleton.png",
        "minecraft:textures/entity/skeleton/wither_skeleton.png", "minecraft:textures/entity/zombie/zombie.png",
        "minecraft:textures/entity/steve.png", "minecraft:textures/entity/creeper/creeper.png" };

    private VanillaTileGhostModels() {}

    enum Model {

        CHEST,
        SIGN,
        SKULL,
        ENCHANTING_TABLE,
        END_PORTAL,
        MOVING_PISTON;

        boolean append(ModelContext context, AppearanceMesh.Builder output, BlockAccess access, Block block,
            int metadata, CarriedGhostModel carriedModels) {
            AppearanceMesh.Builder model = AppearanceMesh.builder();
            switch (this) {
                case CHEST:
                    appendChest(context, model, access, block, metadata);
                    break;
                case SIGN:
                    appendSign(context, model, block, metadata);
                    break;
                case SKULL:
                    appendSkull(context, model, access, metadata);
                    break;
                case ENCHANTING_TABLE:
                    // 附魔台沿用 renderType 0，完整模型由底座与悬浮书共同组成。
                    VanillaGhostGeometry.box(context, model, block, metadata, 0, 0, 0, 1, 0.75, 1);
                    appendBook(context, model);
                    break;
                case END_PORTAL:
                    appendEndPortal(context, model);
                    break;
                case MOVING_PISTON:
                    if (!appendMovingPiston(context, model, access, carriedModels)) return false;
                    break;
                default:
                    throw new IllegalStateException("Unknown tile ghost model");
            }
            output.append(model.build());
            return true;
        }
    }

    static Model select(Block block) {
        if (block == Blocks.chest || block == Blocks.trapped_chest || block == Blocks.ender_chest) return Model.CHEST;
        if (block == Blocks.standing_sign || block == Blocks.wall_sign) return Model.SIGN;
        if (block == Blocks.skull) return Model.SKULL;
        if (block == Blocks.enchanting_table) return Model.ENCHANTING_TABLE;
        if (block == Blocks.end_portal) return Model.END_PORTAL;
        if (block == Blocks.piston_extension) return Model.MOVING_PISTON;
        return null;
    }

    private static void appendEndPortal(ModelContext context, AppearanceMesh.Builder output) {
        // 蓝图缓存使用固定星空平面，相机相关投影动画归宿主运行状态。
        VanillaGhostGeometry.quad(
            context,
            output,
            VanillaGhostTextures.icon("minecraft:textures/entity/end_portal.png"),
            new double[][] { { 0, 0.75, 0 }, { 0, 0.75, 1 }, { 1, 0.75, 1 }, { 1, 0.75, 0 } },
            new double[][] { { 0, 0 }, { 0, 1 }, { 1, 1 }, { 1, 0 } },
            0x649BB8,
            true);
    }

    private static void appendChest(ModelContext context, AppearanceMesh.Builder output, BlockAccess access,
        Block block, int metadata) {
        int turns = horizontalTurns(metadata);
        int[] widthX = { 1, 0, -1, 0 };
        int[] widthZ = { 0, 1, 0, -1 };
        int x = Math.toIntExact(context.getLocalX());
        int y = Math.toIntExact(context.getLocalY());
        int z = Math.toIntExact(context.getLocalZ());
        int dx = widthX[turns], dz = widthZ[turns];
        boolean previous = block != Blocks.ender_chest && access.getBlock(x - dx, y, z - dz) == block;
        boolean next = block != Blocks.ender_chest && access.getBlock(x + dx, y, z + dz) == block;
        if (previous && next) throw new IllegalArgumentException("原版箱子邻域不能同时连接两个同轴箱子");
        boolean large = previous || next;
        String name = block == Blocks.ender_chest ? "ender" : block == Blocks.trapped_chest ? "trapped" : "normal";
        IIcon texture = VanillaGhostTextures
            .icon("minecraft:textures/entity/chest/" + name + (large ? "_double" : "") + ".png");
        int textureWidth = large ? 128 : 64;
        int width = large ? 30 : 14;
        double origin = previous ? -1 : 0;
        double minX = origin + 1.0 / 16;
        double maxX = origin + (width + 1.0) / 16;
        AppearanceMesh.Builder canonical = AppearanceMesh.builder();
        // 闭合姿态分开保留底座、盖与锁扣；双箱按当前成员裁切，各格提交自身几何。
        textureBox(
            context,
            canonical,
            texture,
            textureWidth,
            64,
            0,
            19,
            width,
            10,
            14,
            new double[] { minX, 0, 1.0 / 16, maxX, 10.0 / 16, 15.0 / 16 },
            0,
            1);
        textureBox(
            context,
            canonical,
            texture,
            textureWidth,
            64,
            0,
            0,
            width,
            5,
            14,
            new double[] { minX, 9.0 / 16, 1.0 / 16, maxX, 14.0 / 16, 15.0 / 16 },
            0,
            1);
        double center = origin + (large ? 1 : 0.5);
        textureBox(
            context,
            canonical,
            texture,
            textureWidth,
            64,
            0,
            0,
            2,
            4,
            1,
            new double[] { center - 1.0 / 16, 7.0 / 16, 15.0 / 16, center + 1.0 / 16, 11.0 / 16, 1 },
            0,
            1);
        VanillaGhostGeometry.rotateY(context, output, canonical.build(), turns);
    }

    private static void appendSign(ModelContext context, AppearanceMesh.Builder output, Block block, int metadata) {
        boolean standing = block == Blocks.standing_sign;
        if (standing && (metadata < 0 || metadata > 15)) throw new IllegalArgumentException("告示牌旋转超出 0..15");
        double yaw = standing ? metadata * Math.PI / 8 : horizontalTurns(metadata) * Math.PI / 2;
        IIcon texture = VanillaGhostTextures.icon("minecraft:textures/entity/sign.png");
        double centerY = standing ? 0.5 : 0.5 - 5.0 / 16;
        double centerZ = standing ? 0.5 : 0.5 - 7.0 / 16;
        AppearanceMesh.Builder canonical = AppearanceMesh.builder();
        // 告示牌几何范围限于板、杆与真实放置方向。
        textureBox(
            context,
            canonical,
            texture,
            64,
            32,
            0,
            0,
            24,
            12,
            2,
            new double[] { 0, centerY + 2.0 / 24, centerZ - 1.0 / 24, 1, centerY + 14.0 / 24, centerZ + 1.0 / 24 },
            Double.NEGATIVE_INFINITY,
            Double.POSITIVE_INFINITY);
        if (standing) textureBox(
            context,
            canonical,
            texture,
            64,
            32,
            0,
            14,
            2,
            14,
            2,
            new double[] { 0.5 - 1.0 / 24, 0, 0.5 - 1.0 / 24, 0.5 + 1.0 / 24, 0.5 + 2.0 / 24, 0.5 + 1.0 / 24 },
            Double.NEGATIVE_INFINITY,
            Double.POSITIVE_INFINITY);
        appendYaw(context, output, canonical.build(), yaw, 0, 0, 0);
    }

    private static void appendSkull(ModelContext context, AppearanceMesh.Builder output, BlockAccess access,
        int metadata) {
        NBTTagCompound fields = componentFields(context, access, "Skull");
        if (!fields.hasKey("SkullType", 1) || !fields.hasKey("Rot", 1)) {
            throw new IllegalArgumentException("头颅组件缺少 SkullType 或 Rot");
        }
        int type = fields.getByte("SkullType") & 255;
        int rotation = fields.getByte("Rot") & 255;
        if (type >= SKULL_TEXTURES.length || rotation > 15) throw new IllegalArgumentException("头颅种类或旋转无效");
        int side = metadata & 7;
        double yaw = rotation * Math.PI / 8;
        double offsetX = 0, offsetY = 0, offsetZ = 0;
        if (side != 1) {
            offsetY = 0.25;
            switch (side) {
                case 2:
                    offsetZ = 0.24;
                    break;
                case 3:
                    offsetZ = -0.24;
                    yaw = Math.PI;
                    break;
                case 4:
                    offsetX = 0.24;
                    yaw = Math.PI * 1.5;
                    break;
                case 5:
                    offsetX = -0.24;
                    yaw = Math.PI * 0.5;
                    break;
                default:
                    throw new IllegalArgumentException("头颅附着面必须为 1..5");
            }
        }
        // 玩家头固定采用原版 Steve 静态资源，外部皮肤与认证归宿主管理。
        IIcon texture = VanillaGhostTextures.icon(SKULL_TEXTURES[type]);
        AppearanceMesh.Builder head = AppearanceMesh.builder();
        textureBox(
            context,
            head,
            texture,
            64,
            type == 2 ? 64 : 32,
            0,
            0,
            8,
            8,
            8,
            new double[] { 0.25, 0, 0.25, 0.75, 0.5, 0.75 },
            Double.NEGATIVE_INFINITY,
            Double.POSITIVE_INFINITY);
        // 贴图盒的正面朝 +Z，原版头颅的零旋转正面朝 -Z。
        appendYaw(context, output, head.build(), yaw + Math.PI, offsetX, offsetY, offsetZ);
    }

    private static boolean appendMovingPiston(ModelContext context, AppearanceMesh.Builder output, BlockAccess access,
        CarriedGhostModel carriedModels) {
        NBTTagCompound fields = componentFields(context, access, "Piston");
        if (!fields.hasKey("blockId", 3) || !fields.hasKey("blockData", 3)
            || !fields.hasKey("facing", 3)
            || !fields.hasKey("progress", 5)
            || !fields.hasKey("extending", 1)) {
            throw new IllegalArgumentException("移动活塞组件缺少搬运方块、方向或进度");
        }
        int blockId = fields.getInteger("blockId");
        int metadata = fields.getInteger("blockData");
        int side = fields.getInteger("facing");
        float progress = fields.getFloat("progress");
        if (blockId <= 0 || metadata < 0
            || metadata > 15
            || side < 0
            || side > 5
            || !Float.isFinite(progress)
            || progress < 0
            || progress > 1) {
            throw new IllegalArgumentException("移动活塞组件的方块、metadata、方向或进度无效");
        }
        Block carried = Block.getBlockById(blockId);
        if (carried == null || carried == Blocks.air || carried == Blocks.piston_extension) {
            throw new IllegalArgumentException("移动活塞搬运方块为空或递归移动活塞");
        }
        // 持久字段提供搬运模型与进度，shouldHeadBeRendered 归宿主瞬时运动状态。
        AppearanceMesh.Builder moving = AppearanceMesh.builder();
        if (!carriedModels.append(context, moving, carried, metadata)) return false;
        // 来源进度为 1 时返回空网格，沿用原版结束阶段的显示规则。
        if (progress == 1) return true;
        double offset = fields.getBoolean("extending") ? progress - 1.0 : 1.0 - progress;
        appendYaw(
            context,
            output,
            moving.build(),
            0,
            offset * OFFSET_X[side],
            offset * OFFSET_Y[side],
            offset * OFFSET_Z[side]);
        return true;
    }

    private static NBTTagCompound componentFields(ModelContext context, BlockAccess access, String entityId) {
        NBTTagCompound fields = access.fields(
            Math.toIntExact(context.getLocalX()),
            Math.toIntExact(context.getLocalY()),
            Math.toIntExact(context.getLocalZ()));
        if (fields == null || !entityId.equals(fields.getString("id")))
            throw new IllegalArgumentException("原版外观组件身份缺失或不匹配: " + entityId);
        return fields;
    }

    private static void appendBook(ModelContext context, AppearanceMesh.Builder output) {
        IIcon texture = VanillaGhostTextures.icon("minecraft:textures/entity/enchanting_table_book.png");
        double opening = 1.25;
        // 书封、书脊、两叠书页与两张翻页分别建模；固定姿势使缓存独立于世界时间和玩家朝向。
        bookPlane(context, output, texture, -6, 0, -5, 5, 0, 0, 6, 10, Math.PI + opening, 0, -1);
        bookPlane(context, output, texture, 0, 6, -5, 5, 16, 0, 22, 10, -opening, 0, 1);
        bookPlane(context, output, texture, -1, 1, -5, 5, 12, 0, 14, 10, Math.PI / 2, 0, 0);
        double pivot = Math.sin(opening);
        bookPages(context, output, texture, 0, -0.99, 0.01, opening, pivot);
        bookPages(context, output, texture, 12, -0.01, 0.99, -opening, pivot);
        bookPlane(context, output, texture, 0, 5, -4, 4, 24, 10, 29, 18, opening * 0.6, pivot, 0);
        bookPlane(context, output, texture, 0, 5, -4, 4, 24, 10, 29, 18, -opening * 0.6, pivot, 0);
    }

    private static void bookPages(ModelContext context, AppearanceMesh.Builder output, IIcon texture, int textureU,
        double minZ, double maxZ, double yaw, double pivotX) {
        AppearanceMesh.Builder pages = AppearanceMesh.builder();
        textureBox(
            context,
            pages,
            texture,
            64,
            32,
            textureU,
            10,
            5,
            8,
            1,
            new double[] { 0, -4.0 / 16, minZ / 16, 5.0 / 16, 4.0 / 16, maxZ / 16 },
            Double.NEGATIVE_INFINITY,
            Double.POSITIVE_INFINITY);
        appendBookPart(context, output, pages.build(), yaw, pivotX, 0);
    }

    private static void bookPlane(ModelContext context, AppearanceMesh.Builder output, IIcon texture, double minX,
        double maxX, double minY, double maxY, double minU, double minV, double maxU, double maxV, double yaw,
        double pivotX, double pivotZ) {
        AppearanceMesh.Builder plane = AppearanceMesh.builder();
        VanillaGhostGeometry.quad(
            context,
            plane,
            texture,
            new double[][] { { minX / 16, minY / 16, 0 }, { maxX / 16, minY / 16, 0 }, { maxX / 16, maxY / 16, 0 },
                { minX / 16, maxY / 16, 0 } },
            new double[][] { { minU / 64, maxV / 32 }, { maxU / 64, maxV / 32 }, { maxU / 64, minV / 32 },
                { minU / 64, minV / 32 } },
            0xFFFFFF,
            true);
        appendBookPart(context, output, plane.build(), yaw, pivotX, pivotZ);
    }

    private static void appendBookPart(ModelContext context, AppearanceMesh.Builder output, AppearanceMesh part,
        double yaw, double pivotX, double pivotZ) {
        double cellX = 0L;
        double cellY = 0L;
        double cellZ = 0L;
        double cosY = Math.cos(yaw), sinY = Math.sin(yaw);
        double tilt = Math.toRadians(80);
        double cosZ = Math.cos(tilt), sinZ = Math.sin(tilt);
        for (int vertex = 0; vertex < part.getVertexCount(); vertex++) {
            double x = part.get(vertex, 0) - cellX;
            double y = part.get(vertex, 1) - cellY;
            double z = part.get(vertex, 2) - cellZ;
            double rotatedX = x * cosY + z * sinY + pivotX / 16;
            double rotatedZ = -x * sinY + z * cosY + pivotZ / 16;
            copyVertex(
                output,
                part,
                vertex,
                cellX + 0.5 + rotatedX * cosZ - y * sinZ,
                cellY + 0.85 + rotatedX * sinZ + y * cosZ,
                cellZ + 0.5 + rotatedZ);
        }
    }

    /** 贴图展开图按像素区域声明，盒体自身只由本仓四边形组成；裁切时同步插值 UV。 */
    private static void textureBox(ModelContext context, AppearanceMesh.Builder output, IIcon texture, int textureWidth,
        int textureHeight, int textureU, int textureV, int width, int height, int depth, double[] bounds,
        double clipMinX, double clipMaxX) {
        double minX = Math.max(bounds[0], clipMinX), maxX = Math.min(bounds[3], clipMaxX);
        if (minX >= maxX) return;
        double[] clipped = { minX, bounds[1], bounds[2], maxX, bounds[4], bounds[5] };
        double[][] rectangles = {
            { textureU + depth + width, textureV, textureU + depth + 2 * width, textureV + depth },
            { textureU + depth, textureV, textureU + depth + width, textureV + depth },
            { textureU + 2 * depth + width, textureV + depth, textureU + 2 * depth + 2 * width,
                textureV + depth + height },
            { textureU + depth, textureV + depth, textureU + depth + width, textureV + depth + height },
            { textureU, textureV + depth, textureU + depth, textureV + depth + height },
            { textureU + depth + width, textureV + depth, textureU + 2 * depth + width, textureV + depth + height } };
        for (int side = 0; side < 6; side++) {
            if ((side == 4 && bounds[0] < clipMinX) || (side == 5 && bounds[3] > clipMaxX)) continue;
            double[][] points = facePoints(side, clipped);
            double[][] uv = faceTextureCoordinates(side, points, bounds, rectangles, textureWidth, textureHeight);
            VanillaGhostGeometry.quad(context, output, texture, points, uv, SHADE[side], false);
        }
    }

    /** 当前面的四个顶点按原盒边界插值到实体贴图区域，保留输入顶点顺序。 */
    private static double[][] faceTextureCoordinates(int side, double[][] points, double[] bounds,
        double[][] rectangles, int textureWidth, int textureHeight) {
        double[][] uv = new double[4][2];
        double[] rectangle = rectangles[side];
        for (int vertex = 0; vertex < 4; vertex++) {
            double[] point = points[vertex];
            double u;
            if (side == 4) u = (point[2] - bounds[2]) / (bounds[5] - bounds[2]);
            else if (side == 5) u = (bounds[5] - point[2]) / (bounds[5] - bounds[2]);
            else {
                u = (point[0] - bounds[0]) / (bounds[3] - bounds[0]);
                if (side == 2) u = 1 - u;
            }
            double v = side < 2 ? (bounds[5] - point[2]) / (bounds[5] - bounds[2])
                : (bounds[4] - point[1]) / (bounds[4] - bounds[1]);
            uv[vertex][0] = (rectangle[0] + u * (rectangle[2] - rectangle[0])) / textureWidth;
            uv[vertex][1] = (rectangle[1] + v * (rectangle[3] - rectangle[1])) / textureHeight;
        }
        return uv;
    }

    private static double[][] facePoints(int side, double[] b) {
        double x0 = b[0], y0 = b[1], z0 = b[2], x1 = b[3], y1 = b[4], z1 = b[5];
        switch (side) {
            case 0:
                return new double[][] { { x0, y0, z0 }, { x1, y0, z0 }, { x1, y0, z1 }, { x0, y0, z1 } };
            case 1:
                return new double[][] { { x0, y1, z1 }, { x1, y1, z1 }, { x1, y1, z0 }, { x0, y1, z0 } };
            case 2:
                return new double[][] { { x1, y0, z0 }, { x0, y0, z0 }, { x0, y1, z0 }, { x1, y1, z0 } };
            case 3:
                return new double[][] { { x0, y0, z1 }, { x1, y0, z1 }, { x1, y1, z1 }, { x0, y1, z1 } };
            case 4:
                return new double[][] { { x0, y0, z0 }, { x0, y0, z1 }, { x0, y1, z1 }, { x0, y1, z0 } };
            default:
                return new double[][] { { x1, y0, z1 }, { x1, y0, z0 }, { x1, y1, z0 }, { x1, y1, z1 } };
        }
    }

    private static int horizontalTurns(int metadata) {
        switch (metadata) {
            case 3:
                return 0;
            case 4:
                return 1;
            case 2:
                return 2;
            case 5:
                return 3;
            default:
                throw new IllegalArgumentException("水平实体方块方向必须为 metadata 2..5");
        }
    }

    private static void appendYaw(ModelContext context, AppearanceMesh.Builder output, AppearanceMesh mesh, double yaw,
        double offsetX, double offsetY, double offsetZ) {
        double originX = (0L) + 0.5;
        double originZ = (0L) + 0.5;
        double cos = Math.cos(yaw), sin = Math.sin(yaw);
        for (int vertex = 0; vertex < mesh.getVertexCount(); vertex++) {
            double x = mesh.get(vertex, 0) - originX;
            double z = mesh.get(vertex, 2) - originZ;
            copyVertex(
                output,
                mesh,
                vertex,
                originX + x * cos - z * sin + offsetX,
                mesh.get(vertex, 1) + offsetY,
                originZ + x * sin + z * cos + offsetZ);
        }
    }

    private static void copyVertex(AppearanceMesh.Builder output, AppearanceMesh mesh, int vertex, double x, double y,
        double z) {
        output.vertex(
            (float) x,
            (float) y,
            (float) z,
            mesh.get(vertex, 3),
            mesh.get(vertex, 4),
            mesh.get(vertex, 5),
            mesh.get(vertex, 6),
            mesh.get(vertex, 7),
            mesh.get(vertex, 8));
    }
}
