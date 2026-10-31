package club.heiqi.qz_architect.client.appearance;

import net.minecraft.block.Block;
import net.minecraft.block.BlockAnvil;
import net.minecraft.block.BlockBrewingStand;
import net.minecraft.block.BlockCauldron;
import net.minecraft.block.BlockEndPortalFrame;
import net.minecraft.block.BlockHopper;
import net.minecraft.block.BlockLiquid;
import net.minecraft.init.Blocks;
import net.minecraft.item.Item;
import net.minecraft.item.ItemBlock;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.IIcon;

import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;

/** 原版器具的形态与纹理状态生成自有四边形，由预览 backend 绘制。 */
@SideOnly(Side.CLIENT)
final class VanillaUtilityGhostModels {

    private static final int[] OFFSET_X = { 0, 0, 0, 0, -1, 1 };
    private static final int[] OFFSET_Y = { -1, 1, 0, 0, 0, 0 };
    private static final int[] OFFSET_Z = { 0, 0, -1, 1, 0, 0 };
    private static final int[] EYE_TOP_ROTATION = { 3, 2, 0, 1 };
    // 从上至下的蛋壳轮廓，单位为纹理像素。
    private static final int[] EGG_RADIUS = { 2, 3, 4, 5, 6, 7, 6, 3 };
    private static final int[] EGG_HEIGHT = { 1, 1, 1, 2, 3, 5, 2, 1 };

    private VanillaUtilityGhostModels() {}

    enum Model {

        CAULDRON,
        BREWING_STAND,
        PORTAL_FRAME,
        DRAGON_EGG,
        FLOWER_POT,
        BEACON,
        ANVIL,
        HOPPER,
        QUARTZ;

        boolean append(ModelContext context, AppearanceMesh.Builder output, BlockAccess access, Block block,
            int metadata) {
            switch (this) {
                case CAULDRON:
                    appendCauldron(context, output, metadata);
                    break;
                case BREWING_STAND:
                    appendBrewingStand(context, output, metadata);
                    break;
                case PORTAL_FRAME:
                    appendEndPortalFrame(context, output, metadata);
                    break;
                case DRAGON_EGG:
                    appendDragonEgg(context, output, metadata);
                    break;
                case FLOWER_POT:
                    appendFlowerPot(context, output, access, metadata);
                    break;
                case BEACON:
                    appendBeacon(context, output);
                    break;
                case ANVIL:
                    appendAnvil(context, output, (BlockAnvil) block, metadata);
                    break;
                case HOPPER:
                    appendHopper(context, output, metadata);
                    break;
                case QUARTZ:
                    appendQuartz(context, output, access, block, metadata);
                    break;
                default:
                    throw new IllegalStateException("Unknown utility ghost model");
            }
            return true;
        }
    }

    static Model select(Block block) {
        if (block == Blocks.cauldron) return Model.CAULDRON;
        if (block == Blocks.brewing_stand) return Model.BREWING_STAND;
        if (block == Blocks.end_portal_frame) return Model.PORTAL_FRAME;
        if (block == Blocks.dragon_egg) return Model.DRAGON_EGG;
        if (block == Blocks.flower_pot) return Model.FLOWER_POT;
        if (block == Blocks.beacon) return Model.BEACON;
        if (block == Blocks.anvil) return Model.ANVIL;
        if (block == Blocks.hopper) return Model.HOPPER;
        if (block == Blocks.quartz_block) return Model.QUARTZ;
        return null;
    }

    private static void appendCauldron(ModelContext context, AppearanceMesh.Builder output, int metadata) {
        VanillaGhostGeometry.box(context, output, Blocks.cauldron, metadata, 0, 0, 0, 1, 1, 1);
        IIcon wall = Blocks.cauldron.getIcon(2, metadata);
        // 内壁朝向空腔；外壳贴图保留锅腿和锅沿的透明轮廓。
        VanillaGhostGeometry.face(context, output, wall, 5, .125, 0, 0, .125, 1, 1);
        VanillaGhostGeometry.face(context, output, wall, 4, .875, 0, 0, .875, 1, 1);
        VanillaGhostGeometry.face(context, output, wall, 3, 0, 0, .125, 1, 1, .125);
        VanillaGhostGeometry.face(context, output, wall, 2, 0, 0, .875, 1, 1, .875);
        IIcon inner = BlockCauldron.getCauldronIcon("inner");
        VanillaGhostGeometry.face(context, output, inner, 1, .125, .25, .125, .875, .25, .875);
        VanillaGhostGeometry.face(context, output, inner, 0, .125, .25, .125, .875, .25, .875);
        if (metadata > 0) {
            double level = BlockCauldron.getRenderLiquidLevel(metadata);
            VanillaGhostGeometry.face(
                context,
                output,
                BlockLiquid.getLiquidIcon("water_still"),
                1,
                .125,
                level,
                .125,
                .875,
                level,
                .875);
        }
    }

