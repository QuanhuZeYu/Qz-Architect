package club.heiqi.qz_architect.integration.minecraft.client;

import java.util.HashSet;
import java.util.Set;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.blueprint.ghost.GhostMesh;
import club.heiqi.qz_architect.blueprint.ghost.GhostModelContext;
import club.heiqi.qz_architect.blueprint.ghost.GhostModelResolver;
import club.heiqi.qz_architect.blueprint.ghost.GhostStateView;
import club.heiqi.qz_architect.blueprint.ghost.UnsupportedGhostBlocks;
import club.heiqi.qz_architect.blueprint.model.BlueprintState;
import club.heiqi.qz_architect.integration.minecraft.ResolvedBlockState;
import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;
import net.minecraft.block.Block;
import net.minecraft.block.BlockDoublePlant;
import net.minecraft.block.BlockRailBase;
import net.minecraft.block.BlockRotatedPillar;
import net.minecraft.client.renderer.EntityRenderer;
import net.minecraft.init.Blocks;
import net.minecraft.util.IIcon;

/** 将明确支持的 Minecraft 模型提取为渲染器无关的四边形。 */
@SideOnly(Side.CLIENT)
public final class MinecraftGhostModelResolver implements GhostModelResolver {

    // 全息不透明度由绘制阶段统一调制；几何缓存只保存模型自身的 alpha。
    private static final float GHOST_ALPHA = 1.0F;

    private final Set<BlueprintState> reportedFailures = new HashSet<BlueprintState>();
    /** 已经报过"没有精确适配器"的方块（渲染类型 + 内容 ID，理由见 {@link UnsupportedGhostBlocks}）。 */
    private final UnsupportedGhostBlocks reportedUnsupported = new UnsupportedGhostBlocks();
    private BlueprintBlockAccess access;
    private GhostStateView accessStates;
    private final club.heiqi.qz_architect.integration.minecraft.MinecraftContentRules rules;
    private final CarriedGhostModel carriedModels;

    public MinecraftGhostModelResolver(club.heiqi.qz_architect.integration.minecraft.MinecraftContentRules rules) {
        this(rules, null);
    }

    MinecraftGhostModelResolver(club.heiqi.qz_architect.integration.minecraft.MinecraftContentRules rules,
        GhostModelResolver models) {
        this.rules = java.util.Objects.requireNonNull(rules, "rules");
        GhostModelResolver boundModels = models == null ? this : models;
        carriedModels = new CarriedGhostModel(this.rules, (context, output) -> appendCarried(boundModels, context, output));
    }

    private boolean appendCarried(GhostModelResolver models, GhostModelContext context, GhostMesh.Builder output) {
        BlueprintBlockAccess parentAccess = access;
        GhostStateView parentStates = accessStates;
        try {
            return models.append(context, output);
        } finally {
            // 子模型的单格 view 只属于该次委托，不能挤掉外层蓝图的邻域解析缓存。
            access = parentAccess;
            accessStates = parentStates;
        }
    }

    @Override
    public boolean append(GhostModelContext context, GhostMesh.Builder output) {
        if (accessStates != context.getStates()) {
            accessStates = context.getStates();
            access = new BlueprintBlockAccess(accessStates, rules);
        }
        BlueprintState state = context.getState();
        try {
            ResolvedBlockState resolved = access.resolve(accessStates.content(context.getLocalX(), context.getLocalY(), context.getLocalZ()));
            Block block = resolved.getBlock();
            GhostMesh.Builder blockOutput = GhostMesh.builder();
            if (!appendModel(context, blockOutput, block, resolved.getMetadata())) return false;
            output.append(blockOutput.build());
            return true;
        } catch (RuntimeException | LinkageError failure) {
            if (reportedFailures.add(state)) {
                QzArchitect.LOG.warn("Ghost model adapter rejected " + state, failure);
            }
            return false;
        }
    }

