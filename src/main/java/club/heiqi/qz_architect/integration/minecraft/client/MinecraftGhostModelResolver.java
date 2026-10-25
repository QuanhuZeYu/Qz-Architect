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
import net.minecraft.block.BlockBed;
import net.minecraft.block.BlockFence;
import net.minecraft.block.BlockGrass;
import net.minecraft.block.BlockLever;
import net.minecraft.block.BlockPane;
import net.minecraft.block.BlockPistonBase;
import net.minecraft.block.BlockRailBase;
import net.minecraft.block.BlockRotatedPillar;
import net.minecraft.block.BlockStairs;
import net.minecraft.block.BlockWall;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.EntityRenderer;
import net.minecraft.init.Blocks;
import net.minecraft.util.IIcon;

/** 将明确支持的 Minecraft 模型提取为渲染器无关的四边形。 */
@SideOnly(Side.CLIENT)
public final class MinecraftGhostModelResolver implements GhostModelResolver {

    // 全息不透明度由绘制阶段统一调制；几何缓存只保存模型自身的 alpha。
    private static final float GHOST_ALPHA = 1.0F;
    private static final int[] OFFSET_X = { 0, 0, 0, 0, -1, 1 };
    private static final int[] OFFSET_Y = { -1, 1, 0, 0, 0, 0 };
    private static final int[] OFFSET_Z = { 0, 0, -1, 1, 0, 0 };

    private final Set<BlueprintState> reportedFailures = new HashSet<BlueprintState>();
    /** 已经报过"没有精确适配器"的方块（渲染类型 + 内容 ID，理由见 {@link UnsupportedGhostBlocks}）。 */
    private final UnsupportedGhostBlocks reportedUnsupported = new UnsupportedGhostBlocks();
    private BlueprintBlockAccess access;
    private GhostStateView accessStates;
    private final club.heiqi.qz_architect.integration.minecraft.MinecraftContentRules rules;

