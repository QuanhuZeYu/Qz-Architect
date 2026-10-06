package club.heiqi.qz_architect.client.appearance;

import club.heiqi.qz_architect.client.PreviewPart;

/** 实体纯外观：位置点附近小盒和朝向条。只消费独立数值，不进入ItemRenderer或实体生命周期。
 * yaw=0朝南，正yaw朝西，正pitch朝下；实例镜像/旋转由公共空间变换作用到这些连续顶点。 */
public final class EntityAppearance {
    private EntityAppearance(){}
    public static double[] direction(float yaw,float pitch){
        double y=Math.toRadians(yaw),p=Math.toRadians(pitch);
        return new double[]{-Math.sin(y)*Math.cos(p),-Math.sin(p),Math.cos(y)*Math.cos(p)};
    }
    /** 六面小盒与六面方向条，固定12面；不会占据或替换方块格位。 */
    public static double[] face(PreviewPart.EntityMark entity,int side){
        boolean marker=side>=6;side%=6;
        VanillaAppearance.Box box=marker?new VanillaAppearance.Box(-.025,-.025,.125,.025,.025,.375):
            new VanillaAppearance.Box(-.125,-.125,-.125,.125,.125,.125);
        double[] vertices=box.face(side,"north");double y=Math.toRadians(entity.yaw),p=Math.toRadians(entity.pitch);
        for(int i=0;i<4;i++){
            double x=vertices[i*3],v=vertices[i*3+1],z=vertices[i*3+2];
            double py=v*Math.cos(p)-z*Math.sin(p),pz=v*Math.sin(p)+z*Math.cos(p);
            vertices[i*3]=entity.x+x*Math.cos(y)-pz*Math.sin(y);
            vertices[i*3+1]=entity.y+py;vertices[i*3+2]=entity.z+x*Math.sin(y)+pz*Math.cos(y);
        }return vertices;
    }
    public static String reason(PreviewPart.EntityMark entity){
        if(!entity.droppedItem)return "未知实体尚无专用外观，显示位置与朝向占位";
        if(entity.item==null)return "掉落物的正式物品身份缺失或超出外观长度预算，显示占位";
        return "掉落物使用位置小盒与朝向条，不还原物品专用模型";
    }
}
