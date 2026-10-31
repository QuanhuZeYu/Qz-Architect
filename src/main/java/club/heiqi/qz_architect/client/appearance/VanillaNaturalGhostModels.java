package club.heiqi.qz_architect.client.appearance;

import net.minecraft.block.Block;
import net.minecraft.block.BlockCocoa;
import net.minecraft.block.BlockLiquid;
import net.minecraft.block.BlockStem;
import net.minecraft.block.material.Material;
import net.minecraft.init.Blocks;
import net.minecraft.util.Direction;
import net.minecraft.util.IIcon;
import net.minecraftforge.common.util.ForgeDirection;

import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;

/** 原版火焰、流体和特殊植物的纯网格贡献者，只读取蓝图邻域。 */
@SideOnly(Side.CLIENT)
final class VanillaNaturalGhostModels {

    private static final int[] OFFSET_X = { 0, 0, 0, 0, -1, 1 };
    private static final int[] OFFSET_Y = { -1, 1, 0, 0, 0, 0 };
    private static final int[] OFFSET_Z = { 0, 0, -1, 1, 0, 0 };
    private static final int[][] LIQUID_CORNERS = { { 0, 0 }, { 0, 1 }, { 1, 1 }, { 1, 0 } };
    private static final int[][] LIQUID_EDGES = { { 0, 3 }, { 2, 1 }, { 1, 0 }, { 3, 2 } };
    private static final double LIQUID_INSET = .001;
    private static final double PLANT_BASE = -1.0 / 16;
    private static final int WHITE = 0xFFFFFF;

    private VanillaNaturalGhostModels() {}

    enum Model {

        FIRE,
        LIQUID,
        CROPS,
        CACTUS,
        STEM,
        VINE,
        LILY_PAD,
        COCOA;

        boolean append(ModelContext context, AppearanceMesh.Builder output, BlockAccess access, Block block,
            int metadata) {
            int x = Math.toIntExact(context.getLocalX());
            int y = Math.toIntExact(context.getLocalY());
            int z = Math.toIntExact(context.getLocalZ());
            switch (this) {
                case FIRE:
                    appendFire(context, output, access, x, y, z);
                    break;
                case LIQUID:
                    appendLiquid(context, output, access, block, metadata, x, y, z);
                    break;
                case CACTUS:
                    appendCactus(context, output, access, block, metadata, x, y, z);
                    break;
                case STEM:
                    appendStem(context, output, access, (BlockStem) block, metadata, x, y, z);
                    break;
                case VINE:
                    appendVine(context, output, access, block, metadata, x, y, z);
                    break;
                case LILY_PAD:
                    appendLilyPad(context, output, block, x, y, z);
                    break;
                case COCOA:
                    appendCocoa(context, output, (BlockCocoa) block, metadata);
                    break;
                case CROPS:
                    appendCrops(context, output, block, metadata);
                    break;
                default:
                    throw new IllegalStateException("Unknown natural ghost model");
            }
            // 邻域完全遮挡时仍返回已支持的空网格。
            return true;
        }
    }

    static Model select(Block block) {
        if (block == Blocks.fire) return Model.FIRE;
        if (block == Blocks.water || block == Blocks.flowing_water
            || block == Blocks.lava
            || block == Blocks.flowing_lava) return Model.LIQUID;
        if (block == Blocks.wheat || block == Blocks.carrots || block == Blocks.potatoes || block == Blocks.nether_wart)
            return Model.CROPS;
        if (block == Blocks.cactus) return Model.CACTUS;
        if (block == Blocks.pumpkin_stem || block == Blocks.melon_stem) return Model.STEM;
        if (block == Blocks.vine) return Model.VINE;
        if (block == Blocks.waterlily) return Model.LILY_PAD;
        if (block == Blocks.cocoa) return Model.COCOA;
        return null;
    }

