package club.heiqi.qz_architect.content.vanilla;

import java.util.Map;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.space.SpatialTransform;

/** 正式语义到原版可表达状态的单向翻译；-1代表缺能力，不从来源或raw补猜。 */
final class VanillaStateMetadata {
    enum Kind { FULL, STAIRS, CHEST, BED }
    private static final double[][] VECTORS={{0,0,-1},{0,0,1},{-1,0,0},{1,0,0}};
    private static final int[] STAIR_META={3,2,1,0},CHEST_META={2,3,4,5},BED_META={2,0,1,3};
    private VanillaStateMetadata() {}
    static String text(ContentRecord record,String key){
        if(record==null||record.value.type!=SemanticValue.Type.PROPERTIES)return null;
        SemanticValue value=record.value.propertyValues().get(key);return value!=null&&value.type==SemanticValue.Type.TEXT?value.text():null;
    }
    static int metadata(ContentRecord record,Kind kind,SpatialTransform transform){
        if(record==null||!record.ref.partition.equals(ContentRecord.ENTRY)||record.value.type!=SemanticValue.Type.PROPERTIES)return -1;
        Map<String,SemanticValue> fields=record.value.propertyValues();
        if(kind==Kind.FULL)return fields.isEmpty()?0:-1;
        int direction=direction(text(record,"facing"));if(direction<0)return -1;
        double[] vector=VECTORS[direction],facing=transform.direction(vector[0],vector[1],vector[2]),up=transform.direction(0,1,0);
        int mapped=direction(facing);if(mapped<0||up[0]!=0||up[2]!=0)return -1;
        if(kind==Kind.STAIRS){
            if(fields.size()!=2)return -1;String half=text(record,"half");if(!"bottom".equals(half)&&!"top".equals(half))return -1;
            boolean top="top".equals(half);if(up[1]<0)top=!top;
            return STAIR_META[mapped]|(top?4:0);
        }
        if(up[1]!=1)return -1;
        if(kind==Kind.CHEST)return fields.size()==1?CHEST_META[mapped]:-1;
        String role=text(record,"role");SemanticValue occupied=fields.get("occupied");
        if(fields.size()!=3||occupied==null||occupied.type!=SemanticValue.Type.BOOLEAN||occupied.bits()!=0
            ||(!VanillaContracts.FOOT.equals(role)&&!VanillaContracts.HEAD.equals(role)))return -1;
        // occupied是保存的来源事实；本能力不能创建正在睡眠的玩家，不悄悄把true改成false。
        return BED_META[mapped]|(VanillaContracts.HEAD.equals(role)?8:0);
    }
    private static int direction(String direction){if("north".equals(direction))return 0;if("south".equals(direction))return 1;if("west".equals(direction))return 2;if("east".equals(direction))return 3;return -1;}
    private static int direction(double[] direction){if(direction[1]!=0)return -1;if(direction[2]==-1)return 0;if(direction[2]==1)return 1;if(direction[0]==-1)return 2;if(direction[0]==1)return 3;return -1;}
}