    private static void appendBrewingStand(ModelContext context, AppearanceMesh.Builder output, int metadata) {
        BlockBrewingStand stand = (BlockBrewingStand) Blocks.brewing_stand;
        VanillaGhostGeometry.box(context, output, stand, metadata, .4375, 0, .4375, .5625, .875, .5625);
        IIcon base = stand.getIconBrewingStandBase();
        VanillaGhostGeometry.box(context, output, base, .5625, 0, .3125, .9375, .125, .6875);
        VanillaGhostGeometry.box(context, output, base, .125, 0, .0625, .5, .125, .4375);
        VanillaGhostGeometry.box(context, output, base, .125, 0, .5625, .5, .125, .9375);
        IIcon bottles = stand.getIcon(0, 0);
        for (int slot = 0; slot < 3; slot++) {
            double angle = Math.PI / 2 + slot * Math.PI * 2 / 3;
            double x = .5 + .5 * Math.sin(angle);
            double z = .5 + .5 * Math.cos(angle);
            // 图集左右半幅分别表示已插瓶与空瓶位，按各槽位的 metadata 位选择。
            double outerU = (metadata & (1 << slot)) == 0 ? 1 : 0;
            VanillaGhostGeometry.quad(
                context,
                output,
                bottles,
                new double[][] { { .5, 1, .5 }, { .5, 0, .5 }, { x, 0, z }, { x, 1, z } },
                new double[][] { { .5, 0 }, { .5, 1 }, { outerU, 1 }, { outerU, 0 } },
                0xFFFFFF,
                true);
        }
    }

    private static void appendEndPortalFrame(ModelContext context, AppearanceMesh.Builder output, int metadata) {
        BlockEndPortalFrame frame = (BlockEndPortalFrame) Blocks.end_portal_frame;
        for (int side = 0; side < 6; side++) {
            appendFace(
                context,
                output,
                frame.getIcon(side, metadata),
                side,
                side == 1 ? EYE_TOP_ROTATION[metadata & 3] : 0,
                0,
                0,
                0,
                1,
                .8125,
                1,
                0);
        }
        if (BlockEndPortalFrame.isEnderEyeInserted(metadata)) {
            IIcon eye = frame.getIconEndPortalFrameEye();
            for (int side = 0; side < 6; side++) {
                appendFace(
                    context,
                    output,
                    eye,
                    side,
                    side == 1 ? EYE_TOP_ROTATION[metadata & 3] : 0,
                    .25,
                    .8125,
                    .25,
                    .75,
                    1,
                    .75,
                    0);
            }
        }
    }

    private static void appendDragonEgg(ModelContext context, AppearanceMesh.Builder output, int metadata) {
        int top = 16;
        for (int layer = 0; layer < EGG_HEIGHT.length; layer++) {
            int bottom = top - EGG_HEIGHT[layer];
            double min = (8 - EGG_RADIUS[layer]) / 16.0;
            double max = (8 + EGG_RADIUS[layer]) / 16.0;
            VanillaGhostGeometry
                .box(context, output, Blocks.dragon_egg, metadata, min, bottom / 16.0, min, max, top / 16.0, max);
            top = bottom;
        }
    }

