package club.heiqi.qz_architect.client.appearance;

import net.minecraft.block.Block;
import net.minecraft.block.BlockPistonBase;
import net.minecraft.block.BlockRedstoneRepeater;
import net.minecraft.block.BlockRedstoneWire;
import net.minecraft.block.BlockTripWire;
import net.minecraft.init.Blocks;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.Direction;
import net.minecraft.util.IIcon;
import net.minecraftforge.common.util.ForgeDirection;

import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;

/** 原版红石部件的纯网格贡献者；连接来自蓝图快照，部件形状由局部数值几何表达。 */
@SideOnly(Side.CLIENT)
final class VanillaRedstoneGhostModels {

    private static final double PIXEL = 1.0D / 16.0D;
    private static final double LAYER_OFFSET = 1.0D / 4096.0D;
    private static final int[][] PRISM_FACES = { { 0, 1, 5, 4 }, { 2, 6, 7, 3 }, { 0, 2, 3, 1 }, { 4, 5, 7, 6 },
        { 0, 4, 6, 2 }, { 1, 3, 7, 5 } };

    private VanillaRedstoneGhostModels() {}

    enum Model {

        WIRE,
        DIODE,
        PISTON_HEAD,
        GATE,
        HOOK,
        TRIPWIRE;

        boolean append(ModelContext ctx, AppearanceMesh.Builder out, BlockAccess access, Block block, int metadata) {
            switch (this) {
                case WIRE:
                    appendWire(ctx, out, access, metadata);
                    break;
                case PISTON_HEAD:
                    appendPistonHead(ctx, out, block, metadata);
                    break;
                case TRIPWIRE:
                    appendTripwire(ctx, out, access, block, metadata);
                    break;
                default:
                    AppearanceMesh.Builder local = AppearanceMesh.builder();
                    appendHorizontal(ctx, local, access, block, metadata);
                    VanillaGhostGeometry.rotateY(ctx, out, local.build(), metadata & 3);
                    break;
            }
            return true;
        }

        private void appendHorizontal(ModelContext ctx, AppearanceMesh.Builder out, BlockAccess access, Block block,
            int metadata) {
            switch (this) {
                case GATE:
                    appendGate(ctx, out, access, block, metadata);
                    break;
                case HOOK:
                    appendHook(ctx, out, access, block, metadata);
                    break;
                case DIODE:
                    appendDiode(ctx, out, access, block, metadata);
                    break;
                default:
                    throw new IllegalStateException("Ghost model has no horizontal form");
            }
        }
    }

    static Model select(Block block) {
        if (block == Blocks.redstone_wire) return Model.WIRE;
        if (block == Blocks.unpowered_repeater || block == Blocks.powered_repeater
            || block == Blocks.unpowered_comparator
            || block == Blocks.powered_comparator) return Model.DIODE;
        if (block == Blocks.piston_head) return Model.PISTON_HEAD;
        if (block == Blocks.fence_gate) return Model.GATE;
        if (block == Blocks.tripwire_hook) return Model.HOOK;
        if (block == Blocks.tripwire) return Model.TRIPWIRE;
        return null;
    }

    private static void appendWire(ModelContext ctx, AppearanceMesh.Builder out, BlockAccess access, int metadata) {
        int x = Math.toIntExact(ctx.getLocalX());
        int y = Math.toIntExact(ctx.getLocalY());
        int z = Math.toIntExact(ctx.getLocalZ());
        boolean[] connected = new boolean[4];
        boolean[] climbing = new boolean[4];
        boolean clearAbove = !access.getBlock(x, y + 1, z)
            .isBlockNormalCube();
        findWireConnections(access, x, y, z, clearAbove, connected, climbing);
        int color = appendWireFloor(ctx, out, connected, metadata);
        appendWireClimbs(ctx, out, climbing, color);
    }

    private static void findWireConnections(BlockAccess access, int x, int y, int z, boolean clearAbove,
        boolean[] connected, boolean[] climbing) {
        for (int direction = 0; direction < 4; direction++) {
            int nx = x + Direction.offsetX[direction];
            int nz = z + Direction.offsetZ[direction];
            boolean solid = access.getBlock(nx, y, nz)
                .isBlockNormalCube();
            connected[direction] = BlockRedstoneWire.isPowerProviderOrWire(access, nx, y, nz, direction)
                || !solid && BlockRedstoneWire.isPowerProviderOrWire(access, nx, y - 1, nz, -1)
                || clearAbove && solid && BlockRedstoneWire.isPowerProviderOrWire(access, nx, y + 1, nz, -1);
            climbing[direction] = clearAbove && solid && access.getBlock(nx, y + 1, nz) == Blocks.redstone_wire;
        }
    }