    /** 家族选择只发生一次；已接管但拒绝的状态不能再被通用盒模型接管。 */
    private boolean appendModel(GhostModelContext context, GhostMesh.Builder output, Block block, int metadata) {
        VanillaTileGhostModels.Model tile = VanillaTileGhostModels.select(block);
        if (tile != null) return tile.append(context, output, access, block, metadata, carriedModels);
        VanillaNaturalGhostModels.Model natural = VanillaNaturalGhostModels.select(block);
        if (natural != null) return natural.append(context, output, access, block, metadata);
        VanillaRedstoneGhostModels.Model redstone = VanillaRedstoneGhostModels.select(block);
        if (redstone != null) return redstone.append(context, output, access, block, metadata);
        VanillaUtilityGhostModels.Model utility = VanillaUtilityGhostModels.select(block);
        if (utility != null) return utility.append(context, output, access, block, metadata);
        VanillaConnectedGhostModels.Model connected = VanillaConnectedGhostModels.select(block);
        if (connected != null) return connected.append(context, output, access, block);
        VanillaMechanicalGhostModels.Model mechanical = VanillaMechanicalGhostModels.select(block);
        if (mechanical != null) return mechanical.append(context, output, access, block, metadata);
        VanillaShapedGhostModels.Model shaped = VanillaShapedGhostModels.select(block);
        if (shaped != null) return shaped.append(context, output, access, block);
        int type = block.getRenderType();
        switch (type) {
            case 0: return VanillaCuboidGhostModel.append(context, output, access, block);
            case 1: return appendCrossedSquares(context, output, block, metadata);
            case 2: return appendTorch(context, output, block, metadata);
            case 8: return appendLadder(context, output, block, metadata);
            case 9:
                if (block instanceof BlockRailBase) return appendRail(context, output, (BlockRailBase) block, metadata);
                break;
            case 31:
                if (block instanceof BlockRotatedPillar) return VanillaCuboidGhostModel.appendPillar(context, output, access, (BlockRotatedPillar) block, metadata);
                break;
            case 40:
                if (block instanceof BlockDoublePlant) return appendDoublePlant(context, output, (BlockDoublePlant) block, metadata);
                break;
            default: break;
        }
        return unsupported(context, type);
    }

    private boolean unsupported(GhostModelContext context, int renderType) {
        BlueprintState state = context.getState();
        if (reportedUnsupported.firstTime(renderType, state.getType())) {
            QzArchitect.LOG.info("No exact ghost adapter for render type {} ({}); other states of this block stay silent",
                Integer.valueOf(renderType), state);
        }
        return false;
    }

    private boolean appendCrossedSquares(
        GhostModelContext context,
        GhostMesh.Builder output,
        Block block,
        int metadata) {
        int x = Math.toIntExact(context.getLocalX());
        int y = Math.toIntExact(context.getLocalY());
        int z = Math.toIntExact(context.getLocalZ());
        IIcon icon = block.getIcon(0, metadata);
        if (icon == null) {
            return false;
        }
        int color = block.colorMultiplier(access, x, y, z);
        float red = (color >> 16 & 255) / 255.0F;
        float green = (color >> 8 & 255) / 255.0F;
        float blue = (color & 255) / 255.0F;
        if (EntityRenderer.anaglyphEnable) {
            float anaglyphRed = (red * 30.0F + green * 59.0F + blue * 11.0F) / 100.0F;
            float anaglyphGreen = (red * 30.0F + green * 70.0F) / 100.0F;
            float anaglyphBlue = (red * 30.0F + blue * 70.0F) / 100.0F;
            red = anaglyphRed;
            green = anaglyphGreen;
            blue = anaglyphBlue;
        }
        double offsetX = 0.0D;
        double offsetY = 0.0D;
        double offsetZ = 0.0D;
        if (block == Blocks.tallgrass) {
            long random = (long) (x * 3129871) ^ (long) z * 116129781L ^ (long) y;
            random = random * random * 42317861L + random * 11L;
            offsetX = ((double) ((float) (random >> 16 & 15L) / 15.0F) - 0.5D) * 0.5D;
            offsetY = ((double) ((float) (random >> 20 & 15L) / 15.0F) - 1.0D) * 0.2D;
            offsetZ = ((double) ((float) (random >> 24 & 15L) / 15.0F) - 0.5D) * 0.5D;
        }
        appendCrossedQuads(
            output,
            icon,
            (x & 15) + offsetX,
            (y & 15) + offsetY,
            (z & 15) + offsetZ,
            red,
            green,
            blue);
        return true;
    }