    private static void appendFire(ModelContext context, AppearanceMesh.Builder output, BlockAccess access, int x,
        int y, int z) {
        IIcon[] icons = { Blocks.fire.getFireIcon(0), Blocks.fire.getFireIcon(1) };
        boolean grounded = access.getBlock(x, y - 1, z)
            .isSideSolid(access, x, y - 1, z, ForgeDirection.UP)
            || Blocks.fire.canCatchFire(access, x, y - 1, z, ForgeDirection.UP);
        if (grounded) {
            appendGroundedFire(context, output, icons);
            return;
        }
        boolean alternate = ((x + y + z) & 1) != 0;
        boolean flip = ((x / 2 + y / 2 + z / 2) & 1) != 0;
        appendFireSides(context, output, access, icons, alternate, flip, x, y, z);
        if (Blocks.fire.canCatchFire(access, x, y + 1, z, ForgeDirection.DOWN)) {
            appendFireTop(context, output, icons, alternate);
        }
    }

    private static void appendGroundedFire(ModelContext context, AppearanceMesh.Builder output, IIcon[] icons) {
        // 火焰由内外两圈倾斜面组成，两套纹理交错呈现。
        for (int axis = 0; axis < 2; axis++) {
            for (int pair = 0; pair < 2; pair++) {
                double innerBase = axis == 0 ? .7 - .4 * pair : .3 + .4 * pair;
                double innerTip = axis == 0 ? .2 + .6 * pair : .8 - .6 * pair;
                flameSheet(
                    context,
                    output,
                    icons[axis],
                    axis,
                    innerBase,
                    innerTip,
                    pair,
                    1 - pair,
                    0,
                    1.4,
                    false,
                    false);
                double outerBase = axis == 0 ? pair : 1 - pair;
                double outerTip = axis == 0 ? .1 + .8 * pair : .9 - .8 * pair;
                flameSheet(
                    context,
                    output,
                    icons[1 - axis],
                    axis,
                    outerBase,
                    outerTip,
                    pair,
                    1 - pair,
                    0,
                    1.4,
                    false,
                    false);
            }
        }
    }

    private static void appendFireSides(ModelContext context, AppearanceMesh.Builder output, BlockAccess access,
        IIcon[] icons, boolean alternate, boolean flip, int x, int y, int z) {
        for (int side = 2; side < 6; side++) {
            if (!Blocks.fire.canCatchFire(
                access,
                x + OFFSET_X[side],
                y,
                z + OFFSET_Z[side],
                ForgeDirection.getOrientation(side)
                    .getOpposite()))
                continue;
            int axis = side >= 4 ? 0 : 1;
            double base = side == 2 || side == 4 ? 0 : 1;
            flameSheet(
                context,
                output,
                icons[alternate ? 1 : 0],
                axis,
                base,
                base == 0 ? .2 : .8,
                0,
                1,
                1.0 / 16,
                1.4 + 1.0 / 16,
                flip ^ (axis == 1),
                true);
        }
    }

    private static void appendFireTop(ModelContext context, AppearanceMesh.Builder output, IIcon[] icons,
        boolean alternate) {
        int axis = alternate ? 0 : 1;
        for (int pair = 0; pair < 2; pair++) {
            double base = axis == 0 ? 1 - pair : pair;
            flameSheet(context, output, icons[pair], axis, base, 1 - base, pair, 1 - pair, 1, .8, true, false);
        }
    }

    /** axis 为固定的水平轴，另一轴沿纹理 U 展开；端点可分别倾斜。 */
    private static void flameSheet(ModelContext context, AppearanceMesh.Builder output, IIcon icon, int axis,
        double base, double tip, double begin, double end, double bottom, double top, boolean flip, boolean bothSides) {
        double[][] points = new double[4][3];
        double[] fixed = { base, base, tip, tip };
        double[] along = { begin, end, end, begin };
        for (int i = 0; i < 4; i++) {
            points[i][axis == 0 ? 0 : 2] = fixed[i];
            points[i][axis == 0 ? 2 : 0] = along[i];
            points[i][1] = i < 2 ? bottom : top;
        }
        double u0 = flip ? 1 : 0;
        double u1 = 1 - u0;
        VanillaGhostGeometry.quad(
            context,
            output,
            icon,
            points,
            new double[][] { { u0, 1 }, { u1, 1 }, { u1, 0 }, { u0, 0 } },
            WHITE,
            bothSides);
    }