    private static int appendWireFloor(ModelContext ctx, AppearanceMesh.Builder out, boolean[] connected,
        int metadata) {
        boolean alongX = (connected[1] || connected[3]) && !connected[0] && !connected[2];
        boolean alongZ = (connected[0] || connected[2]) && !connected[1] && !connected[3];
        boolean line = alongX || alongZ;
        double[][] points = wireFloorPoints(connected, line);
        double[][] uv = wireFloorUv(points, alongZ);
        IIcon base = BlockRedstoneWire.getRedstoneWireIcon(line ? "line" : "cross");
        IIcon overlay = BlockRedstoneWire.getRedstoneWireIcon(line ? "line_overlay" : "cross_overlay");
        int color = wireColor(metadata);
        appendWireLayers(ctx, out, base, overlay, points, uv, color);
        return color;
    }

    private static double[][] wireFloorPoints(boolean[] connected, boolean line) {
        double minX = line || connected[1] ? 0 : 5 * PIXEL;
        double maxX = line || connected[3] ? 1 : 11 * PIXEL;
        double minZ = line || connected[2] ? 0 : 5 * PIXEL;
        double maxZ = line || connected[0] ? 1 : 11 * PIXEL;
        return top(minX, PIXEL / 4, minZ, maxX, maxZ);
    }

    private static double[][] wireFloorUv(double[][] points, boolean alongZ) {
        double[][] uv = new double[4][2];
        for (int vertex = 0; vertex < 4; vertex++) {
            uv[vertex][0] = alongZ ? points[vertex][2] : points[vertex][0];
            uv[vertex][1] = alongZ ? points[vertex][0] : points[vertex][2];
        }
        return uv;
    }

    private static void appendWireClimbs(ModelContext ctx, AppearanceMesh.Builder out, boolean[] climbing, int color) {
        for (int direction = 0; direction < 4; direction++) {
            if (!climbing[direction]) continue;
            AppearanceMesh.Builder rise = AppearanceMesh.builder();
            double wall = 1 - PIXEL / 4;
            double height = 1 + 0.021875D;
            double[][] wallPoints = { { 0, 0, wall }, { 0, height, wall }, { 1, height, wall }, { 1, 0, wall } };
            appendWireLayers(
                ctx,
                rise,
                BlockRedstoneWire.getRedstoneWireIcon("line"),
                BlockRedstoneWire.getRedstoneWireIcon("line_overlay"),
                wallPoints,
                new double[][] { { 0, 1 }, { 1, 1 }, { 1, 0 }, { 0, 0 } },
                color);
            VanillaGhostGeometry.rotateY(ctx, out, rise.build(), direction);
        }
    }

    private static int wireColor(int metadata) {
        float strength = (metadata & 15) / 15.0F;
        float red = (metadata & 15) == 0 ? 0.3F : 0.4F + 0.6F * strength;
        float green = Math.max(0F, 0.7F * strength * strength - 0.5F);
        float blue = Math.max(0F, 0.6F * strength * strength - 0.7F);
        return ((int) (red * 255) << 16) | ((int) (green * 255) << 8) | (int) (blue * 255);
    }

    private static void appendWireLayers(ModelContext ctx, AppearanceMesh.Builder out, IIcon base, IIcon overlay,
        double[][] points, double[][] uv, int rgb) {
        VanillaGhostGeometry.quad(ctx, out, base, points, uv, rgb, true);
        // 叠加纹理与着色层留出微小间距，分离透明网格的深度层。
        double[] normal = normal(points);
        double length = Math.sqrt(normal[0] * normal[0] + normal[1] * normal[1] + normal[2] * normal[2]);
        double[][] upper = new double[4][3];
        for (int vertex = 0; vertex < 4; vertex++) {
            for (int axis = 0; axis < 3; axis++) {
                upper[vertex][axis] = points[vertex][axis] + normal[axis] / length * LAYER_OFFSET;
            }
        }
        VanillaGhostGeometry.quad(ctx, out, overlay, upper, uv, 0xFFFFFF, true);
    }

