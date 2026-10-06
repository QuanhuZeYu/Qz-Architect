package club.heiqi.qz_architect.platform.forge;

import net.minecraft.client.renderer.texture.IIconRegister;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.util.IIcon;
import net.minecraft.world.World;
import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;
import club.heiqi.qz_architect.QzArchitect;

/** 客户端只发起工具交互，业务由正式服务端裁决。 */
public final class ToolItem extends Item {
    public final ArchitectTools.Kind kind;
    @SideOnly(Side.CLIENT) private IIcon progressIcon;
    ToolItem(ArchitectTools.Kind kind,String name){
        this.kind=kind;setMaxStackSize(1);setUnlocalizedName("qz_architect."+name);
        setTextureName(QzArchitect.MOD_ID+":"+name);
    }
    @Override public boolean onItemUseFirst(ItemStack stack,EntityPlayer player,World world,int x,int y,int z,int side,float hitX,float hitY,float hitZ){
        if(world.isRemote)QzArchitect.proxy.useTool(kind,player);
        return true;
    }
    @Override public ItemStack onItemRightClick(ItemStack stack,World world,EntityPlayer player){
        if(world.isRemote)QzArchitect.proxy.useTool(kind,player);
        return stack;
    }
    @SideOnly(Side.CLIENT) @Override public void registerIcons(IIconRegister register){
        super.registerIcons(register);
        if(kind==ArchitectTools.Kind.SELECTION)progressIcon=register.registerIcon(QzArchitect.MOD_ID+":selection_progress");
    }
    @SideOnly(Side.CLIENT) @Override public IIcon getIcon(ItemStack stack,int pass){
        return kind==ArchitectTools.Kind.SELECTION&&QzArchitect.proxy.selectionProgress()?progressIcon:super.getIcon(stack,pass);
    }
    @Override public String getItemStackDisplayName(ItemStack stack){
        String name=super.getItemStackDisplayName(stack);
        if(kind==ArchitectTools.Kind.SELECTION)name+="（"+(QzArchitect.proxy.selectionProgress()?"捕获进度":"选区")+"）";
        return name;
    }
}