    private static boolean appendLadder(
        GhostModelContext context,
        GhostMesh.Builder output,
        Block block,
        int metadata) {
        if (metadata < 2 || metadata > 5) return false;
        IIcon icon = block.getBlockTextureFromSide(0);
        if (icon == null) return false;
        double x = context.getLocalX() % 16L;
        double y = context.getLocalY() % 16L;
        double z = context.getLocalZ() % 16L;
        return appendLadderGeometry(output, icon, x, y, z, metadata);
    }

    static boolean appendLadderGeometry(
        GhostMesh.Builder output,
        IIcon icon,
        double x,
        double y,
        double z,
        int metadata) {
        if (metadata < 2 || metadata > 5 || icon == null) return false;
        double inset = 0.05000000074505806D;
        float minU = icon.getMinU();
        float minV = icon.getMinV();
        float maxU = icon.getMaxU();
        float maxV = icon.getMaxV();
        if (metadata == 5) {
            vertex(output, x + inset, y + 1.0D, z + 1.0D, minU, minV, 1.0F, 1.0F, 1.0F);
            vertex(output, x + inset, y, z + 1.0D, minU, maxV, 1.0F, 1.0F, 1.0F);
            vertex(output, x + inset, y, z, maxU, maxV, 1.0F, 1.0F, 1.0F);
            vertex(output, x + inset, y + 1.0D, z, maxU, minV, 1.0F, 1.0F, 1.0F);
        } else if (metadata == 4) {
            vertex(output, x + 1.0D - inset, y, z + 1.0D, maxU, maxV, 1.0F, 1.0F, 1.0F);
            vertex(output, x + 1.0D - inset, y + 1.0D, z + 1.0D, maxU, minV, 1.0F, 1.0F, 1.0F);
            vertex(output, x + 1.0D - inset, y + 1.0D, z, minU, minV, 1.0F, 1.0F, 1.0F);
            vertex(output, x + 1.0D - inset, y, z, minU, maxV, 1.0F, 1.0F, 1.0F);
        } else if (metadata == 3) {
            vertex(output, x + 1.0D, y, z + inset, maxU, maxV, 1.0F, 1.0F, 1.0F);
            vertex(output, x + 1.0D, y + 1.0D, z + inset, maxU, minV, 1.0F, 1.0F, 1.0F);
            vertex(output, x, y + 1.0D, z + inset, minU, minV, 1.0F, 1.0F, 1.0F);
            vertex(output, x, y, z + inset, minU, maxV, 1.0F, 1.0F, 1.0F);
        } else {
            vertex(output, x + 1.0D, y + 1.0D, z + 1.0D - inset, minU, minV, 1.0F, 1.0F, 1.0F);
            vertex(output, x + 1.0D, y, z + 1.0D - inset, minU, maxV, 1.0F, 1.0F, 1.0F);
            vertex(output, x, y, z + 1.0D - inset, maxU, maxV, 1.0F, 1.0F, 1.0F);
            vertex(output, x, y + 1.0D, z + 1.0D - inset, maxU, minV, 1.0F, 1.0F, 1.0F);
        }
        return true;
    }