    private static void appendDiode(ModelContext ctx, AppearanceMesh.Builder out, BlockAccess access, Block block,
        int metadata) {
        // 中继器与比较器共用 type36 薄底板；side0 提供火把图标，底板侧面与底面使用石材纹理。
        IIcon stone = Blocks.double_stone_slab.getIcon(1, 0);
        for (int side = 0; side < 6; side++) {
            VanillaGhostGeometry
                .face(ctx, out, side == 1 ? block.getIcon(1, metadata) : stone, side, 0, 0, 0, 1, 2 * PIXEL, 1);
        }
        if (block == Blocks.unpowered_repeater || block == Blocks.powered_repeater) {
            IIcon torch = block.getIcon(0, 0);
            appendDiodeTorch(ctx, out, torch, 0.5D, 3 * PIXEL, -3 * PIXEL);
            double rear = 0.5D + BlockRedstoneRepeater.repeaterTorchOffset[(metadata & 12) >> 2];
            boolean locked = repeaterLocked(ctx, access, metadata);
            if (locked) {
                VanillaGhostGeometry.box(
                    ctx,
                    out,
                    Blocks.bedrock,
                    0,
                    2 * PIXEL,
                    2 * PIXEL,
                    rear - PIXEL,
                    14 * PIXEL,
                    4 * PIXEL,
                    rear + PIXEL);
            } else {
                appendDiodeTorch(ctx, out, torch, 0.5D, rear, -3 * PIXEL);
            }
        } else {
            IIcon torch = block.getIcon(0, metadata);
            appendDiodeTorch(ctx, out, torch, 5 * PIXEL, 12 * PIXEL, -3 * PIXEL);
            appendDiodeTorch(ctx, out, torch, 11 * PIXEL, 12 * PIXEL, -3 * PIXEL);
            boolean subtract = (metadata & 4) != 0;
            IIcon mode = (subtract ? Blocks.redstone_torch : Blocks.unlit_redstone_torch).getIcon(0, 0);
            appendDiodeTorch(ctx, out, mode, 0.5D, 3 * PIXEL, subtract ? -3 * PIXEL : -6 * PIXEL);
        }
    }

    private static boolean repeaterLocked(ModelContext ctx, BlockAccess access, int metadata) {
        int x = Math.toIntExact(ctx.getLocalX());
        int y = Math.toIntExact(ctx.getLocalY());
        int z = Math.toIntExact(ctx.getLocalZ());
        // 只考察垂直于中继器轴线、输出端朝向本格的二极管；比较器信号来自可信组件。
        for (int turn = 1; turn <= 3; turn += 2) {
            int direction = ((metadata & 3) + turn) & 3;
            int nx = x + Direction.offsetX[direction];
            int nz = z + Direction.offsetZ[direction];
            Block neighbor = access.getBlock(nx, y, nz);
            int state = access.getBlockMetadata(nx, y, nz);
            if ((state & 3) != direction) continue;
            if (neighbor == Blocks.powered_repeater) return true;
            if (neighbor == Blocks.powered_comparator || neighbor == Blocks.unpowered_comparator) {
                boolean powered = neighbor == Blocks.powered_comparator || (state & 8) != 0;
                if (comparatorOutput(ctx, access, nx, y, nz, powered) > 0) return true;
            }
        }
        return false;
    }

    private static int comparatorOutput(ModelContext ctx, BlockAccess access, int x, int y, int z, boolean powered) {
        NBTTagCompound fields = access.fields(x, y, z);
        if (fields == null) {
            if (!powered) return 0;
            throw new IllegalArgumentException("侧向比较器缺少外观电量字段");
        }
        if (!"Comparator".equals(fields.getString("id")) || !fields.hasKey("OutputSignal", 3)) {
            throw new IllegalArgumentException("侧向比较器组件身份或 OutputSignal 字段不合法");
        }
        int signal = fields.getInteger("OutputSignal");
        if (signal < 0 || signal > 15) throw new IllegalArgumentException("侧向比较器 OutputSignal 超出原版电量范围");
        return powered ? signal : 0;
    }

