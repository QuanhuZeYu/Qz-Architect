package club.heiqi.qz_architect.client.appearance;

import java.util.Arrays;
import java.util.List;
import club.heiqi.qz_architect.content.vanilla.VanillaContracts;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.ContentRegistry;
import club.heiqi.qz_architect.core.content.SemanticValue;

/** 正式语义到本仓盒几何；不访问现场、metadata或NBT，不创建原版渲染器。
 * 北为局部前端z=0，facing只改变几何；资源材质由backend在客户端取得。 */
public final class VanillaAppearance {
    public interface Renderer { Model model(ContentRecord record); }
    private final ContentRegistry<Renderer> registry=new ContentRegistry<>("appearance");
    public VanillaAppearance() {
        for(String id:VanillaContracts.STAIRS)registry.register(id,"qz:vanilla",null,this::stairs);
        registry.register(VanillaContracts.CHEST,"qz:vanilla",null,this::chest);
        registry.register("minecraft:trapped_chest","qz:vanilla",null,this::chest);
        registry.register(VanillaContracts.BED,"qz:vanilla",null,this::bed);
    }
    public ContentRegistry<Renderer> registry(){return registry;}
    public Model model(ContentRecord record){
        if(!ContentRecord.ENTRY.equals(record.ref.partition))return null;
        Renderer renderer=registry.find(record.contract);return renderer==null?null:renderer.model(record);
    }
    private Model stairs(ContentRecord record){
        String facing=text(record,"facing"),half=text(record,"half");
        if(!direction(facing)||!("bottom".equals(half)||"top".equals(half)))return invalid();
        boolean top="top".equals(half);
        return new Model(record.contract,facing,Arrays.asList(new Box(0,top?.5:0,0,1,top?1:.5,1),
            new Box(0,top?0:.5,0,1,top?.5:1,.5)),"楼梯契约未提供邻角，只显示已保存的直阶形状");
    }
    private Model chest(ContentRecord record){
        String facing=text(record,"facing");if(!direction(facing))return invalid();
        // 库存来源不影响主体；没有双箱组合契约，不推测邻箱关系。
        return new Model("minecraft:planks",facing,Arrays.asList(new Box(.0625,0,.0625,.9375,.625,.9375),
            new Box(.0625,.625,.0625,.9375,.875,.9375),new Box(.4375,.4375,.03125,.5625,.6875,.0625)),
            "箱子使用简化箱体与锁扣，材质使用当前木板图集");
    }
    private Model bed(ContentRecord record){
        String facing=text(record,"facing"),role=text(record,"role");
        SemanticValue occupied=field(record,"occupied",SemanticValue.Type.BOOLEAN);
        if(!direction(facing)||!("head".equals(role)||"foot".equals(role))||occupied==null)return invalid();
        Box detail="head".equals(role)?new Box(.125,.5625,.0625,.875,.625,.3125):new Box(.0625,0,.75,.1875,.1875,.9375);
        return new Model("minecraft:wool",facing,Arrays.asList(new Box(0,.1875,0,1,.5625,1),detail),
            "床仅显示实际组成；床面与角色标记使用当前羊毛图集");
    }
    private static Model invalid(){return new Model(null,"north",java.util.Collections.emptyList(),"正式外观字段类型或值不受支持");}
    private static SemanticValue field(ContentRecord record,String name,SemanticValue.Type type){
        if(record.value.type!=SemanticValue.Type.PROPERTIES)return null;
        SemanticValue value=record.value.propertyValues().get(name);return value!=null&&value.type==type?value:null;
    }
    private static String text(ContentRecord record,String name){SemanticValue v=field(record,name,SemanticValue.Type.TEXT);return v==null?null:v.text();}
    private static boolean direction(String value){return "north".equals(value)||"south".equals(value)||"west".equals(value)||"east".equals(value);}
    public static final class Model {
        public final String texture,facing,reason;public final List<Box> boxes;
        Model(String texture,String facing,List<Box> boxes,String reason){this.texture=texture;this.facing=facing;this.boxes=java.util.Collections.unmodifiableList(boxes);this.reason=reason;}
    }
    public static final class Box {
        private static final int[][] CORNERS={{0,0,1,1,0,1,1,0,0,0,0,0},{0,1,0,1,1,0,1,1,1,0,1,1},
            {1,0,0,1,1,0,0,1,0,0,0,0},{0,0,1,0,1,1,1,1,1,1,0,1},
            {0,0,0,0,1,0,0,1,1,0,0,1},{1,0,1,1,1,1,1,1,0,1,0,0}};
        /** 每盒恰好六个四边面；后台可验算同一份顶点，backend不另建几何规则。 */
        public double[] face(int side,String facing){
            double[] vertices=new double[12];for(int i=0;i<4;i++){
                double[] p=point(CORNERS[side][i*3],CORNERS[side][i*3+1],CORNERS[side][i*3+2],facing);
                vertices[i*3]=p[0];vertices[i*3+1]=p[1];vertices[i*3+2]=p[2];
            }return vertices;
        }
        public final double x0,y0,z0,x1,y1,z1;
        Box(double x0,double y0,double z0,double x1,double y1,double z1){this.x0=x0;this.y0=y0;this.z0=z0;this.x1=x1;this.y1=y1;this.z1=z1;}
        /** 北向局部坐标绕格位中心旋转；输出仍限于本格，不生成其他组成。 */
        public double[] point(double x,double y,double z,String facing){
            x=x0+(x1-x0)*x;y=y0+(y1-y0)*y;z=z0+(z1-z0)*z;
            if("east".equals(facing))return new double[]{1-z,y,x};
            if("south".equals(facing))return new double[]{1-x,y,1-z};
            if("west".equals(facing))return new double[]{z,y,1-x};
            return new double[]{x,y,z};
        }
    }
}