    private boolean appendRail(
        GhostModelContext context,
        GhostMesh.Builder output,
        BlockRailBase rail,
        int metadata) {
        IIcon icon = rail.getIcon(0, metadata);
        if (icon == null) return false;
        int blockX = Math.toIntExact(context.getLocalX());
        int blockY = Math.toIntExact(context.getLocalY());
        int blockZ = Math.toIntExact(context.getLocalZ());
        int shape = rail.getBasicRailMetadata(access, null, blockX, blockY, blockZ);
        if (shape < 0 || shape > (rail.isFlexibleRail(access, blockX, blockY, blockZ) ? 9 : 5)) return false;
        double x = context.getLocalX() % 16L;
        double y = context.getLocalY() % 16L;
        double z = context.getLocalZ() % 16L;
        return appendRailGeometry(output, icon, x, y, z, shape);
    }

    static boolean appendRailGeometry(
        GhostMesh.Builder output,
        IIcon icon,
        double x,
        double y,
        double z,
        int shape) {
        if (shape < 0 || shape > 9 || icon == null) return false;
        double[] px = { x + 1.0D, x + 1.0D, x, x };
        double[] pz = { z, z + 1.0D, z + 1.0D, z };
        double[] py = { y + 0.0625D, y + 0.0625D, y + 0.0625D, y + 0.0625D };
        if (shape == 1 || shape == 2 || shape == 3 || shape == 7) {
            px = new double[] { x + 1.0D, x, x, x + 1.0D };
            pz = new double[] { z + 1.0D, z + 1.0D, z, z };
        } else if (shape == 8) {
            px = new double[] { x, x, x + 1.0D, x + 1.0D };
            pz = new double[] { z + 1.0D, z, z, z + 1.0D };
        } else if (shape == 9) {
            px = new double[] { x, x + 1.0D, x + 1.0D, x };
            pz = new double[] { z, z, z + 1.0D, z + 1.0D };
        }
        if (shape == 2 || shape == 4) {
            py[0] += 1.0D;
            py[3] += 1.0D;
        } else if (shape == 3 || shape == 5) {
            py[1] += 1.0D;
            py[2] += 1.0D;
        }
        float[] u = { icon.getMaxU(), icon.getMaxU(), icon.getMinU(), icon.getMinU() };
        float[] v = { icon.getMinV(), icon.getMaxV(), icon.getMaxV(), icon.getMinV() };
        for (int index = 0; index < 4; index++) {
            vertex(output, px[index], py[index], pz[index], u[index], v[index], 1.0F, 1.0F, 1.0F);
        }
        for (int index = 3; index >= 0; index--) {
            vertex(output, px[index], py[index], pz[index], u[index], v[index], 1.0F, 1.0F, 1.0F);
        }
        return true;
    }

    private static boolean appendTorch(
        GhostModelContext context,
        GhostMesh.Builder output,
        Block block,
        int metadata) {
        IIcon icon = block.getIcon(0, 0);
        if (icon == null) return false;
        double x = context.getLocalX() % 16L;
        double y = context.getLocalY() % 16L;
        double z = context.getLocalZ() % 16L;
        return appendTorchGeometry(output, icon, x, y, z, metadata);
    }

    static boolean appendTorchGeometry(
        GhostMesh.Builder output,
        IIcon icon,
        double x,
        double y,
        double z,
        int metadata) {
        if (icon == null) return false;
        double lean = 0.4000000059604645D;
        double inset = 0.5D - lean;
        double lift = 0.20000000298023224D;
        if (metadata == 1) return appendTorchAtAngle(output, icon, x - inset, y + lift, z, -lean, 0.0D);
        if (metadata == 2) return appendTorchAtAngle(output, icon, x + inset, y + lift, z, lean, 0.0D);
        if (metadata == 3) return appendTorchAtAngle(output, icon, x, y + lift, z - inset, 0.0D, -lean);
        if (metadata == 4) return appendTorchAtAngle(output, icon, x, y + lift, z + inset, 0.0D, lean);
        return appendTorchAtAngle(output, icon, x, y, z, 0.0D, 0.0D);
    }