    private static void appendDiodeTorch(ModelContext ctx, AppearanceMesh.Builder out, IIcon icon, double centerX,
        double centerZ, double baseY) {
        // 细火把使用四张正交纹理面，保留资源包的透明轮廓；亮头端面取贴图中的帽顶区域。
        for (int axis = 0; axis < 2; axis++) {
            for (int sign = -1; sign <= 1; sign += 2) {
                double[][] points = diodeTorchSidePoints(axis, sign, centerX, centerZ, baseY);
                VanillaGhostGeometry.quad(ctx, out, icon, points, true);
            }
        }
        VanillaGhostGeometry.quad(
            ctx,
            out,
            icon,
            top(centerX - PIXEL, baseY + 10 * PIXEL, centerZ - PIXEL, centerX + PIXEL, centerZ + PIXEL),
            new double[][] { { 7 * PIXEL, 6 * PIXEL }, { 7 * PIXEL, 8 * PIXEL }, { 9 * PIXEL, 8 * PIXEL },
                { 9 * PIXEL, 6 * PIXEL } },
            0xFFFFFF,
            true);
        VanillaGhostGeometry.quad(
            ctx,
            out,
            icon,
            top(centerX - PIXEL, baseY, centerZ - PIXEL, centerX + PIXEL, centerZ + PIXEL),
            rect(7 * PIXEL, 13 * PIXEL, 9 * PIXEL, 15 * PIXEL),
            0xFFFFFF,
            true);
    }

    private static double[][] diodeTorchSidePoints(int axis, int sign, double centerX, double centerZ, double baseY) {
        double[][] points = new double[4][3];
        for (int vertex = 0; vertex < 4; vertex++) {
            double across = vertex == 0 || vertex == 3 ? -0.5D : 0.5D;
            points[vertex][0] = centerX + (axis == 0 ? sign * PIXEL : across);
            points[vertex][1] = baseY + (vertex < 2 ? 0 : 1);
            points[vertex][2] = centerZ + (axis == 0 ? across : sign * PIXEL);
        }
        return points;
    }

    private static void appendGate(ModelContext ctx, AppearanceMesh.Builder out, BlockAccess access, Block block,
        int metadata) {
        int x = Math.toIntExact(ctx.getLocalX());
        int y = Math.toIntExact(ctx.getLocalY());
        int z = Math.toIntExact(ctx.getLocalZ());
        boolean acrossX = (metadata & 1) == 0;
        boolean walls = gateBetweenWalls(access, x, y, z, acrossX);
        double lower = walls ? -3 * PIXEL : 0;
        appendGatePosts(ctx, out, block, metadata, lower);
        if ((metadata & 4) != 0) {
            appendOpenGateLeaves(ctx, out, block, metadata, lower);
        } else {
            appendClosedGateLeaves(ctx, out, block, metadata, lower);
        }
    }

    private static boolean gateBetweenWalls(BlockAccess access, int x, int y, int z, boolean acrossX) {
        return acrossX
            ? access.getBlock(x - 1, y, z) == Blocks.cobblestone_wall
                && access.getBlock(x + 1, y, z) == Blocks.cobblestone_wall
            : access.getBlock(x, y, z - 1) == Blocks.cobblestone_wall
                && access.getBlock(x, y, z + 1) == Blocks.cobblestone_wall;
    }

    private static void appendGatePosts(ModelContext ctx, AppearanceMesh.Builder out, Block block, int metadata,
        double lower) {
        for (int post = 0; post < 2; post++) {
            double minX = post == 0 ? 0 : 14 * PIXEL;
            VanillaGhostGeometry.box(
                ctx,
                out,
                block,
                metadata,
                minX,
                5 * PIXEL + lower,
                7 * PIXEL,
                minX + 2 * PIXEL,
                1 + lower,
                9 * PIXEL);
        }
    }

    private static void appendOpenGateLeaves(ModelContext ctx, AppearanceMesh.Builder out, Block block, int metadata,
        double lower) {
        for (int leaf = 0; leaf < 2; leaf++) {
            double minX = leaf == 0 ? 0 : 14 * PIXEL;
            VanillaGhostGeometry.box(
                ctx,
                out,
                block,
                metadata,
                minX,
                6 * PIXEL + lower,
                13 * PIXEL,
                minX + 2 * PIXEL,
                15 * PIXEL + lower,
                15 * PIXEL);
            for (int rail = 0; rail < 2; rail++) {
                double minY = (rail == 0 ? 6 : 12) * PIXEL + lower;
                VanillaGhostGeometry.box(
                    ctx,
                    out,
                    block,
                    metadata,
                    minX,
                    minY,
                    9 * PIXEL,
                    minX + 2 * PIXEL,
                    minY + 3 * PIXEL,
                    13 * PIXEL);
            }
        }
    }

