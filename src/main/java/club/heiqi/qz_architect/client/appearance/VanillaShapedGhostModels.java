package club.heiqi.qz_architect.client.appearance;

import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;
import net.minecraft.block.Block;
import net.minecraft.block.BlockStairs;
import net.minecraft.client.Minecraft;
import net.minecraft.init.Blocks;
import net.minecraft.util.IIcon;

/** 原版门与楼梯模型，读取公开方块状态并输出自有四边形。 */
@SideOnly(Side.CLIENT)
final class VanillaShapedGhostModels {

    // 全息不透明度由绘制阶段统一调制；几何缓存只保存模型自身的 alpha。
    private static final float GHOST_ALPHA = 1.0F;
    private static final int[] OFFSET_X = { 0, 0, 0, 0, -1, 1 };
    private static final int[] OFFSET_Y = { -1, 1, 0, 0, 0, 0 };
    private static final int[] OFFSET_Z = { 0, 0, -1, 1, 0, 0 };
    private static final float[] SHADE = { 0.5F, 1.0F, 0.8F, 0.8F, 0.6F, 0.6F };

    private VanillaShapedGhostModels() {}

    enum Model {
        DOOR, STAIRS, TRAPDOOR;

        boolean append(ModelContext context, AppearanceMesh.Builder output, BlockAccess access, Block block) {
            switch (this) {
                case TRAPDOOR: return VanillaTrapdoorGhostModel.append(context, output, access, block);
                case DOOR: return appendDoor(context, output, access, block);
                case STAIRS: return appendStairs(context, output, access, (BlockStairs) block);
                default: throw new IllegalStateException("Unknown shaped ghost model");
            }
        }
    }

    static Model select(Block block) {
        // 原版身份可被模组替换为自定义渲染器；其已知状态不以动态 renderType 判成未知内容。
        if (block == Blocks.trapdoor) return Model.TRAPDOOR;
        switch (block.getRenderType()) {
            case 7: return Model.DOOR;
            case 10: return block instanceof BlockStairs ? Model.STAIRS : null;
            default: return null;
        }
    }

    static boolean appendDoor(
        ModelContext context,
        AppearanceMesh.Builder output,
        BlockAccess access,
        Block door) {
        int x = Math.toIntExact(context.getLocalX());
        int y = Math.toIntExact(context.getLocalY());
        int z = Math.toIntExact(context.getLocalZ());
        int metadata = access.getBlockMetadata(x, y, z);
        boolean upper = (metadata & 8) != 0;
        int otherY = upper ? y - 1 : y + 1;
        if (access.getBlock(x, otherY, z) != door) {
            return false;
        }

        Bounds oldBounds = Bounds.copyOf(door);
        try {
            door.setBlockBoundsBasedOnState(access, x, y, z);
            Bounds bounds = Bounds.copyOf(door);
            if (!bounds.isValid()) return false;
            int cellX = 0;
            int cellY = 0;
            int cellZ = 0;
            for (int side = 0; side < 6; side++) {
                IIcon icon = door.getIcon(access, x, y, z, side);
                if (icon == null) return false;
                appendFace(output, icon, side, cellX, cellY, cellZ, bounds, SHADE[side], SHADE[side], SHADE[side], false);
            }
            return true;
        } finally {
            oldBounds.restore(door);
        }
    }

    static boolean appendStairs(
        ModelContext context,
        AppearanceMesh.Builder output,
        BlockAccess access,
        BlockStairs stairs) {
        int x = Math.toIntExact(context.getLocalX());
        int y = Math.toIntExact(context.getLocalY());
        int z = Math.toIntExact(context.getLocalZ());
        Bounds oldBounds = Bounds.copyOf(stairs);
        try {
            stairs.func_150147_e(access, x, y, z);
            if (!appendStandardCuboid(context, output, stairs, access, false)) return false;

            boolean outerCornerAllowsThird = stairs.func_150145_f(access, x, y, z);
            if (!appendStandardCuboid(context, output, stairs, access, true)) return false;
            return !outerCornerAllowsThird
                || !stairs.func_150144_g(access, x, y, z)
                || appendStandardCuboid(context, output, stairs, access, true);
        } finally {
            oldBounds.restore(stairs);
        }
    }

    private static boolean appendStandardCuboid(
        ModelContext context,
        AppearanceMesh.Builder output,
        Block block,
        BlockAccess access,
        boolean complementUv) {
        Bounds bounds = Bounds.copyOf(block);
        if (!bounds.isValid()) return false;
        int x = Math.toIntExact(context.getLocalX());
        int y = Math.toIntExact(context.getLocalY());
        int z = Math.toIntExact(context.getLocalZ());
        int color = block.colorMultiplier(access, x, y, z);
        float red = (color >> 16 & 255) / 255.0F;
        float green = (color >> 8 & 255) / 255.0F;
        float blue = (color & 255) / 255.0F;
        if (Minecraft.getMinecraft().gameSettings.anaglyph) {
            float convertedRed = (red * 30.0F + green * 59.0F + blue * 11.0F) / 100.0F;
            float convertedGreen = (red * 30.0F + green * 70.0F) / 100.0F;
            float convertedBlue = (red * 30.0F + blue * 70.0F) / 100.0F;
            red = convertedRed;
            green = convertedGreen;
            blue = convertedBlue;
        }

        int cellX = 0;
        int cellY = 0;
        int cellZ = 0;
        for (int side = 0; side < 6; side++) {
            if (!access.visible(
                block,
                x + OFFSET_X[side],
                y + OFFSET_Y[side],
                z + OFFSET_Z[side],
                side)) {
                continue;
            }
            IIcon icon = block.getIcon(access, x, y, z, side);
            if (icon == null) return false;
            float shade = SHADE[side];
            appendFace(
                output,
                icon,
                side,
                cellX,
                cellY,
                cellZ,
                bounds,
                red * shade,
                green * shade,
                blue * shade,
                complementUv && (side == 2 || side == 5));
        }
        return true;
    }

