package club.heiqi.qz_architect.platform.forge.content;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import net.minecraft.block.Block;
import net.minecraft.item.Item;
import club.heiqi.qz_architect.content.vanilla.VanillaSpatialContracts;
import club.heiqi.qz_architect.core.construction.ConstructionData.Material;

/** 宿主冻结物品注册事实；变体与安装成本同供材料需求和建造预扣。 */
public final class VanillaMaterialItems {
    private VanillaMaterialItems() {}
    public static final class Installation {
        public final List<Material> materials,returned;public final boolean dependent;public final String problem;
        Installation(List<Material> materials,List<Material> returned,boolean dependent,String problem){
            this.materials=Collections.unmodifiableList(new ArrayList<>(materials));this.returned=Collections.unmodifiableList(new ArrayList<>(returned));this.dependent=dependent;this.problem=problem;
        }
    }
    /** 不调用随机掉落；主体物品、原版放置物和有限变体都在平台边界解释。 */
    public static Installation installation(String identity,int metadata){
        List<Material> materials=new ArrayList<>(),returned=new ArrayList<>();
        if("minecraft:air".equals(identity))return new Installation(materials,returned,false,null);
        String name=identity.substring("minecraft:".length());
        if(name.equals("water")||name.equals("flowing_water")||name.equals("lava")||name.equals("flowing_lava")){
            if(metadata!=0)return new Installation(materials,returned,true,null);
            add(materials,name.contains("water")?"minecraft:water_bucket":"minecraft:lava_bucket",0,1);
            add(returned,"minecraft:bucket",0,1);return checked(materials,returned,false);
        }
        if(name.equals("piston_head")||name.equals("portal")||name.equals("end_portal"))return new Installation(materials,returned,true,null);
        if(name.equals("piston_extension")||name.equals("mob_spawner")||name.equals("command_block"))
            return new Installation(materials,returned,false,"该状态需要独立运行资料，生存安装保留来源而不注入创造实体");
        String itemIdentity=null;int damage=0;long count=1;
        switch(name){
            case "bed":if((metadata&8)!=0)return new Installation(materials,returned,false,null);itemIdentity="minecraft:bed";break;
            case "wooden_door":case "iron_door":if((metadata&8)!=0)return new Installation(materials,returned,false,null);itemIdentity=identity;break;
            case "double_plant":if((metadata&8)!=0)return new Installation(materials,returned,false,null);itemIdentity=identity;damage=metadata&7;break;
            case "double_stone_slab":itemIdentity="minecraft:stone_slab";damage=metadata&7;count=2;break;
            case "double_wooden_slab":itemIdentity="minecraft:wooden_slab";damage=metadata&7;count=2;break;
            case "redstone_wire":itemIdentity="minecraft:redstone";break;
            case "unpowered_repeater":case "powered_repeater":itemIdentity="minecraft:repeater";break;
            case "unpowered_comparator":case "powered_comparator":itemIdentity="minecraft:comparator";break;
            case "lit_furnace":itemIdentity="minecraft:furnace";break;
            case "lit_redstone_ore":itemIdentity="minecraft:redstone_ore";break;
            case "lit_redstone_lamp":itemIdentity="minecraft:redstone_lamp";break;
            case "unlit_redstone_torch":itemIdentity="minecraft:redstone_torch";break;
            case "standing_sign":case "wall_sign":itemIdentity="minecraft:sign";break;
            case "reeds":itemIdentity="minecraft:reeds";break;
            case "wheat":itemIdentity="minecraft:wheat_seeds";break;
            case "carrots":itemIdentity="minecraft:carrot";break;
            case "potatoes":itemIdentity="minecraft:potato";break;
            case "nether_wart":itemIdentity="minecraft:nether_wart";break;
            case "pumpkin_stem":itemIdentity="minecraft:pumpkin_seeds";break;
            case "melon_stem":itemIdentity="minecraft:melon_seeds";break;
            case "cocoa":itemIdentity="minecraft:dye";damage=3;break;
            case "tallgrass":itemIdentity=identity;damage=metadata;break;
            case "farmland":itemIdentity="minecraft:dirt";break;
            case "fire":itemIdentity="minecraft:fire_charge";break;
            case "cake":itemIdentity="minecraft:cake";break;
            case "brewing_stand":case "flower_pot":case "cauldron":itemIdentity=identity;break;
            case "skull":itemIdentity="minecraft:skull";break;
            case "anvil":itemIdentity=identity;damage=metadata>>2;break;
            case "snow_layer":itemIdentity=identity;count=(metadata&7)+1;break;
            default:
                Block block=(Block)Block.blockRegistry.getObject(identity);
                if(block!=null&&identity.equals(Block.blockRegistry.getNameForObject(block))){
                    Item item=Item.getItemFromBlock(block);
                    if(item!=null){itemIdentity=(String)Item.itemRegistry.getNameForObject(item);damage=item.getHasSubtypes()?block.damageDropped(metadata):0;}
                }
        }
        if(itemIdentity==null)return new Installation(materials,returned,false,"没有可确认的主体安装物品");
        add(materials,itemIdentity,damage,count);
        if(name.equals("cauldron")&&metadata>0){add(materials,"minecraft:water_bucket",0,1);add(returned,"minecraft:bucket",0,1);}
        return checked(materials,returned,false);
    }
    static Installation checked(List<Material> materials,List<Material> returned,boolean dependent){
        for(Material material:materials)if(!registered(material.identity))return new Installation(materials,returned,dependent,"安装物品尚未注册："+material.identity);
        for(Material material:returned)if(!registered(material.identity))return new Installation(materials,returned,dependent,"安装产物尚未注册："+material.identity);
        return new Installation(materials,returned,dependent,null);
    }
    static boolean registered(String identity){Object item=Item.itemRegistry.getObject(identity);return item instanceof Item&&identity.equals(Item.itemRegistry.getNameForObject(item));}
    static void add(List<Material> target,String identity,int damage,long count){target.add(new Material(identity,damage,count));}
}