    private static void appendClosedGateLeaves(ModelContext ctx, AppearanceMesh.Builder out, Block block, int metadata,
        double lower) {
        for (int leaf = 0; leaf < 2; leaf++) {
            double minX = (leaf == 0 ? 6 : 8) * PIXEL;
            VanillaGhostGeometry.box(
                ctx,
                out,
                block,
                metadata,
                minX,
                6 * PIXEL + lower,
                7 * PIXEL,
                minX + 2 * PIXEL,
                15 * PIXEL + lower,
                9 * PIXEL);
            double railX = (leaf == 0 ? 2 : 10) * PIXEL;
            for (int rail = 0; rail < 2; rail++) {
                double minY = (rail == 0 ? 6 : 12) * PIXEL + lower;
                VanillaGhostGeometry.box(
                    ctx,
                    out,
                    block,
                    metadata,
                    railX,
                    minY,
                    7 * PIXEL,
                    railX + 4 * PIXEL,
                    minY + 3 * PIXEL,
                    9 * PIXEL);
            }
        }
    }

    private static void appendPistonHead(ModelContext ctx, AppearanceMesh.Builder out, Block block, int metadata) {
        int facing = metadata & 7;
        if (facing >= 6) throw new IllegalArgumentException("Invalid vanilla piston head facing: " + facing);
        AppearanceMesh.Builder up = AppearanceMesh.builder();
        VanillaGhostGeometry.box(ctx, up, block, (metadata & 8) | 1, 0, 12 * PIXEL, 0, 1, 1, 1);
        IIcon shaft = BlockPistonBase.getPistonBaseIcon("piston_side");
        double[][] ring = { { 6 * PIXEL, 6 * PIXEL }, { 6 * PIXEL, 10 * PIXEL }, { 10 * PIXEL, 10 * PIXEL },
            { 10 * PIXEL, 6 * PIXEL } };
        // 静态伸出的杆长一格，向底座伸入四分之一格；只输出杆的四个侧面。
        for (int edge = 0; edge < 4; edge++) {
            double[] a = ring[edge];
            double[] b = ring[(edge + 1) & 3];
            VanillaGhostGeometry.quad(
                ctx,
                up,
                shaft,
                new double[][] { { a[0], -4 * PIXEL, a[1] }, { b[0], -4 * PIXEL, b[1] }, { b[0], 12 * PIXEL, b[1] },
                    { a[0], 12 * PIXEL, a[1] } },
                new double[][] { { 0, 0 }, { 0, 4 * PIXEL }, { 1, 4 * PIXEL }, { 1, 0 } },
                0xFFFFFF,
                false);
        }
        AppearanceMesh mesh = up.build();
        double cellX = 0L;
        double cellY = 0L;
        double cellZ = 0L;
        for (int first = 0; first < mesh.getVertexCount(); first += 4) {
            double[][] points = new double[4][3];
            for (int vertex = 0; vertex < 4; vertex++) {
                points[vertex] = pistonPoint(
                    facing,
                    mesh.get(first + vertex, 0) - cellX,
                    mesh.get(first + vertex, 1) - cellY,
                    mesh.get(first + vertex, 2) - cellZ);
            }
            double[] n = normal(points);
            float shade = pistonShade(n);
            for (int vertex = 0; vertex < 4; vertex++) {
                int source = first + vertex;
                out.vertex(
                    (float) (cellX + points[vertex][0]),
                    (float) (cellY + points[vertex][1]),
                    (float) (cellZ + points[vertex][2]),
                    mesh.get(source, 3),
                    mesh.get(source, 4),
                    shade,
                    shade,
                    shade,
                    mesh.get(source, 8));
            }
        }
    }

    private static float pistonShade(double[] n) {
        return n[1] > 0 ? 1F : n[1] < 0 ? 0.5F : n[2] != 0 ? 0.8F : 0.6F;
    }

    private static double[] pistonPoint(int facing, double x, double y, double z) {
        switch (facing) {
            case 0:
                return new double[] { 1 - x, 1 - y, z };
            case 1:
                return new double[] { x, y, z };
            case 2:
                return new double[] { x, z, 1 - y };
            case 3:
                return new double[] { x, 1 - z, y };
            case 4:
                return new double[] { 1 - y, x, z };
            case 5:
                return new double[] { y, 1 - x, z };
            default:
                throw new IllegalArgumentException("Invalid vanilla piston head facing: " + facing);
        }
    }