    private static void appendFace(
        AppearanceMesh.Builder output,
        IIcon icon,
        int side,
        int cellX,
        int cellY,
        int cellZ,
        Bounds bounds,
        float red,
        float green,
        float blue,
        boolean complementU) {
        double uMinPosition = side < 2 || side < 4 ? bounds.minX : bounds.minZ;
        double uMaxPosition = side < 2 || side < 4 ? bounds.maxX : bounds.maxZ;
        if (complementU) {
            double oldMin = uMinPosition;
            uMinPosition = 1.0D - uMaxPosition;
            uMaxPosition = 1.0D - oldMin;
        }
        float u0 = icon.getInterpolatedU(uMinPosition * 16.0D);
        float u1 = icon.getInterpolatedU(uMaxPosition * 16.0D);
        float v0;
        float v1;
        if (side < 2) {
            v0 = icon.getInterpolatedV(bounds.minZ * 16.0D);
            v1 = icon.getInterpolatedV(bounds.maxZ * 16.0D);
        } else {
            v0 = icon.getInterpolatedV((1.0D - bounds.maxY) * 16.0D);
            v1 = icon.getInterpolatedV((1.0D - bounds.minY) * 16.0D);
        }

        double minX = cellX + bounds.minX;
        double minY = cellY + bounds.minY;
        double minZ = cellZ + bounds.minZ;
        double maxX = cellX + bounds.maxX;
        double maxY = cellY + bounds.maxY;
        double maxZ = cellZ + bounds.maxZ;
        switch (side) {
            case 0:
                vertex(output, minX, minY, maxZ, u0, v1, red, green, blue);
                vertex(output, minX, minY, minZ, u0, v0, red, green, blue);
                vertex(output, maxX, minY, minZ, u1, v0, red, green, blue);
                vertex(output, maxX, minY, maxZ, u1, v1, red, green, blue);
                break;
            case 1:
                vertex(output, maxX, maxY, maxZ, u1, v1, red, green, blue);
                vertex(output, maxX, maxY, minZ, u1, v0, red, green, blue);
                vertex(output, minX, maxY, minZ, u0, v0, red, green, blue);
                vertex(output, minX, maxY, maxZ, u0, v1, red, green, blue);
                break;
            case 2:
                vertex(output, minX, maxY, minZ, u1, v0, red, green, blue);
                vertex(output, maxX, maxY, minZ, u0, v0, red, green, blue);
                vertex(output, maxX, minY, minZ, u0, v1, red, green, blue);
                vertex(output, minX, minY, minZ, u1, v1, red, green, blue);
                break;
            case 3:
                vertex(output, minX, maxY, maxZ, u0, v0, red, green, blue);
                vertex(output, minX, minY, maxZ, u0, v1, red, green, blue);
                vertex(output, maxX, minY, maxZ, u1, v1, red, green, blue);
                vertex(output, maxX, maxY, maxZ, u1, v0, red, green, blue);
                break;
            case 4:
                vertex(output, minX, maxY, maxZ, u1, v0, red, green, blue);
                vertex(output, minX, maxY, minZ, u0, v0, red, green, blue);
                vertex(output, minX, minY, minZ, u0, v1, red, green, blue);
                vertex(output, minX, minY, maxZ, u1, v1, red, green, blue);
                break;
            case 5:
                vertex(output, maxX, minY, maxZ, u0, v1, red, green, blue);
                vertex(output, maxX, minY, minZ, u1, v1, red, green, blue);
                vertex(output, maxX, maxY, minZ, u1, v0, red, green, blue);
                vertex(output, maxX, maxY, maxZ, u0, v0, red, green, blue);
                break;
            default:
                throw new IllegalArgumentException("Block side: " + side);
        }
    }

    private static void vertex(
        AppearanceMesh.Builder output,
        double x,
        double y,
        double z,
        float u,
        float v,
        float red,
        float green,
        float blue) {
        output.vertex((float) x, (float) y, (float) z, u, v, red, green, blue, GHOST_ALPHA);
    }

    private static final class Bounds {

        private final double minX;
        private final double minY;
        private final double minZ;
        private final double maxX;
        private final double maxY;
        private final double maxZ;

        private Bounds(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
            this.minX = minX;
            this.minY = minY;
            this.minZ = minZ;
            this.maxX = maxX;
            this.maxY = maxY;
            this.maxZ = maxZ;
        }

        private static Bounds copyOf(Block block) {
            return new Bounds(
                block.getBlockBoundsMinX(),
                block.getBlockBoundsMinY(),
                block.getBlockBoundsMinZ(),
                block.getBlockBoundsMaxX(),
                block.getBlockBoundsMaxY(),
                block.getBlockBoundsMaxZ());
        }

        private boolean isValid() {
            return finite(minX) && finite(minY) && finite(minZ)
                && finite(maxX) && finite(maxY) && finite(maxZ)
                && minX >= 0.0D && minY >= 0.0D && minZ >= 0.0D
                && maxX <= 1.0D && maxY <= 1.0D && maxZ <= 1.0D
                && minX < maxX && minY < maxY && minZ < maxZ;
        }

        private void restore(Block block) {
            block.setBlockBounds((float) minX, (float) minY, (float) minZ, (float) maxX, (float) maxY, (float) maxZ);
        }

        private static boolean finite(double value) {
            return !Double.isNaN(value) && !Double.isInfinite(value);
        }
    }
}