    private static void appendLiquid(ModelContext context, AppearanceMesh.Builder output, BlockAccess access,
        Block block, int metadata, int x, int y, int z) {
        Material material = block.getMaterial();
        boolean topVisible = visible(block, access, x, y, z, 1);
        double[] heights = new double[4];
        for (int corner = 0; corner < 4; corner++) {
            heights[corner] = liquidCorner(
                access,
                material,
                x + LIQUID_CORNERS[corner][0],
                y,
                z + LIQUID_CORNERS[corner][1]) - (topVisible ? LIQUID_INSET : 0);
        }
        int rgb = block.colorMultiplier(access, x, y, z);
        if (topVisible) {
            appendLiquidTop(context, output, access, block, metadata, material, heights, rgb, x, y, z);
        }
        if (visible(block, access, x, y, z, 0)) {
            VanillaGhostGeometry.face(context, output, block.getIcon(0, metadata), 0, 0, LIQUID_INSET, 0, 1, 1, 1);
        }
        for (int side = 2; side < 6; side++) {
            if (!visible(block, access, x, y, z, side)) continue;
            appendLiquidSide(context, output, block, metadata, heights, rgb, side);
        }
    }

    private static void appendLiquidTop(ModelContext context, AppearanceMesh.Builder output, BlockAccess access,
        Block block, int metadata, Material material, double[] heights, int rgb, int x, int y, int z) {
        double angle = BlockLiquid.getFlowDirection(access, x, y, z, material);
        boolean flowing = angle > -999;
        double[][] points = new double[4][3];
        double[][] uv = new double[4][2];
        double cosine = flowing ? Math.cos(angle) : 1;
        double sine = flowing ? Math.sin(angle) : 0;
        for (int corner = 0; corner < 4; corner++) {
            double cx = LIQUID_CORNERS[corner][0];
            double cz = LIQUID_CORNERS[corner][1];
            points[corner] = new double[] { cx, heights[corner], cz };
            // 流动贴图只占中间半幅，并随流向旋转；静水使用整幅静止贴图。
            uv[corner][0] = flowing ? .5 + .5 * ((cx - .5) * cosine + (cz - .5) * sine) : cx;
            uv[corner][1] = flowing ? .5 + .5 * ((cz - .5) * cosine - (cx - .5) * sine) : cz;
        }
        VanillaGhostGeometry.quad(context, output, block.getIcon(flowing ? 2 : 1, metadata), points, uv, rgb, true);
    }

    private static void appendLiquidSide(ModelContext context, AppearanceMesh.Builder output, Block block, int metadata,
        double[] heights, int rgb, int side) {
        int first = LIQUID_EDGES[side - 2][0];
        int second = LIQUID_EDGES[side - 2][1];
        double[][] points = new double[4][3];
        int[] corners = { first, second, second, first };
        for (int i = 0; i < 4; i++) {
            int corner = corners[i];
            points[i] = new double[] { LIQUID_CORNERS[corner][0], i < 2 ? heights[corner] : 0,
                LIQUID_CORNERS[corner][1] };
            points[i][side >= 4 ? 0 : 2] = side == 2 || side == 4 ? LIQUID_INSET : 1 - LIQUID_INSET;
        }
        VanillaGhostGeometry.quad(
            context,
            output,
            block.getIcon(side, metadata),
            points,
            new double[][] { { 0, (1 - heights[first]) / 2 }, { .5, (1 - heights[second]) / 2 }, { .5, .5 },
                { 0, .5 } },
            shade(rgb, side < 4 ? .8 : .6),
            true);
    }