    private static void appendTripwire(ModelContext ctx, AppearanceMesh.Builder out, BlockAccess access, Block block,
        int metadata) {
        int x = Math.toIntExact(ctx.getLocalX());
        int y = Math.toIntExact(ctx.getLocalY());
        int z = Math.toIntExact(ctx.getLocalZ());
        boolean[] connected = new boolean[4];
        boolean any = false;
        for (int direction = 0; direction < 4; direction++) {
            connected[direction] = BlockTripWire.func_150139_a(access, x, y, z, metadata, direction);
            any |= connected[direction];
        }
        if (!any) connected[0] = connected[2] = true;
        IIcon icon = block.getIcon(0, metadata);
        double height = ((metadata & 2) != 0 ? 3.5D : 1.5D) * PIXEL;
        double v = (metadata & 4) != 0 ? 2 * PIXEL : 0;
        // 触发位与剪断位影响电路行为，原版外观只由悬空、连接状态及相邻线段决定。
        appendTripwireAxis(ctx, out, icon, connected[2], connected[0], connected[1] || connected[3], true, height, v);
        appendTripwireAxis(ctx, out, icon, connected[1], connected[3], connected[2] || connected[0], false, height, v);
    }

    private static void appendTripwireAxis(ModelContext ctx, AppearanceMesh.Builder out, IIcon icon, boolean negative,
        boolean positive, boolean perpendicular, boolean alongZ, double height, double v) {
        for (int quarter = 0; quarter < 4; quarter++) {
            boolean visible = tripwireQuarterVisible(quarter, negative, positive, perpendicular);
            if (!visible) continue;
            double from = quarter * 0.25D;
            double to = from + 0.25D;
            appendTripwireQuarter(ctx, out, icon, alongZ, height, v, from, to);
        }
    }

    private static boolean tripwireQuarterVisible(int quarter, boolean negative, boolean positive,
        boolean perpendicular) {
        return quarter == 0 ? negative
            : quarter == 3 ? positive
                : quarter == 1 ? negative || positive && !perpendicular : positive || negative && !perpendicular;
    }

    private static void appendTripwireQuarter(ModelContext ctx, AppearanceMesh.Builder out, IIcon icon, boolean alongZ,
        double height, double v, double from, double to) {
        appendThread(
            ctx,
            out,
            icon,
            alongZ ? 0.5D : from,
            height,
            alongZ ? from : 0.5D,
            alongZ ? 0.5D : to,
            height,
            alongZ ? to : 0.5D,
            v,
            0xFFFFFF);
    }

    private static void appendHook(ModelContext ctx, AppearanceMesh.Builder out, BlockAccess access, Block block,
        int metadata) {
        VanillaGhostGeometry.box(ctx, out, Blocks.planks, 0, 6 * PIXEL, 0.05D, 0, 10 * PIXEL, 0.55D, 2 * PIXEL);
        IIcon metal = block.getIcon(0, metadata);
        appendHookMetal(ctx, out, metal, metadata, false);
        appendHookMetal(ctx, out, metal, metadata, true);
        if ((metadata & 4) == 0) return;
        int x = Math.toIntExact(ctx.getLocalX());
        int y = Math.toIntExact(ctx.getLocalY());
        int z = Math.toIntExact(ctx.getLocalZ());
        boolean suspended = !access.getBlock(x, y - 1, z)
            .isSideSolid(access, x, y - 1, z, ForgeDirection.UP);
        double height = (suspended ? 3.5D : 1.5D) * PIXEL;
        double anchorHeight = hookPoint(-1.5D * PIXEL, 0, -1.5D * PIXEL, metadata, true)[1];
        appendThread(ctx, out, metal, 0.5D, anchorHeight, 0.5D, 0.5D, height, 0.75D, 2 * PIXEL, 0xBFBFBF);
        appendThread(ctx, out, metal, 0.5D, height, 0.75D, 0.5D, height, 1, 2 * PIXEL, 0xBFBFBF);
    }

