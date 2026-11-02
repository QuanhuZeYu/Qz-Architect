package club.heiqi.qz_architect.platform.forge.construction;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import net.minecraft.block.Block;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.WorldServer;

import club.heiqi.qz_architect.content.gregtech.GregTechContracts;
import club.heiqi.qz_architect.core.construction.ConstructionCapability;
import club.heiqi.qz_architect.core.construction.ConstructionData.Actual;
import club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation;
import club.heiqi.qz_architect.core.construction.ConstructionData.Material;
import club.heiqi.qz_architect.core.construction.ConstructionData.Result;
import club.heiqi.qz_architect.core.construction.ConstructionData.Status;
import club.heiqi.qz_architect.core.construction.ConstructionData.Target;
import club.heiqi.qz_architect.core.construction.ConstructionStatus.Mode;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent;
import club.heiqi.qz_architect.platform.forge.content.ForgeGregTechMachines;

/** GT普通单体沿现有INSTALL受理，成品由共同预扣结算，官方放置只负责宿主初始化。 */
public final class ForgeGregTechConstruction implements ConstructionCapability {
    private final ConstructionCapability delegate;
    private final ForgeBlockContent content;

    public ForgeGregTechConstruction(ConstructionCapability delegate, ForgeBlockContent content) {
        this.delegate = delegate;
        this.content = content;
    }

    @Override public Result compare(ContentRecord target, Actual actual, Mode mode) { return plan(target, actual, mode, false).result; }
    @Override public Plan plan(ContentRecord target, Actual actual, Mode mode, boolean force) { return adapt(delegate.plan(target, actual, mode, force), actual); }
    @Override public Plan planStatic(ContentRecord target, Actual actual, Mode mode, boolean force) { return adapt(delegate.planStatic(target, actual, mode, force), actual); }

    private Plan adapt(Plan plan, Actual actual) {
        try {
            List<Material> exact = content.materials(actual.target.interpretation);
            Result result = plan.result.material == null ? plan.result : new Result(plan.result.status, exact.get(0), plan.result.reason);
            if (plan.action == null) return new Plan(result, null);
            if (plan.action.placements.size() != 1) return new Plan(Result.of(Status.UNSUPPORTED, "GT仅支持单体普通机器"), null);
            return new Plan(result, new Action(plan.action.operation, plan.action.placements, plan.action.force,
                plan.action.materials.isEmpty() ? Collections.emptyList() : exact, plan.action.returned));
        } catch (ForgeBlockContent.HostEncodingGap gap) {
            return new Plan(Result.of(Status.UNSUPPORTED, gap.getMessage()), null);
        } catch (IOException error) {
            throw new IllegalArgumentException("GT成品材料编码失败", error);
        }
    }

    static boolean ownerMatches(WorldServer world, int[] p, Target target, ForgeBlockContent content, UUID actor) throws IOException {
        if (target.interpretation == null || !GregTechContracts.BASIC_MACHINE.equals(target.interpretation.identity)) return true;
        if (!target.interpretation.semanticComplete || !ForgeGregTechMachines.HOST.equals(Block.blockRegistry.getNameForObject(world.getBlock(p[0], p[1], p[2])))) return false;
        try {
            ForgeGregTechMachines.Definition machine = content.machines().definition(target.interpretation.state);
            TileEntity tile = world.getTileEntity(p[0], p[1], p[2]);
            if (world.getBlockMetadata(p[0], p[1], p[2]) != machine.baseType || !machine.matches(tile)) return false;
            // privateAccess/getOwnerUuid均只读；playerOwnsThis会给无主机赋主，不能作为查询。
            if ((Boolean) tile.getClass().getMethod("privateAccess").invoke(tile)
                && (actor == null || !actor.equals(tile.getClass().getMethod("getOwnerUuid").invoke(tile)))) return false;
            Interpretation observed = content.observeContent(ForgeGregTechMachines.HOST, machine.baseType, tile, target.interpretation);
            return observed.semanticComplete && observed.problem.isEmpty() && target.interpretation.comparisonState().equals(observed.comparisonState());
        } catch (ForgeBlockContent.HostEncodingGap gap) {
            return false;
        } catch (ReflectiveOperationException error) {
            throw new IOException("读取GT库存所属机器失败", ForgeGregTechMachines.cause(error));
        }
    }

    static Outcome execute(WorldServer world, int[] p, Action action, ForgeBlockContent content, UUID actor, BooleanSupplier live) throws IOException {
        if (action.placements.size() != 1 || actor == null || !live.getAsBoolean()) return unchanged("GT安装授权已失效");
        EntityPlayer player = null;
        for (Object candidate : world.playerEntities)
            if (candidate instanceof EntityPlayer && actor.equals(((EntityPlayer) candidate).getUniqueID())) player = (EntityPlayer) candidate;
        if (player == null || player.isDead || player.worldObj != world) return unchanged("GT安装玩家已失效");
        ForgeGregTechMachines.Definition machine = content.machines().definition(action.state);
        net.minecraft.item.ItemStack stack = machine.stack();
        Block before = world.getBlock(p[0], p[1], p[2]);
        int metadata = world.getBlockMetadata(p[0], p[1], p[2]);
        TileEntity oldTile = world.getTileEntity(p[0], p[1], p[2]);
        if (oldTile != null || !before.isReplaceable(world, p[0], p[1], p[2])) return unchanged("GT安装保留不可替换现场");
        if (!live.getAsBoolean()) return unchanged("GT写入前授权已失效");
        boolean accepted;
        try { accepted = machine.place(stack, player, world, p); }
        catch (ReflectiveOperationException | RuntimeException error) { return unknown("GT官方安装异常，保留预扣", ForgeGregTechMachines.cause(error)); }
        if (!accepted) {
            if (before == world.getBlock(p[0], p[1], p[2]) && metadata == world.getBlockMetadata(p[0], p[1], p[2])
                && oldTile == world.getTileEntity(p[0], p[1], p[2])) return unchanged("GT官方放置未受理，现场未变");
            return unknown("GT放置未完整受理且现场已变化", null);
        }
        if (!live.getAsBoolean()) return unknown("GT安装后授权已失效", null);
        try {
            TileEntity tile = world.getTileEntity(p[0], p[1], p[2]);
            if (!machine.matches(tile)) return unknown("GT受理后机器构造不符", null);
            ForgeGregTechMachines.configure(tile, action.state);
            world.markBlockForUpdate(p[0], p[1], p[2]);
            world.notifyBlocksOfNeighborChange(p[0], p[1], p[2], world.getBlock(p[0], p[1], p[2]));
            if (!live.getAsBoolean() || tile != world.getTileEntity(p[0], p[1], p[2])
                || !actor.equals(tile.getClass().getMethod("getOwnerUuid").invoke(tile))
                || !player.getDisplayName().equals(tile.getClass().getMethod("getOwnerName").invoke(tile))
                || !ownerMatches(world, p, action.target, content, actor)) return unknown("GT安装配置或当前玩家归属读回不符", null);
        } catch (ReflectiveOperationException | RuntimeException | IOException error) {
            return unknown("GT安装后的配置或读回异常", ForgeGregTechMachines.cause(error));
        }
        return new Outcome(Disposition.APPLIED, true, action.materials, action.returned, "GT机器安装完成");
    }

    private static Outcome unchanged(String reason) {
        return new Outcome(Disposition.UNCHANGED, false, Collections.emptyList(), Collections.emptyList(), reason);
    }

    private static Outcome unknown(String reason, Throwable error) {
        return new Outcome(Disposition.UNKNOWN, false, Collections.emptyList(), Collections.emptyList(), reason, error);
    }
}
