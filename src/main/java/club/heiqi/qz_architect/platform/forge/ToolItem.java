package club.heiqi.qz_architect.platform.forge;

import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.world.World;

import club.heiqi.qz_architect.QzArchitect;

/** 客户端发起工具交互，服务端裁决业务。 */
public final class ToolItem extends Item {

    public final ArchitectTools.Kind kind;

    ToolItem(ArchitectTools.Kind kind, String name) {
        this.kind = kind;
        setMaxStackSize(1);
        setUnlocalizedName("qz_architect." + name);
        setTextureName(QzArchitect.MOD_ID + ":" + name);
    }

    @Override
    public boolean onItemUseFirst(ItemStack stack, EntityPlayer player, World world, int x, int y, int z, int side,
        float hitX, float hitY, float hitZ) {
        if (world.isRemote) QzArchitect.proxy.useTool(kind, player);
        return true;
    }

    @Override
    public ItemStack onItemRightClick(ItemStack stack, World world, EntityPlayer player) {
        if (world.isRemote) QzArchitect.proxy.useTool(kind, player);
        return stack;
    }
}