    private static void appendFlowerPot(ModelContext context, AppearanceMesh.Builder output, BlockAccess access,
        int metadata) {
        NBTTagCompound fields = readFlowerPotFields(context, access);
        int itemId = fields.getInteger("Item");
        int plantMetadata = fields.getInteger("Data");
        if (itemId < 0 || plantMetadata < 0) throw new IllegalArgumentException("花盆物品或附载数据为负数");
        Block plant = null;
        if (itemId != 0) {
            Item item = Item.getItemById(itemId);
            if (!(item instanceof ItemBlock)) throw new IllegalArgumentException("花盆附载物品不是可渲染植物: " + itemId);
            plant = Block.getBlockFromItem(item);
            if (!isPottedPlant(plant, plantMetadata)) {
                throw new IllegalArgumentException("花盆附载物品没有原版植物模型: " + itemId);
            }
        }
        IIcon pot = Blocks.flower_pot.getIcon(0, metadata);
        VanillaGhostGeometry.box(context, output, pot, .3125, 0, .3125, .6875, .375, .6875);
        VanillaGhostGeometry.face(context, output, pot, 5, .374, 0, .3125, .374, .375, .6875);
        VanillaGhostGeometry.face(context, output, pot, 4, .626, 0, .3125, .626, .375, .6875);
        VanillaGhostGeometry.face(context, output, pot, 3, .3125, 0, .374, .6875, .375, .374);
        VanillaGhostGeometry.face(context, output, pot, 2, .3125, 0, .626, .6875, .375, .626);
        VanillaGhostGeometry.face(context, output, Blocks.dirt.getIcon(1, 0), 1, .374, .249, .374, .626, .249, .626);
        if (plant == null) return;
        if (plant == Blocks.cactus) {
            // 仙人掌在盆中缩至四分之一宽，顶端与其它盆栽一样到达方块上沿。
            for (int side = 0; side < 6; side++) {
                appendFace(
                    context,
                    output,
                    plant.getIcon(side, plantMetadata),
                    side,
                    0,
                    .375,
                    0,
                    .375,
                    .625,
                    .75,
                    .625,
                    .25);
            }
            return;
        }
        int x = Math.toIntExact(context.getLocalX());
        int y = Math.toIntExact(context.getLocalY());
        int z = Math.toIntExact(context.getLocalZ());
        int rgb = plant == Blocks.tallgrass ? access.getBiomeGenForCoords(x, z)
            .getBiomeGrassColor(x, y, z) : plant.colorMultiplier(access, x, y, z);
        IIcon flower = plant.getIcon(0, plantMetadata);
        double min = .5 - .45 * .75;
        double max = .5 + .45 * .75;
        double[][] uv = { { 0, 0 }, { 0, 1 }, { 1, 1 }, { 1, 0 } };
        VanillaGhostGeometry.quad(
            context,
            output,
            flower,
            new double[][] { { min, 1, min }, { min, .25, min }, { max, .25, max }, { max, 1, max } },
            uv,
            rgb,
            true);
        VanillaGhostGeometry.quad(
            context,
            output,
            flower,
            new double[][] { { min, 1, max }, { min, .25, max }, { max, .25, min }, { max, 1, min } },
            uv,
            rgb,
            true);
    }

    /** 盆栽只解释来源快照中已提取的花盆外观字段。 */
    private static NBTTagCompound readFlowerPotFields(ModelContext context, BlockAccess access) {
        NBTTagCompound fields = access.fields(
            Math.toIntExact(context.getLocalX()),
            Math.toIntExact(context.getLocalY()),
            Math.toIntExact(context.getLocalZ()));
        if (fields == null || !"FlowerPot".equals(fields.getString("id"))
            || !fields.hasKey("Item", 3)
            || !fields.hasKey("Data", 3)) throw new IllegalArgumentException("花盆外观组件缺少 Item/Data");
        return fields;
    }

    private static boolean isPottedPlant(Block block, int metadata) {
        return block == Blocks.yellow_flower || block == Blocks.red_flower
            || block == Blocks.cactus
            || block == Blocks.brown_mushroom
            || block == Blocks.red_mushroom
            || block == Blocks.sapling
            || block == Blocks.deadbush
            || block == Blocks.tallgrass && metadata == 2;
    }

    private static void appendBeacon(ModelContext context, AppearanceMesh.Builder output) {
        VanillaGhostGeometry.box(context, output, Blocks.glass.getIcon(0, 0), 0, 0, 0, 1, 1, 1);
        VanillaGhostGeometry.box(context, output, Blocks.obsidian.getIcon(0, 0), .125, .00625, .125, .875, .1875, .875);
        VanillaGhostGeometry.box(context, output, Blocks.beacon.getIcon(0, 0), .1875, .1875, .1875, .8125, .875, .8125);
    }

