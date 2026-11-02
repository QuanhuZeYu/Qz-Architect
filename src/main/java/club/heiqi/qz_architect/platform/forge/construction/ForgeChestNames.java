package club.heiqi.qz_architect.platform.forge.construction;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import net.minecraft.block.Block;
import net.minecraft.block.BlockChest;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.tileentity.TileEntityChest;

import club.heiqi.qz_architect.content.vanilla.VanillaChestNames;
import club.heiqi.qz_architect.core.construction.ConstructionCapability;
import club.heiqi.qz_architect.core.construction.ConstructionData.Actual;
import club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation;
import club.heiqi.qz_architect.core.construction.ConstructionData.Material;
import club.heiqi.qz_architect.core.construction.ConstructionData.Result;
import club.heiqi.qz_architect.core.construction.ConstructionData.Status;
import club.heiqi.qz_architect.core.construction.ConstructionStatus.Mode;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.SemanticFields;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.instance.MaterialContainer;
import club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent;
import club.heiqi.qz_architect.platform.forge.instance.ForgeStoredItems;

/** 普通箱沿共同安装合同执行，只在宿主边界将正式箱名编码为精确成品成本。 */
public final class ForgeChestNames implements ConstructionCapability {
    private final ConstructionCapability delegate;

    public ForgeChestNames(ConstructionCapability delegate) {
        this.delegate = delegate;
    }

    public static String problem(String identity, SemanticValue state) {
        if (!VanillaChestNames.supports(identity)) return "";
        Block block = (Block) Block.blockRegistry.getObject(identity);
        if (block == null || block.getClass() != BlockChest.class || !identity.equals(Block.blockRegistry.getNameForObject(block)))
            return "箱体宿主不是已支持的原版BlockChest";
        SemanticValue name = SemanticFields.get(state, "name");
        return name != null && name.type == SemanticValue.Type.TEXT ? "" : "箱体缺少正式文本名称";
    }

    /** 与车辆共用原版命名成品的完整根Key；额外display或物品扩展资料不被忽略。 */
    public static List<Material> materials(Interpretation content) throws IOException {
        if (!VanillaChestNames.supports(content.identity)) return content.materials;
        String problem = problem(content.identity, content.state);
        if (!problem.isEmpty()) throw new ForgeBlockContent.HostEncodingGap(problem);
        String name = SemanticFields.text(content.state, "name");
        if (name.isEmpty()) return content.materials;
        List<Material> result = new ArrayList<>();
        for (Material material : content.materials) {
            Object item = Item.itemRegistry.getObject(material.identity);
            if (!(item instanceof Item) || !material.identity.equals(Item.itemRegistry.getNameForObject(item)))
                throw new ForgeBlockContent.HostEncodingGap("当前宿主缺少箱体成品物品：" + material.identity);
            ItemStack stack = new ItemStack((Item) item, 1, material.damage);
            stack.setStackDisplayName(name);
            // 标准配方是新成品首次经原版铁砧命名；ContainerRepair还会写入INT2，完整Key不能省略。
            stack.setRepairCost(2);
            MaterialContainer.Key key = ForgeStoredItems.key(stack);
            if (key == null || ForgeStoredItems.restore(key, 1) == null)
                throw new ForgeBlockContent.HostEncodingGap("具名箱成品无法无损恢复");
            result.add(new Material(key.identity, key.damage, material.count, key.tag()));
        }
        return result;
    }

    /** 现场名称只读精确原版TE，不为主体比较序列化无关Items。 */
    public static String name(TileEntity tile) {
        if (tile == null || tile.getClass() != TileEntityChest.class) return null;
        TileEntityChest chest = (TileEntityChest) tile;
        return chest.hasCustomInventoryName() ? chest.getInventoryName() : "";
    }

    static boolean ownerMatches(club.heiqi.qz_architect.core.construction.ConstructionData.Target target, TileEntity tile) {
        if (target.interpretation == null || !VanillaChestNames.supports(target.interpretation.identity)) return true;
        String wanted = SemanticFields.text(target.interpretation.state, "name");
        return wanted != null && wanted.equals(name(tile));
    }

    /** 仅配置本次安装的新TE，名称来源于已预扣的合法成品；不回放来源TE或Items。 */
    public static void configure(TileEntity tile, SemanticValue state) {
        if (tile == null || tile.getClass() != TileEntityChest.class)
            throw new IllegalArgumentException("新箱体不是精确原版TileEntityChest");
        String name = SemanticFields.text(state, "name");
        if (name == null) throw new IllegalArgumentException("新箱体缺少正式名称");
        TileEntityChest chest = (TileEntityChest) tile;
        chest.func_145976_a(name);
        if (!name.equals(chest.hasCustomInventoryName() ? chest.getInventoryName() : ""))
            throw new IllegalStateException("新箱体名称写入后读回不一致");
        chest.markDirty();
    }

    private Result result(Result result, Actual actual) throws IOException {
        if (result.material == null) return result;
        List<Material> materials = materials(actual.target.interpretation);
        return new Result(result.status, materials.isEmpty() ? null : materials.get(0), result.reason);
    }

    private Plan plan(Plan plan, Actual actual) {
        try {
            Result result = result(plan.result, actual);
            if (plan.action == null) return new Plan(result, null);
            List<Material> materials = new ArrayList<>();
            if (!plan.action.materials.isEmpty())
                for (Placement member : plan.action.placements) materials.addAll(materials(member.target.interpretation));
            return new Plan(result, new Action(plan.action.operation, plan.action.placements, plan.action.force, materials, plan.action.returned));
        } catch (ForgeBlockContent.HostEncodingGap gap) {
            return new Plan(Result.of(Status.UNSUPPORTED, gap.getMessage()), null);
        } catch (IOException error) {
            throw new IllegalArgumentException("箱体成品材料编码失败", error);
        }
    }

    @Override
    public Result compare(ContentRecord target, Actual actual, Mode mode) {
        try {
            return result(delegate.compare(target, actual, mode), actual);
        } catch (ForgeBlockContent.HostEncodingGap gap) {
            return Result.of(Status.UNSUPPORTED, gap.getMessage());
        } catch (IOException error) {
            throw new IllegalArgumentException("箱体成品材料编码失败", error);
        }
    }

    @Override
    public Plan plan(ContentRecord target, Actual actual, Mode mode, boolean force) {
        return plan(delegate.plan(target, actual, mode, force), actual);
    }

    @Override
    public Plan planStatic(ContentRecord target, Actual actual, Mode mode, boolean force) {
        return plan(delegate.planStatic(target, actual, mode, force), actual);
    }
}