    public MinecraftGhostModelResolver(club.heiqi.qz_architect.integration.minecraft.MinecraftContentRules rules) {
        this.rules = java.util.Objects.requireNonNull(rules, "rules");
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
            int renderType = block.getRenderType();
            GhostMesh.Builder blockOutput = GhostMesh.builder();
            boolean supported;
            if (VanillaTileGhostModels.supports(block)) {
                supported = VanillaTileGhostModels.append(context, blockOutput, access, block, resolved.getMetadata());
            } else if (VanillaNaturalGhostModels.supports(block)) {
                supported = VanillaNaturalGhostModels.append(context, blockOutput, access, block, resolved.getMetadata());
            } else if (VanillaRedstoneGhostModels.supports(block)) {
                supported = VanillaRedstoneGhostModels.append(context, blockOutput, access, block, resolved.getMetadata());
            } else if (VanillaUtilityGhostModels.supports(block)) {
                supported = VanillaUtilityGhostModels.append(context, blockOutput, access, block, resolved.getMetadata());
            } else if (renderType == 0) {
                supported = appendCuboid(context, blockOutput, block);
            } else if (renderType == 1) {
                supported = appendCrossedSquares(context, blockOutput, block, resolved.getMetadata());
            } else if (renderType == 2) {
                supported = appendTorch(context, blockOutput, block, resolved.getMetadata());
            } else if (renderType == 7) {
                supported = VanillaShapedGhostModels.appendDoor(
                    context, blockOutput, access, block);
            } else if (renderType == 8) {
                supported = appendLadder(context, blockOutput, block, resolved.getMetadata());
            } else if (renderType == 9 && block instanceof BlockRailBase) {
                supported = appendRail(
                    context,
                    blockOutput,
                    (BlockRailBase) block,
                    resolved.getMetadata());
            } else if (renderType == 10 && block instanceof BlockStairs) {
                supported = VanillaShapedGhostModels.appendStairs(
                    context, blockOutput, access, (BlockStairs) block);
            } else if (renderType == 11 && block instanceof BlockFence) {
                supported = VanillaConnectedGhostModels.appendFence(
                    context, blockOutput, access, (BlockFence) block);
            } else if (renderType == 12 && block instanceof BlockLever) {
                supported = VanillaMechanicalGhostModels.appendLever(
                    context, blockOutput, access, (BlockLever) block, resolved.getMetadata());
            } else if (renderType == 14 && block instanceof BlockBed) {
                supported = VanillaMechanicalGhostModels.appendBed(
                    context, blockOutput, access, (BlockBed) block, resolved.getMetadata());
            } else if (renderType == 16 && block instanceof BlockPistonBase) {
                supported = VanillaMechanicalGhostModels.appendPistonBase(
                    context, blockOutput, access, (BlockPistonBase) block, resolved.getMetadata());
            } else if (renderType == 18 && block instanceof BlockPane) {
                supported = VanillaConnectedGhostModels.appendPane(
                    context, blockOutput, access, (BlockPane) block);
            } else if (renderType == 31 && block instanceof BlockRotatedPillar) {
                supported = appendPillar(context, blockOutput, (BlockRotatedPillar) block, resolved.getMetadata());
            } else if (renderType == 32 && block instanceof BlockWall) {
                supported = VanillaConnectedGhostModels.appendWall(
                    context, blockOutput, access, (BlockWall) block);
            } else if (renderType == 40 && block instanceof BlockDoublePlant) {
                supported = appendDoublePlant(
                    context,
                    blockOutput,
                    (BlockDoublePlant) block,
                    resolved.getMetadata());
            } else if (renderType == 41 && block instanceof BlockPane) {
                supported = VanillaConnectedGhostModels.appendStainedGlassPane(
                    context, blockOutput, access, (BlockPane) block);
            } else {
                if (reportedUnsupported.firstTime(renderType, state.getType())) {
                    QzArchitect.LOG.info(
                        "No exact ghost adapter for render type {} ({});"
                            + " other states of this block stay silent",
                        Integer.valueOf(renderType),
                        state);
                }
                return false;
            }
            if (!supported) {
                return false;
            }
            output.append(blockOutput.build());
            return true;
        } catch (RuntimeException | LinkageError failure) {
            if (reportedFailures.add(state)) {
                QzArchitect.LOG.warn("Ghost model adapter rejected " + state, failure);
            }
            return false;
        }
    }

    /**
     * 原版柱状模型的低两位由 getIcon(side, metadata) 选择品种，轴位选择端面和树皮走向。
     * Y 轴与全树皮不旋转；X 轴旋转上下及 Z 两侧，Z 轴旋转 X 两侧。
     * 只处理已由规则解析成功的 BlockRotatedPillar，不为未知 renderType 猜测立方体。
     */
    private boolean appendPillar(
        GhostModelContext context, GhostMesh.Builder output, BlockRotatedPillar pillar, int metadata) {
        if (metadata < 0 || metadata > 15) return false;
        int[] rotations = new int[6];
        switch (metadata & 12) {
            case 4:
                rotations[0] = rotations[1] = rotations[2] = rotations[3] = 1;
                break;
            case 8:
                rotations[4] = rotations[5] = 1;
                break;
            case 0: // Y 轴。
            case 12: // 全树皮没有端面，也没有轴向旋转。
                break;
            default:
                return false;
        }
        return appendCuboid(context, output, pillar, metadata, rotations);
    }

    private boolean appendCuboid(GhostModelContext context, GhostMesh.Builder output, Block block) {
        return appendCuboid(context, output, block, 0, null);
    }

    private boolean appendCuboid(
        GhostModelContext context, GhostMesh.Builder output, Block block, int metadata, int[] rotations) {
        int x = Math.toIntExact(context.getLocalX());
        int y = Math.toIntExact(context.getLocalY());
        int z = Math.toIntExact(context.getLocalZ());
        double oldMinX = block.getBlockBoundsMinX();
        double oldMinY = block.getBlockBoundsMinY();
        double oldMinZ = block.getBlockBoundsMinZ();
        double oldMaxX = block.getBlockBoundsMaxX();
        double oldMaxY = block.getBlockBoundsMaxY();
        double oldMaxZ = block.getBlockBoundsMaxZ();
        try {
            block.setBlockBoundsBasedOnState(access, x, y, z);
            double minX = block.getBlockBoundsMinX();
            double minY = block.getBlockBoundsMinY();
            double minZ = block.getBlockBoundsMinZ();
            double maxX = block.getBlockBoundsMaxX();
            double maxY = block.getBlockBoundsMaxY();
            double maxZ = block.getBlockBoundsMaxZ();
            if (!validBounds(minX, minY, minZ, maxX, maxY, maxZ)) {
                return false;
            }

            IIcon[] icons = new IIcon[6];
            boolean[] visible = new boolean[6];
            for (int side = 0; side < 6; side++) {
                icons[side] = rotations == null ? block.getIcon(access, x, y, z, side)
                    : block.getIcon(side, metadata);
                if (icons[side] == null) {
                    return false;
                }
                visible[side] = block.shouldSideBeRendered(
                    access,
                    x + OFFSET_X[side],
                    y + OFFSET_Y[side],
                    z + OFFSET_Z[side],
                    side);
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
            boolean grass = block == Blocks.grass;
            int cellX = x & 15;
            int cellY = y & 15;
            int cellZ = z & 15;
            if (rotations != null) {
                for (int side = 0; side < 6; side++) {
                    if (!visible[side]) continue;
                    float shade = side == 0 ? 0.5F : side == 1 ? 1.0F : side < 4 ? 0.8F : 0.6F;
                    // 共用 helper 的未旋转 X 面以向外观察定 U；柱状端面沿方块自身方向取纹理。
                    boolean flip = side >= 4 && rotations[side] == 0;
                    VanillaMechanicalGhostModels.appendFace(output, side, icons[side], cellX, cellY, cellZ,
                        minX, minY, minZ, maxX, maxY, maxZ, rotations[side], flip,
                        red * shade, green * shade, blue * shade);
                }
                return true;
            }
            if (visible[0]) {
                appendY(output, icons[0], cellX, cellY, cellZ, minX, minY, minZ, maxX, maxZ, false,
                    grass ? 0.5F : red * 0.5F,
                    grass ? 0.5F : green * 0.5F,
                    grass ? 0.5F : blue * 0.5F);
            }
            if (visible[1]) {
                appendY(output, icons[1], cellX, cellY, cellZ, minX, maxY, minZ, maxX, maxZ, true,
                    red, green, blue);
            }
            if (visible[2]) {
                appendZ(output, icons[2], cellX, cellY, cellZ, minX, minY, minZ, maxX, maxY, false,
                    grass ? 0.8F : red * 0.8F,
                    grass ? 0.8F : green * 0.8F,
                    grass ? 0.8F : blue * 0.8F);
                if (useGrassOverlay(icons[2])) {
                    appendZ(output, BlockGrass.getIconSideOverlay(), cellX, cellY, cellZ,
                        minX, minY, minZ, maxX, maxY, false,
                        red * 0.8F, green * 0.8F, blue * 0.8F);
                }
            }
            if (visible[3]) {
                appendZ(output, icons[3], cellX, cellY, cellZ, minX, minY, maxZ, maxX, maxY, true,
                    grass ? 0.8F : red * 0.8F,
                    grass ? 0.8F : green * 0.8F,
                    grass ? 0.8F : blue * 0.8F);
                if (useGrassOverlay(icons[3])) {
                    appendZ(output, BlockGrass.getIconSideOverlay(), cellX, cellY, cellZ,
                        minX, minY, maxZ, maxX, maxY, true,
                        red * 0.8F, green * 0.8F, blue * 0.8F);
                }
            }
            if (visible[4]) {
                appendX(output, icons[4], cellX, cellY, cellZ, minX, minY, minZ, maxY, maxZ, false,
                    grass ? 0.6F : red * 0.6F,
                    grass ? 0.6F : green * 0.6F,
                    grass ? 0.6F : blue * 0.6F);
                if (useGrassOverlay(icons[4])) {
                    appendX(output, BlockGrass.getIconSideOverlay(), cellX, cellY, cellZ,
                        minX, minY, minZ, maxY, maxZ, false,
                        red * 0.6F, green * 0.6F, blue * 0.6F);
                }
            }
            if (visible[5]) {
                appendX(output, icons[5], cellX, cellY, cellZ, maxX, minY, minZ, maxY, maxZ, true,
                    grass ? 0.6F : red * 0.6F,
                    grass ? 0.6F : green * 0.6F,
                    grass ? 0.6F : blue * 0.6F);
                if (useGrassOverlay(icons[5])) {
                    appendX(output, BlockGrass.getIconSideOverlay(), cellX, cellY, cellZ,
                        maxX, minY, minZ, maxY, maxZ, true,
                        red * 0.6F, green * 0.6F, blue * 0.6F);
                }
            }
            return true;
        } finally {
            block.setBlockBounds(
                (float) oldMinX,
                (float) oldMinY,
                (float) oldMinZ,
                (float) oldMaxX,
                (float) oldMaxY,
                (float) oldMaxZ);
        }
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

    private static void appendY(
        GhostMesh.Builder out,
        IIcon icon,
        int cellX,
        int cellY,
        int cellZ,
        double minX,
        double y,
        double minZ,
        double maxX,
        double maxZ,
        boolean top,
        float red,
        float green,
        float blue) {
        float u0 = icon.getInterpolatedU(minX * 16.0D);
        float u1 = icon.getInterpolatedU(maxX * 16.0D);
        float v0 = icon.getInterpolatedV(minZ * 16.0D);
        float v1 = icon.getInterpolatedV(maxZ * 16.0D);
        if (top) {
            vertex(out, cellX + maxX, cellY + y, cellZ + maxZ, u1, v1, red, green, blue);
            vertex(out, cellX + maxX, cellY + y, cellZ + minZ, u1, v0, red, green, blue);
            vertex(out, cellX + minX, cellY + y, cellZ + minZ, u0, v0, red, green, blue);
            vertex(out, cellX + minX, cellY + y, cellZ + maxZ, u0, v1, red, green, blue);
        } else {
            vertex(out, cellX + minX, cellY + y, cellZ + maxZ, u0, v1, red, green, blue);
            vertex(out, cellX + minX, cellY + y, cellZ + minZ, u0, v0, red, green, blue);
            vertex(out, cellX + maxX, cellY + y, cellZ + minZ, u1, v0, red, green, blue);
            vertex(out, cellX + maxX, cellY + y, cellZ + maxZ, u1, v1, red, green, blue);
        }
    }

    private static void appendZ(
        GhostMesh.Builder out,
        IIcon icon,
        int cellX,
        int cellY,
        int cellZ,
        double minX,
        double minY,
        double z,
        double maxX,
        double maxY,
        boolean south,
        float red,
        float green,
        float blue) {
        float u0 = icon.getInterpolatedU(minX * 16.0D);
        float u1 = icon.getInterpolatedU(maxX * 16.0D);
        float v0 = icon.getInterpolatedV((1.0D - maxY) * 16.0D);
        float v1 = icon.getInterpolatedV((1.0D - minY) * 16.0D);
        if (south) {
            vertex(out, cellX + minX, cellY + maxY, cellZ + z, u0, v0, red, green, blue);
            vertex(out, cellX + minX, cellY + minY, cellZ + z, u0, v1, red, green, blue);
            vertex(out, cellX + maxX, cellY + minY, cellZ + z, u1, v1, red, green, blue);
            vertex(out, cellX + maxX, cellY + maxY, cellZ + z, u1, v0, red, green, blue);
        } else {
            vertex(out, cellX + minX, cellY + maxY, cellZ + z, u1, v0, red, green, blue);
            vertex(out, cellX + maxX, cellY + maxY, cellZ + z, u0, v0, red, green, blue);
            vertex(out, cellX + maxX, cellY + minY, cellZ + z, u0, v1, red, green, blue);
            vertex(out, cellX + minX, cellY + minY, cellZ + z, u1, v1, red, green, blue);
        }
    }

    private static void appendX(
        GhostMesh.Builder out,
        IIcon icon,
        int cellX,
        int cellY,
        int cellZ,
        double x,
        double minY,
        double minZ,
        double maxY,
        double maxZ,
        boolean east,
        float red,
        float green,
        float blue) {
        float u0 = icon.getInterpolatedU(minZ * 16.0D);
        float u1 = icon.getInterpolatedU(maxZ * 16.0D);
        float v0 = icon.getInterpolatedV((1.0D - maxY) * 16.0D);
        float v1 = icon.getInterpolatedV((1.0D - minY) * 16.0D);
        if (east) {
            vertex(out, cellX + x, cellY + minY, cellZ + maxZ, u0, v1, red, green, blue);
            vertex(out, cellX + x, cellY + minY, cellZ + minZ, u1, v1, red, green, blue);
            vertex(out, cellX + x, cellY + maxY, cellZ + minZ, u1, v0, red, green, blue);
            vertex(out, cellX + x, cellY + maxY, cellZ + maxZ, u0, v0, red, green, blue);
        } else {
            vertex(out, cellX + x, cellY + maxY, cellZ + maxZ, u1, v0, red, green, blue);
            vertex(out, cellX + x, cellY + maxY, cellZ + minZ, u0, v0, red, green, blue);
            vertex(out, cellX + x, cellY + minY, cellZ + minZ, u0, v1, red, green, blue);
            vertex(out, cellX + x, cellY + minY, cellZ + maxZ, u1, v1, red, green, blue);
        }
    }

    private static void vertex(
        GhostMesh.Builder out,
        double x,
        double y,
        double z,
        float u,
        float v,
        float red,
        float green,
        float blue) {
        out.vertex((float) x, (float) y, (float) z, u, v, red, green, blue, GHOST_ALPHA);
    }

    private static boolean validBounds(
        double minX,
        double minY,
        double minZ,
        double maxX,
        double maxY,
        double maxZ) {
        return finite(minX) && finite(minY) && finite(minZ) && finite(maxX) && finite(maxY) && finite(maxZ)
            && minX >= 0.0D && minY >= 0.0D && minZ >= 0.0D
            && maxX <= 1.0D && maxY <= 1.0D && maxZ <= 1.0D
            && minX < maxX && minY < maxY && minZ < maxZ;
    }

    private static boolean finite(double value) {
        return !Double.isNaN(value) && !Double.isInfinite(value);
    }

    private static boolean useGrassOverlay(IIcon icon) {
        return Minecraft.isFancyGraphicsEnabled() && "grass_side".equals(icon.getIconName());
    }
}