    private static void appendAnvil(ModelContext context, AppearanceMesh.Builder output, BlockAnvil anvil,
        int metadata) {
        IIcon base;
        IIcon top;
        int oldRenderSide = anvil.anvilRenderSide;
        try {
            anvil.anvilRenderSide = 0;
            base = anvil.getIcon(0, metadata);
            anvil.anvilRenderSide = 3;
            top = anvil.getIcon(1, metadata);
        } finally {
            // anvilRenderSide 是共享纹理选择器，取样后恢复原值，供后续物品与世界绘制继续使用。
            anvil.anvilRenderSide = oldRenderSide;
        }
        int direction = metadata & 3;
        int[][] rotations = { { 3, 3, 0, 0, 1, 2 }, { 1, 2, 1, 2, 0, 0 }, { 0, 0, 0, 0, 2, 1 }, { 2, 1, 2, 1, 0, 0 } };
        double[][] bounds = { { .125, 0, .125, .875, .25, .875 }, { .25, .25, .1875, .75, .3125, .8125 },
            { .375, .3125, .25, .625, .625, .75 }, { .1875, .625, 0, .8125, 1, 1 } };
        for (int part = 0; part < bounds.length; part++) {
            double[] b = bounds[part];
            appendAnvilPart(context, output, base, top, direction, rotations, part, b);
        }
    }

    /** 单个铁砧部件按朝向交换边界，并保持各面纹理与输出顺序。 */
    private static void appendAnvilPart(ModelContext context, AppearanceMesh.Builder output, IIcon base, IIcon top,
        int direction, int[][] rotations, int part, double[] b) {
        boolean swap = (direction & 1) != 0;
        for (int side = 0; side < 6; side++) {
            appendFace(
                context,
                output,
                part == 3 && side == 1 ? top : base,
                side,
                rotations[direction][side],
                swap ? b[2] : b[0],
                b[1],
                swap ? b[0] : b[2],
                swap ? b[5] : b[3],
                b[4],
                swap ? b[3] : b[5],
                0);
        }
    }

    private static void appendHopper(ModelContext context, AppearanceMesh.Builder output, int metadata) {
        int direction = BlockHopper.getDirectionFromMetadata(metadata);
        if (direction != 0 && (direction < 2 || direction > 5)) {
            throw new IllegalArgumentException("漏斗出口方向不合法: " + direction);
        }
        VanillaGhostGeometry.box(context, output, Blocks.hopper, metadata, 0, .625, 0, 1, 1, 1);
        IIcon outside = BlockHopper.getHopperIcon("hopper_outside");
        VanillaGhostGeometry.face(context, output, outside, 5, .125, .625, 0, .125, 1, 1);
        VanillaGhostGeometry.face(context, output, outside, 4, .875, .625, 0, .875, 1, 1);
        VanillaGhostGeometry.face(context, output, outside, 3, 0, .625, .125, 1, 1, .125);
        VanillaGhostGeometry.face(context, output, outside, 2, 0, .625, .875, 1, 1, .875);
        VanillaGhostGeometry
            .face(context, output, BlockHopper.getHopperIcon("hopper_inside"), 1, .125, .625, .125, .875, .625, .875);
        VanillaGhostGeometry.box(context, output, outside, .25, .25, .25, .75, .623, .75);
        if (direction == 0) VanillaGhostGeometry.box(context, output, outside, .375, 0, .375, .625, .25, .625);
        else if (direction == 2) VanillaGhostGeometry.box(context, output, outside, .375, .25, 0, .625, .5, .25);
        else if (direction == 3) VanillaGhostGeometry.box(context, output, outside, .375, .25, .75, .625, .5, 1);
        else if (direction == 4) VanillaGhostGeometry.box(context, output, outside, 0, .25, .375, .25, .5, .625);
        else VanillaGhostGeometry.box(context, output, outside, .75, .25, .375, 1, .5, .625);
    }

    private static void appendQuartz(ModelContext context, AppearanceMesh.Builder output, BlockAccess access,
        Block block, int metadata) {
        int x = Math.toIntExact(context.getLocalX());
        int y = Math.toIntExact(context.getLocalY());
        int z = Math.toIntExact(context.getLocalZ());
        for (int side = 0; side < 6; side++) {
            if (!access.visible(block, x + OFFSET_X[side], y + OFFSET_Y[side], z + OFFSET_Z[side], side)) continue;
            // 石英柱的横轴值分别为 3=X、4=Z；端面由 getIcon 选择，条纹走向另由 UV 决定。
            int rotation = metadata == 3 && side < 4 || metadata == 4 && side >= 4 ? 1 : 0;
            appendFace(context, output, block.getIcon(side, metadata), side, rotation, 0, 0, 0, 1, 1, 1, 0);
        }
    }

    private static void appendFace(ModelContext context, AppearanceMesh.Builder output, IIcon icon, int side,
        int rotation, double minX, double minY, double minZ, double maxX, double maxY, double maxZ, double yOffset) {
        VanillaGhostGeometry.face(context, output, icon, side, rotation, minX, minY, minZ, maxX, maxY, maxZ, yOffset);
    }
}