    static boolean appendTorchAtAngle(
        GhostMesh.Builder output,
        IIcon icon,
        double x,
        double y,
        double z,
        double leanX,
        double leanZ) {
        float minU = icon.getMinU();
        float minV = icon.getMinV();
        float maxU = icon.getMaxU();
        float maxV = icon.getMaxV();
        float topMinU = icon.getInterpolatedU(7.0D);
        float topMinV = icon.getInterpolatedV(6.0D);
        float topMaxU = icon.getInterpolatedU(9.0D);
        float topMaxV = icon.getInterpolatedV(8.0D);
        float bottomMinU = icon.getInterpolatedU(7.0D);
        float bottomMinV = icon.getInterpolatedV(13.0D);
        float bottomMaxU = icon.getInterpolatedU(9.0D);
        float bottomMaxV = icon.getInterpolatedV(15.0D);
        x += 0.5D;
        z += 0.5D;
        double minX = x - 0.5D;
        double maxX = x + 0.5D;
        double minZ = z - 0.5D;
        double maxZ = z + 0.5D;
        double radius = 0.0625D;
        double top = 0.625D;
        vertex(output, x + leanX * (1.0D - top) - radius, y + top, z + leanZ * (1.0D - top) - radius,
            topMinU, topMinV, 1.0F, 1.0F, 1.0F);
        vertex(output, x + leanX * (1.0D - top) - radius, y + top, z + leanZ * (1.0D - top) + radius,
            topMinU, topMaxV, 1.0F, 1.0F, 1.0F);
        vertex(output, x + leanX * (1.0D - top) + radius, y + top, z + leanZ * (1.0D - top) + radius,
            topMaxU, topMaxV, 1.0F, 1.0F, 1.0F);
        vertex(output, x + leanX * (1.0D - top) + radius, y + top, z + leanZ * (1.0D - top) - radius,
            topMaxU, topMinV, 1.0F, 1.0F, 1.0F);
        vertex(output, x + radius + leanX, y, z - radius + leanZ,
            bottomMaxU, bottomMinV, 1.0F, 1.0F, 1.0F);
        vertex(output, x + radius + leanX, y, z + radius + leanZ,
            bottomMaxU, bottomMaxV, 1.0F, 1.0F, 1.0F);
        vertex(output, x - radius + leanX, y, z + radius + leanZ,
            bottomMinU, bottomMaxV, 1.0F, 1.0F, 1.0F);
        vertex(output, x - radius + leanX, y, z - radius + leanZ,
            bottomMinU, bottomMinV, 1.0F, 1.0F, 1.0F);
        vertex(output, x - radius, y + 1.0D, minZ, minU, minV, 1.0F, 1.0F, 1.0F);
        vertex(output, x - radius + leanX, y, minZ + leanZ, minU, maxV, 1.0F, 1.0F, 1.0F);
        vertex(output, x - radius + leanX, y, maxZ + leanZ, maxU, maxV, 1.0F, 1.0F, 1.0F);
        vertex(output, x - radius, y + 1.0D, maxZ, maxU, minV, 1.0F, 1.0F, 1.0F);
        vertex(output, x + radius, y + 1.0D, maxZ, minU, minV, 1.0F, 1.0F, 1.0F);
        vertex(output, x + leanX + radius, y, maxZ + leanZ, minU, maxV, 1.0F, 1.0F, 1.0F);
        vertex(output, x + leanX + radius, y, minZ + leanZ, maxU, maxV, 1.0F, 1.0F, 1.0F);
        vertex(output, x + radius, y + 1.0D, minZ, maxU, minV, 1.0F, 1.0F, 1.0F);
        vertex(output, minX, y + 1.0D, z + radius, minU, minV, 1.0F, 1.0F, 1.0F);
        vertex(output, minX + leanX, y, z + radius + leanZ, minU, maxV, 1.0F, 1.0F, 1.0F);
        vertex(output, maxX + leanX, y, z + radius + leanZ, maxU, maxV, 1.0F, 1.0F, 1.0F);
        vertex(output, maxX, y + 1.0D, z + radius, maxU, minV, 1.0F, 1.0F, 1.0F);
        vertex(output, maxX, y + 1.0D, z - radius, minU, minV, 1.0F, 1.0F, 1.0F);
        vertex(output, maxX + leanX, y, z - radius + leanZ, minU, maxV, 1.0F, 1.0F, 1.0F);
        vertex(output, minX + leanX, y, z - radius + leanZ, maxU, maxV, 1.0F, 1.0F, 1.0F);
        vertex(output, minX, y + 1.0D, z - radius, maxU, minV, 1.0F, 1.0F, 1.0F);
        return true;
    }