    private static void appendHookMetal(ModelContext ctx, AppearanceMesh.Builder out, IIcon icon, int metadata,
        boolean ring) {
        double halfWidth = (ring ? 1.5D : 0.75D) * PIXEL;
        double height = (ring ? 0.5D : 5) * PIXEL;
        double[][] corners = hookMetalCorners(metadata, ring, halfWidth, height);
        for (int side = 0; side < 6; side++) {
            double[][] points = new double[4][];
            for (int vertex = 0; vertex < 4; vertex++) points[vertex] = corners[PRISM_FACES[side][vertex]];
            double[][] uv = hookMetalUv(ring, side);
            VanillaGhostGeometry.quad(ctx, out, icon, points, uv, 0xFFFFFF, false);
        }
    }

    private static double[][] hookMetalCorners(int metadata, boolean ring, double halfWidth, double height) {
        double[][] corners = new double[8][3];
        for (int corner = 0; corner < 8; corner++) {
            corners[corner] = hookPoint(
                (corner & 1) == 0 ? -halfWidth : halfWidth,
                (corner & 2) == 0 ? 0 : height,
                (corner & 4) == 0 ? -halfWidth : halfWidth,
                metadata,
                ring);
        }
        return corners;
    }

    private static double[][] hookMetalUv(boolean ring, int side) {
        double u0 = (ring ? 5 : 7) * PIXEL;
        double u1 = (ring ? 11 : 9) * PIXEL;
        double v0 = (ring ? 3 : 9) * PIXEL;
        double v1 = (ring ? side < 2 ? 9 : 5 : side < 2 ? 11 : 16) * PIXEL;
        return rect(u0, v0, u1, v1);
    }

    private static double[] hookPoint(double x, double y, double z, int metadata, boolean ring) {
        boolean attached = (metadata & 4) != 0;
        boolean powered = (metadata & 8) != 0;
        // 挂杆与金属环各有自己的转轴；把三种姿态表达为局部刚体变换。
        double angle = hookAngle(ring, powered, attached);
        double cosine = Math.cos(angle);
        double sine = Math.sin(angle);
        if (ring) {
            y += powered ? -1.5D * PIXEL : attached ? PIXEL / 4 : 0;
            z += powered ? 0.05625D : attached ? 0.75D * PIXEL : 3.5D * PIXEL;
            return new double[] { 0.5D - x, 5 * PIXEL + y * cosine + z * sine, 0.5D - z * cosine + y * sine };
        }
        z += PIXEL;
        double drop = (powered || attached ? 7 : 6) * PIXEL;
        return new double[] { 0.5D - x, 5 * PIXEL + z * cosine - y * sine, 0.5D + y * cosine + z * sine - drop };
    }

    private static double hookAngle(boolean ring, boolean powered, boolean attached) {
        return Math.toRadians(ring ? powered ? 0 : attached ? 10 : 50 : powered ? 30 : attached ? 5 : -40);
    }

    private static void appendThread(ModelContext ctx, AppearanceMesh.Builder out, IIcon icon, double x0, double y0,
        double z0, double x1, double y1, double z1, double v, int rgb) {
        double dx = x1 - x0;
        double dz = z1 - z0;
        double length = Math.sqrt(dx * dx + dz * dz);
        double halfX = -dz / length * PIXEL / 4;
        double halfZ = dx / length * PIXEL / 4;
        VanillaGhostGeometry.quad(
            ctx,
            out,
            icon,
            new double[][] { { x0 - halfX, y0, z0 - halfZ }, { x1 - halfX, y1, z1 - halfZ },
                { x1 + halfX, y1, z1 + halfZ }, { x0 + halfX, y0, z0 + halfZ } },
            new double[][] { { 0, v }, { 1, v }, { 1, v + 2 * PIXEL }, { 0, v + 2 * PIXEL } },
            rgb,
            true);
    }

    private static double[][] top(double minX, double y, double minZ, double maxX, double maxZ) {
        return new double[][] { { minX, y, minZ }, { minX, y, maxZ }, { maxX, y, maxZ }, { maxX, y, minZ } };
    }

    private static double[][] rect(double minU, double minV, double maxU, double maxV) {
        return new double[][] { { minU, maxV }, { maxU, maxV }, { maxU, minV }, { minU, minV } };
    }

    private static double[] normal(double[][] points) {
        double ax = points[1][0] - points[0][0];
        double ay = points[1][1] - points[0][1];
        double az = points[1][2] - points[0][2];
        double bx = points[2][0] - points[0][0];
        double by = points[2][1] - points[0][1];
        double bz = points[2][2] - points[0][2];
        return new double[] { ay * bz - az * by, az * bx - ax * bz, ax * by - ay * bx };
    }
}