    /** 角点共享四格采样；上方同液体封顶，源头及下落流权重更高，实心邻格保持零权重。 */
    private static double liquidCorner(BlockAccess access, Material material, int x, int y, int z) {
        double weightedHeight = 0;
        int totalWeight = 0;
        for (int dx = -1; dx <= 0; dx++) {
            for (int dz = -1; dz <= 0; dz++) {
                if (access.getBlock(x + dx, y + 1, z + dz)
                    .getMaterial() == material) return 1;
                Material sample = access.getBlock(x + dx, y, z + dz)
                    .getMaterial();
                if (sample == material) {
                    int level = access.getBlockMetadata(x + dx, y, z + dz);
                    int weight = liquidSampleWeight(level);
                    weightedHeight += (1 - BlockLiquid.getLiquidHeightPercent(level)) * weight;
                    totalWeight += weight;
                } else if (!sample.isSolid()) {
                    totalWeight++;
                }
            }
        }
        if (totalWeight == 0) throw new IllegalArgumentException("流体角点缺少蓝图液面采样");
        return weightedHeight / totalWeight;
    }

    private static int liquidSampleWeight(int level) {
        return level == 0 || level >= 8 ? 11 : 1;
    }

    private static void appendCrops(ModelContext context, AppearanceMesh.Builder output, Block block, int metadata) {
        IIcon icon = block.getIcon(0, metadata);
        // 成熟度由各方块的贴图接口决定，麦类与地狱疣都使用四张错开的整幅面。
        for (int axis = 0; axis < 2; axis++) {
            for (int panel = 0; panel < 2; panel++) {
                appendCropPanel(context, output, icon, axis, panel);
            }
        }
    }

    private static void appendCropPanel(ModelContext context, AppearanceMesh.Builder output, IIcon icon, int axis,
        int panel) {
        double fixed = .25 + panel * .5;
        for (int back = 0; back < 2; back++) {
            double begin = (panel + back) & 1;
            double end = 1 - begin;
            upright(
                context,
                output,
                icon,
                axis == 0 ? fixed : begin,
                axis == 0 ? begin : fixed,
                axis == 0 ? fixed : end,
                axis == 0 ? end : fixed,
                PLANT_BASE,
                1 + PLANT_BASE,
                0,
                1,
                0,
                1,
                WHITE,
                false);
        }
    }

    private static void appendCactus(ModelContext context, AppearanceMesh.Builder output, BlockAccess access,
        Block block, int metadata, int x, int y, int z) {
        for (int side = 0; side < 6; side++) {
            if (side < 2 && !visible(block, access, x, y, z, side)) continue;
            appendCactusFace(context, output, block, metadata, side);
        }
    }

    private static void appendCactusFace(ModelContext context, AppearanceMesh.Builder output, Block block, int metadata,
        int side) {
        IIcon icon = block.getIcon(side, metadata);
        if (icon == null) throw new IllegalArgumentException("仙人掌模型缺少纹理");
        float brightness = side == 0 ? .5F : side == 1 ? 1F : side < 4 ? .8F : .6F;
        // 四张侧面向内平移，保留整幅 UV 与端面尺寸。
        VanillaGhostGeometry.blockFace(
            output,
            side,
            icon,
            0L,
            0L,
            0L,
            side == 4 ? 1.0 / 16 : 0,
            0,
            side == 2 ? 1.0 / 16 : 0,
            side == 5 ? 15.0 / 16 : 1,
            1,
            side == 3 ? 15.0 / 16 : 1,
            0,
            side >= 4,
            brightness,
            brightness,
            brightness);
    }