    private static void appendCrossedQuads(
        GhostMesh.Builder out,
        IIcon icon,
        double x,
        double y,
        double z,
        float red,
        float green,
        float blue) {
        float minU = icon.getMinU();
        float minV = icon.getMinV();
        float maxU = icon.getMaxU();
        float maxV = icon.getMaxV();
        double minX = x + 0.05D;
        double maxX = x + 0.95D;
        double minZ = z + 0.05D;
        double maxZ = z + 0.95D;
        vertex(out, minX, y + 1.0D, minZ, minU, minV, red, green, blue);
        vertex(out, minX, y, minZ, minU, maxV, red, green, blue);
        vertex(out, maxX, y, maxZ, maxU, maxV, red, green, blue);
        vertex(out, maxX, y + 1.0D, maxZ, maxU, minV, red, green, blue);
        vertex(out, maxX, y + 1.0D, maxZ, minU, minV, red, green, blue);
        vertex(out, maxX, y, maxZ, minU, maxV, red, green, blue);
        vertex(out, minX, y, minZ, maxU, maxV, red, green, blue);
        vertex(out, minX, y + 1.0D, minZ, maxU, minV, red, green, blue);
        vertex(out, minX, y + 1.0D, maxZ, minU, minV, red, green, blue);
        vertex(out, minX, y, maxZ, minU, maxV, red, green, blue);
        vertex(out, maxX, y, minZ, maxU, maxV, red, green, blue);
        vertex(out, maxX, y + 1.0D, minZ, maxU, minV, red, green, blue);
        vertex(out, maxX, y + 1.0D, minZ, minU, minV, red, green, blue);
        vertex(out, maxX, y, minZ, minU, maxV, red, green, blue);
        vertex(out, minX, y, maxZ, maxU, maxV, red, green, blue);
        vertex(out, minX, y + 1.0D, maxZ, maxU, minV, red, green, blue);
    }

    private boolean appendDoublePlant(
        GhostModelContext context,
        GhostMesh.Builder output,
        BlockDoublePlant plant,
        int metadata) {
        int x = Math.toIntExact(context.getLocalX());
        int y = Math.toIntExact(context.getLocalY());
        int z = Math.toIntExact(context.getLocalZ());
        boolean upper = BlockDoublePlant.func_149887_c(metadata);
        int type;
        if (upper) {
            if (access.getBlock(x, y - 1, z) != plant) {
                return false;
            }
            type = BlockDoublePlant.func_149890_d(access.getBlockMetadata(x, y - 1, z));
        } else {
            type = BlockDoublePlant.func_149890_d(metadata);
        }
        IIcon icon = plant.func_149888_a(upper, type);
        if (icon == null) {
            return false;
        }
        int color = plant.colorMultiplier(access, x, y, z);
        float red = (color >> 16 & 255) / 255.0F;
        float green = (color >> 8 & 255) / 255.0F;
        float blue = (color & 255) / 255.0F;
        if (EntityRenderer.anaglyphEnable) {
            float anaglyphRed = (red * 30.0F + green * 59.0F + blue * 11.0F) / 100.0F;
            float anaglyphGreen = (red * 30.0F + green * 70.0F) / 100.0F;
            float anaglyphBlue = (red * 30.0F + blue * 70.0F) / 100.0F;
            red = anaglyphRed;
            green = anaglyphGreen;
            blue = anaglyphBlue;
        }
        long random = (long) (x * 3129871) ^ (long) z * 116129781L;
        random = random * random * 42317861L + random * 11L;
        double offsetX = ((double) ((float) (random >> 16 & 15L) / 15.0F) - 0.5D) * 0.3D;
        double offsetZ = ((double) ((float) (random >> 24 & 15L) / 15.0F) - 0.5D) * 0.3D;
        double cellX = (x & 15) + offsetX;
        double cellY = y & 15;
        double cellZ = (z & 15) + offsetZ;
        appendCrossedQuads(output, icon, cellX, cellY, cellZ, red, green, blue);
        if (upper && type == 0) {
            return appendSunflower(output, plant, random, cellX, cellY, cellZ, red, green, blue);
        }
        return true;
    }

