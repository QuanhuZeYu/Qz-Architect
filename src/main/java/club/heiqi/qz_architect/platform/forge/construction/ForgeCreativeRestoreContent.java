package club.heiqi.qz_architect.platform.forge.construction;

import java.io.IOException;
import java.util.Arrays;
import net.minecraft.item.Item;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import club.heiqi.qz_architect.content.vanilla.VanillaContracts;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.RecordRefs;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.storage.ContentReader;
import club.heiqi.qz_architect.platform.forge.content.NbtSnapshot;

/** 新捕获优先完整来源；旧捕获仅重组明确解释过的原版字段，未知字段绝不猜默认值。 */
final class ForgeCreativeRestoreContent {
    static final class Cell {
        final String identity;final int metadata;final NBTTagCompound tag;
        Cell(String identity,int metadata,NBTTagCompound tag){this.identity=identity;this.metadata=metadata;this.tag=tag;}
    }
    private ForgeCreativeRestoreContent(){}
    static SemanticValue field(SemanticValue value,String key)throws IOException {
        if(value==null||value.type!=SemanticValue.Type.PROPERTIES)throw new IOException("恢复资料需要属性结构："+key);
        SemanticValue result=value.propertyValues().get(key);if(result==null)throw new IOException("恢复资料缺字段："+key);return result;
    }
    static SemanticValue optional(SemanticValue value,String key){return value!=null&&value.type==SemanticValue.Type.PROPERTIES?value.propertyValues().get(key):null;}
    static String text(SemanticValue value,String key)throws IOException {
        SemanticValue result=field(value,key);if(result.type!=SemanticValue.Type.TEXT)throw new IOException("恢复文本类型错误："+key);return result.text();
    }
    static long number(SemanticValue value,String key,SemanticValue.Type type)throws IOException {
        SemanticValue result=field(value,key);if(result.type!=type)throw new IOException("恢复数值类型错误："+key);return result.bits();
    }
    static NBTTagCompound raw(SemanticValue value)throws IOException {
        if(!NbtSnapshot.DATA_TYPE.equals(text(value,"data_type"))||!NbtSnapshot.ENCODING.equals(text(value,"encoding")))throw new IOException("未知来源NBT编码");
        SemanticValue bytes=field(value,"raw");if(bytes.type!=SemanticValue.Type.BYTES)throw new IOException("来源NBT缺少字节");return NbtSnapshot.decode(bytes.bytes());
    }
    private static void platform(SemanticValue value)throws IOException {
        if(!"forge".equals(text(value,"platform"))||!"1.7.10".equals(text(value,"game_version")))throw new IOException("未知来源平台或游戏版本");
    }
    private static Cell source(SemanticValue value)throws IOException {
        platform(value);int metadata=Math.toIntExact(number(value,"metadata",SemanticValue.Type.INT));
        SemanticValue data=optional(value,"data");return new Cell(text(value,"identity"),metadata,data==null?null:raw(data));
    }
    static final class Attachments {
        // 每个位置只保留明确相关的三份引用，附加数量不导致无限队列。
        private final SemanticValue[] annex=new SemanticValue[3];
        private String unknown;
        void accept(ContentRecord record)throws IOException {int slot;
            if(record.contract.equals("forge:creative_block_source"))slot=0;
            else if(record.contract.equals("forge:block_source"))slot=1;
            else if(record.contract.equals(VanillaContracts.INVENTORY))slot=2;
            else {unknown=record.contract;return;}
            if(annex[slot]!=null)throw new IOException("重复来源或库存附加资料");annex[slot]=field(record.value,"data");
        }
    }
    static Cell cell(ContentReader reader,long x,long y,long z,ContentRecord body)throws IOException {
        Attachments attachments=new Attachments();
        reader.readAttachments(x,y,z,attachments::accept);
        return cell(reader,x,y,z,body,attachments);
    }
    static Cell cell(ContentReader reader,long x,long y,long z,ContentRecord body,Attachments attachments)throws IOException {
        SemanticValue[] annex=attachments.annex;
        if(annex[0]!=null)return source(annex[0]);
        if(body.ref.partition.equals(ContentRecord.SOURCE)){
            if(!body.contract.equals("forge:block_source"))throw new IOException("未知方块来源契约："+body.contract);
            return source(body.value);
        }
        if(attachments.unknown!=null)throw new IOException("旧来源尚不能重组附加契约："+attachments.unknown);
        if(body.ref.partition.equals(ContentRecord.COMPOSITE)){
            ContentRecord member=null;
            for(SemanticValue part:field(body.value,"parts").list()){
                if(number(part,"x",SemanticValue.Type.LONG)==x&&number(part,"y",SemanticValue.Type.LONG)==y&&number(part,"z",SemanticValue.Type.LONG)==z){
                    if(member!=null)throw new IOException("组合格位重复");member=reader.record(RecordRefs.read(field(part,"content")));
                }
            }
            if(member==null)throw new IOException("组合缺少实际格位");body=member;
        }
        if(!body.ref.partition.equals(ContentRecord.ENTRY))throw new IOException("格位缺少可恢复来源");
        int metadata=metadata(body);Cell remaining=annex[1]==null?null:source(annex[1]);
        if(remaining!=null&&(!remaining.identity.equals(body.contract)||remaining.metadata!=metadata))throw new IOException("来源与已解释方块状态矛盾");
        NBTTagCompound tag=remaining==null?null:remaining.tag;
        if(annex[2]!=null){
            if(!body.contract.equals(VanillaContracts.CHEST)&&!body.contract.equals("minecraft:trapped_chest"))throw new IOException("未知库存所属方块");
            if(tag==null)throw new IOException("旧箱体缺少原始TE来源");tag.setTag("Items",inventory(annex[2]));
        }
        return new Cell(body.contract,metadata,tag);
    }
    private static int metadata(ContentRecord body)throws IOException {
        SemanticValue value=body.value;String id=body.contract;
        if(Arrays.asList(VanillaContracts.FULL_BLOCKS).contains(id)&&value.propertyValues().isEmpty())return 0;
        String facing=text(value,"facing");int direction;
        switch(facing){case "east":direction=0;break;case "west":direction=1;break;case "south":direction=2;break;case "north":direction=3;break;default:throw new IOException("未知朝向");}
        if(Arrays.asList(VanillaContracts.STAIRS).contains(id)){
            String half=text(value,"half");if(!half.equals("top")&&!half.equals("bottom"))throw new IOException("未知楼梯半部");
            if(value.propertyValues().size()!=2)throw new IOException("楼梯存在未知已解释字段");return direction|(half.equals("top")?4:0);
        }
        if(id.equals(VanillaContracts.CHEST)||id.equals("minecraft:trapped_chest")){
            if(value.propertyValues().size()!=1)throw new IOException("箱体存在未知已解释字段");return new int[]{5,4,3,2}[direction];
        }
        if(id.equals(VanillaContracts.BED)){
            String role=text(value,"role");if(!role.equals("head")&&!role.equals("foot"))throw new IOException("未知床组成");
            long occupied=number(value,"occupied",SemanticValue.Type.BOOLEAN);
            if(value.propertyValues().size()!=3)throw new IOException("床存在未知已解释字段");return new int[]{3,1,0,2}[direction]|(role.equals("head")?8:0)|(occupied!=0?4:0);
        }
        throw new IOException("旧蓝图缺少完整来源且无字段重组能力："+id);
    }
    private static NBTTagList inventory(SemanticValue value)throws IOException {
        if(number(value,"slots",SemanticValue.Type.INT)!=27)throw new IOException("未知箱体槽数");
        NBTTagList list=new NBTTagList();boolean[] occupied=new boolean[27];
        for(SemanticValue entry:field(value,"items").list()){
            int slot=Math.toIntExact(number(entry,"slot",SemanticValue.Type.INT));if(slot<0||slot>=27||occupied[slot])throw new IOException("库存槽越界或重复");occupied[slot]=true;
            NBTTagCompound item=item(field(entry,"item"));item.setByte("Slot",(byte)slot);list.appendTag(item);
        }return list;
    }
    static NBTTagCompound item(SemanticValue value)throws IOException {
        String identity=text(value,"identity");Item item=(Item)Item.itemRegistry.getObject(identity);
        if(item==null||!identity.equals(Item.itemRegistry.getNameForObject(item)))throw new IOException("物品注册身份不可用："+identity);
        int count=Math.toIntExact(number(value,"count",SemanticValue.Type.INT)),damage=Math.toIntExact(number(value,"damage",SemanticValue.Type.INT));
        if(count<=0||count>127||damage<0||damage>32767)throw new IOException("旧物品语义超出来源NBT表示范围");
        NBTTagCompound tag=raw(field(value,"source"));tag.setShort("id",(short)Item.getIdFromItem(item));tag.setByte("Count",(byte)count);tag.setShort("Damage",(short)damage);return tag;
    }
    static NBTTagCompound entity(ContentRecord record)throws IOException {
        if(!record.ref.partition.equals(ContentRecord.ENTITY))throw new IOException("实体来源分区错误");
        SemanticValue data=field(record.value,"data"),source;
        if(record.contract.equals("forge:entity_source"))source=data;
        else if(record.contract.equals(VanillaContracts.DROPPED_ITEM))source=field(data,"source");
        else throw new IOException("实体缺少完整来源："+record.contract);
        platform(source);NBTTagCompound tag=raw(field(source,"data"));String identity=text(source,"identity");
        if(tag.hasKey("id",8)&&!identity.equals(tag.getString("id")))throw new IOException("实体来源身份矛盾");tag.setString("id",identity);
        if(record.contract.equals(VanillaContracts.DROPPED_ITEM)&&!tag.hasKey("Item",10))tag.setTag("Item",item(field(data,"item")));
        return tag;
    }
}