    private static void appendStem(ModelContext context, AppearanceMesh.Builder output, BlockAccess access,
        BlockStem block, int metadata, int x, int y, int z) {
        int direction = block.getState(access, x, y, z);
        int rgb = block.colorMultiplier(access, x, y, z);
        double height = direction < 0 ? (metadata * 2 + 2) / 16.0 : .5;
        IIcon disconnected = block.getIcon(0, metadata);
        upright(
            context,
            output,
            disconnected,
            .05,
            .05,
            .95,
            .95,
            PLANT_BASE,
            PLANT_BASE + height,
            0,
            1,
            0,
            height,
            rgb,
            true);
        upright(
            context,
            output,
            disconnected,
            .05,
            .95,
            .95,
            .05,
            PLANT_BASE,
            PLANT_BASE + height,
            0,
            1,
            0,
            height,
            rgb,
            true);
        if (direction >= 0) {
            double beginU = direction == 1 || direction == 3 ? 1 : 0;
            upright(
                context,
                output,
                block.getStemIcon(),
                direction < 2 ? 0 : .5,
                direction < 2 ? .5 : 0,
                direction < 2 ? 1 : .5,
                direction < 2 ? .5 : 1,
                PLANT_BASE,
                PLANT_BASE + (metadata * 2 + 2) / 16.0,
                beginU,
                1 - beginU,
                0,
                1,
                rgb,
                true);
        }
    }

    private static void appendVine(ModelContext context, AppearanceMesh.Builder output, BlockAccess access, Block block,
        int metadata, int x, int y, int z) {
        IIcon icon = block.getIcon(0, metadata);
        int rgb = block.colorMultiplier(access, x, y, z);
        for (int direction = 0; direction < 4; direction++) {
            if ((metadata & (1 << direction)) == 0) continue;
            appendVineSide(context, output, icon, rgb, direction);
        }
        if (access.getBlock(x, y + 1, z)
            .isBlockNormalCube()) {
            VanillaGhostGeometry.quad(
                context,
                output,
                icon,
                new double[][] { { 1, .95, 0 }, { 1, .95, 1 }, { 0, .95, 1 }, { 0, .95, 0 } },
                new double[][] { { 0, 0 }, { 0, 1 }, { 1, 1 }, { 1, 0 } },
                rgb,
                false);
        }
    }

    private static void appendVineSide(ModelContext context, AppearanceMesh.Builder output, IIcon icon, int rgb,
        int direction) {
        int side = Direction.directionToFacing[direction];
        double fixed = side == 2 || side == 4 ? .05 : .95;
        double begin = side == 3 || side == 4 ? 1 : 0;
        double end = 1 - begin;
        upright(
            context,
            output,
            icon,
            side >= 4 ? fixed : begin,
            side >= 4 ? begin : fixed,
            side >= 4 ? fixed : end,
            side >= 4 ? end : fixed,
            0,
            1,
            0,
            1,
            0,
            1,
            rgb,
            true);
    }

    private static void appendLilyPad(ModelContext context, AppearanceMesh.Builder output, Block block, int x, int y,
        int z) {
        // 坐标决定叶片缺口方向；保留 int 乘法溢出及 long 混合运算的原版取向语义。
        long seed = (long) (x * 3129871) ^ (long) z * 116129781L ^ (long) y;
        seed = seed * seed * 42317861L + seed * 11L;
        int turns = (int) (seed >> 16 & 3L);
        double leafY = 1.0 / 64;
        IIcon icon = block.getIcon(1, 0);
        int rgb = block.getBlockColor();
        AppearanceMesh.Builder leaf = AppearanceMesh.builder();
        VanillaGhostGeometry.quad(
            context,
            leaf,
            icon,
            new double[][] { { 0, leafY, 1 }, { 1, leafY, 1 }, { 1, leafY, 0 }, { 0, leafY, 0 } },
            new double[][] { { 0, 0 }, { 1, 0 }, { 1, 1 }, { 0, 1 } },
            rgb,
            false);
        VanillaGhostGeometry.quad(
            context,
            leaf,
            icon,
            new double[][] { { 0, leafY, 0 }, { 1, leafY, 0 }, { 1, leafY, 1 }, { 0, leafY, 1 } },
            new double[][] { { 0, 1 }, { 1, 1 }, { 1, 0 }, { 0, 0 } },
            (rgb & 0xFEFEFE) >> 1,
            false);
        VanillaGhostGeometry.rotateY(context, output, leaf.build(), -turns);
    }