    private static boolean appendSunflower(
        GhostMesh.Builder output,
        BlockDoublePlant plant,
        long random,
        double x,
        double y,
        double z,
        float red,
        float green,
        float blue) {
        if (plant.sunflowerIcons == null
            || plant.sunflowerIcons.length < 2
            || plant.sunflowerIcons[0] == null
            || plant.sunflowerIcons[1] == null) {
            return false;
        }
        double angle = Math.cos((double) random * 0.8D) * Math.PI * 0.1D;
        double cosine = Math.cos(angle);
        double sine = Math.sin(angle);
        double xTopLeft = 0.5D - 0.05D * cosine + 0.5D * sine;
        double zTopLeft = 0.5D - 0.5D * cosine - 0.05D * sine;
        double xTopRight = 0.5D - 0.05D * cosine - 0.5D * sine;
        double zTopRight = 0.5D + 0.5D * cosine - 0.05D * sine;
        double xBottomRight = 0.5D + 0.3D * cosine - 0.5D * sine;
        double zBottomRight = 0.5D + 0.5D * cosine + 0.3D * sine;
        double xBottomLeft = 0.5D + 0.3D * cosine + 0.5D * sine;
        double zBottomLeft = 0.5D - 0.5D * cosine + 0.3D * sine;
        IIcon front = plant.sunflowerIcons[0];
        vertex(output, x + xTopLeft, y + 1.0D, z + zTopLeft,
            front.getMinU(), front.getMaxV(), red, green, blue);
        vertex(output, x + xTopRight, y + 1.0D, z + zTopRight,
            front.getMaxU(), front.getMaxV(), red, green, blue);
        vertex(output, x + xBottomRight, y, z + zBottomRight,
            front.getMaxU(), front.getMinV(), red, green, blue);
        vertex(output, x + xBottomLeft, y, z + zBottomLeft,
            front.getMinU(), front.getMinV(), red, green, blue);
        IIcon back = plant.sunflowerIcons[1];
        vertex(output, x + xTopRight, y + 1.0D, z + zTopRight,
            back.getMinU(), back.getMaxV(), red, green, blue);
        vertex(output, x + xTopLeft, y + 1.0D, z + zTopLeft,
            back.getMaxU(), back.getMaxV(), red, green, blue);
        vertex(output, x + xBottomLeft, y, z + zBottomLeft,
            back.getMaxU(), back.getMinV(), red, green, blue);
        vertex(output, x + xBottomRight, y, z + zBottomRight,
            back.getMinU(), back.getMinV(), red, green, blue);
        return true;
    }

    private static void vertex(GhostMesh.Builder out, double x, double y, double z, float u, float v,
        float red, float green, float blue) {
        out.vertex((float) x, (float) y, (float) z, u, v, red, green, blue, GHOST_ALPHA);
    }
}
