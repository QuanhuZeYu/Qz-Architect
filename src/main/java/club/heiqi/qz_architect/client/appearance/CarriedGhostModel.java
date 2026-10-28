package club.heiqi.qz_architect.client.appearance;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;

/** 移动活塞使用同一自有模型选择，不构造宿主实体或递归占位内容。 */
final class CarriedGhostModel {
    private final VanillaBlockAppearance models;
    private final BlockAccess access;
    CarriedGhostModel(VanillaBlockAppearance models,BlockAccess access){this.models=models;this.access=access;}
    boolean append(ModelContext context,AppearanceMesh.Builder output,Block block,int metadata,net.minecraft.nbt.NBTTagCompound fields){
        if(block==null||block==Blocks.air||block==Blocks.piston_extension)return false;
        return models.appendModel(context,output,access.carried(context,block,metadata,fields),block,metadata);
    }
    boolean append(ModelContext context,AppearanceMesh.Builder output,Block block,int metadata){
        if(block==null||block==Blocks.air||block==Blocks.piston_extension)return false;
        return models.appendModel(context,output,access.carried(context,block,metadata),block,metadata);
    }
}
