package club.heiqi.qz_architect.platform.forge.construction;

import net.minecraft.block.Block;
import net.minecraft.nbt.NBTTagCompound;
import club.heiqi.qz_architect.content.vanilla.VanillaSpatialState;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.platform.forge.content.ForgeVanillaStateCodec;

/** 方块实体中的已知姿态仅在 Forge 解释；先完成所有计算，成功后才复制并修改来源。
 * 库存、进度、主人及未知字段原样保留；无法解释任一关联状态时返回 null，由上层整体保留来源。
 */
final class ForgeSpatialNbtRestore {
    private static final String[] SIDES={"down","up","north","south","west","east"};
    private ForgeSpatialNbtRestore(){}
    static ForgeCreativeRestoreContent.Cell transform(ForgeCreativeRestoreContent.Cell source,int metadata,SpatialTransform transform){
        if("minecraft:piston_extension".equals(source.identity))return moving(source,transform);
        if(!"minecraft:skull".equals(source.identity)||(source.metadata&7)!=1)return new ForgeCreativeRestoreContent.Cell(source.identity,metadata,source.tag);
        NBTTagCompound tag=source.tag;if(tag==null||!tag.hasKey("Rot",1))return null;
        int rotation=tag.getByte("Rot")&255;if(rotation>15)return null;
        SemanticValue heading=SemanticValue.properties(SemanticValue.property("heading_half_degrees",SemanticValue.intValue(rotation*45)));
        SemanticValue next=VanillaSpatialState.transform(heading,transform);if(next==null)return null;
        SemanticValue angle=next.propertyValues().get("heading_half_degrees");
        if(angle.bits()%45!=0)return null;
        NBTTagCompound copy=(NBTTagCompound)tag.copy();copy.setByte("Rot",(byte)(angle.bits()/45));
        return new ForgeCreativeRestoreContent.Cell(source.identity,metadata,copy);
    }
    private static ForgeCreativeRestoreContent.Cell moving(ForgeCreativeRestoreContent.Cell source,SpatialTransform transform){
        NBTTagCompound tag=source.tag;
        if(tag==null||!tag.hasKey("blockId",3)||!tag.hasKey("blockData",3)||!tag.hasKey("facing",3))return null;
        int blockId=tag.getInteger("blockId"),stored=tag.getInteger("blockData"),facing=tag.getInteger("facing");
        Block block=Block.getBlockById(blockId);if(block==null||Block.getIdFromBlock(block)!=blockId||facing<0||facing>=SIDES.length)return null;
        Object registered=Block.blockRegistry.getNameForObject(block);if(registered==null)return null;
        String identity=registered.toString();
        // 外层 metadata 是被移动方块的状态，不是 storedOrientation，必须使用嵌套身份同时解释。
        if("minecraft:piston_extension".equals(identity)||"minecraft:skull".equals(identity)||"minecraft:bed".equals(identity)||"minecraft:double_plant".equals(identity)
            ||"minecraft:wooden_door".equals(identity)||"minecraft:iron_door".equals(identity))return null;
        int outer=ForgeVanillaStateCodec.transformSpatial(identity,source.metadata,transform);
        int inner=ForgeVanillaStateCodec.transformSpatial(identity,stored,transform);
        String next=VanillaSpatialState.direction(SIDES[facing],transform);int orientation=-1;
        for(int i=0;i<SIDES.length;i++)if(SIDES[i].equals(next))orientation=i;
        if(outer<0||inner<0||orientation<0)return null;
        NBTTagCompound copy=(NBTTagCompound)tag.copy();copy.setInteger("blockData",inner);copy.setInteger("facing",orientation);
        return new ForgeCreativeRestoreContent.Cell(source.identity,outer,copy);
    }
}