    private static void appendCocoa(ModelContext context, AppearanceMesh.Builder output, BlockCocoa block,
        int metadata) {
        int age = (metadata & 12) >> 2;
        int direction = metadata & 3;
        IIcon icon = block.getCocoaIcon(age);
        int widthPixels = 4 + age * 2;
        int heightPixels = 5 + age * 2;
        double width = widthPixels / 16.0;
        double minX = direction == 1 ? 1.0 / 16 : direction == 3 ? (15 - widthPixels) / 16.0 : .5 - width / 2;
        double minZ = direction == 2 ? 1.0 / 16 : direction == 0 ? (15 - widthPixels) / 16.0 : .5 - width / 2;
        double maxX = minX + width;
        double maxZ = minZ + width;
        double bottom = (12 - heightPixels) / 16.0;
        double u0 = (15 - widthPixels) / 16.0;
        double u1 = 15.0 / 16;
        double vBottom = (4 + heightPixels) / 16.0;
        // 果荚侧壁、端盖与挂接柄分别取样各自的贴图区域。
        upright(context, output, icon, minX, minZ, minX, maxZ, bottom, .75, u0, u1, .25, vBottom, WHITE, false);
        upright(context, output, icon, maxX, maxZ, maxX, minZ, bottom, .75, u0, u1, .25, vBottom, WHITE, false);
        upright(context, output, icon, maxX, minZ, minX, minZ, bottom, .75, u0, u1, .25, vBottom, WHITE, false);
        upright(context, output, icon, minX, maxZ, maxX, maxZ, bottom, .75, u0, u1, .25, vBottom, WHITE, false);
        double cap = (widthPixels - (age >= 2 ? 1 : 0)) / 16.0;
        VanillaGhostGeometry.quad(
            context,
            output,
            icon,
            new double[][] { { minX, .75, maxZ }, { maxX, .75, maxZ }, { maxX, .75, minZ }, { minX, .75, minZ } },
            new double[][] { { 0, cap }, { cap, cap }, { cap, 0 }, { 0, 0 } },
            WHITE,
            false);
        VanillaGhostGeometry.quad(
            context,
            output,
            icon,
            new double[][] { { minX, bottom, minZ }, { maxX, bottom, minZ }, { maxX, bottom, maxZ },
                { minX, bottom, maxZ } },
            new double[][] { { 0, 0 }, { cap, 0 }, { cap, cap }, { 0, cap } },
            WHITE,
            false);
        int dx = Direction.offsetX[direction];
        int dz = Direction.offsetZ[direction];
        upright(
            context,
            output,
            icon,
            .5 + dx * .25,
            .5 + dz * .25,
            .5 + dx * .5,
            .5 + dz * .5,
            .75,
            1,
            .75,
            1,
            0,
            .25,
            WHITE,
            true);
    }

    private static void upright(ModelContext context, AppearanceMesh.Builder output, IIcon icon, double x0, double z0,
        double x1, double z1, double bottom, double top, double u0, double u1, double vTop, double vBottom, int rgb,
        boolean bothSides) {
        VanillaGhostGeometry.quad(
            context,
            output,
            icon,
            new double[][] { { x0, bottom, z0 }, { x1, bottom, z1 }, { x1, top, z1 }, { x0, top, z0 } },
            new double[][] { { u0, vBottom }, { u1, vBottom }, { u1, vTop }, { u0, vTop } },
            rgb,
            bothSides);
    }

    private static boolean visible(Block block, BlockAccess access, int x, int y, int z, int side) {
        return access.visible(block, x + OFFSET_X[side], y + OFFSET_Y[side], z + OFFSET_Z[side], side);
    }

    private static int shade(int rgb, double brightness) {
        int red = (int) ((rgb >> 16 & 255) * brightness);
        int green = (int) ((rgb >> 8 & 255) * brightness);
        int blue = (int) ((rgb & 255) * brightness);
        return red << 16 | green << 8 | blue;
    }
}
