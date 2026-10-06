package club.heiqi.qz_architect.core.space;

import java.util.UUID;
import club.heiqi.qz_architect.core.instance.InstanceFacts;

/** 工具按完整包围框点选；仅计算位置，不读取预览、世界或内容本体。 */
public final class WorldInteraction {
    private WorldInteraction() {}
    public static UUID pick(Iterable<InstanceFacts> instances,int dimension,double[] eye,double[] look,double reach,double blockDistance) {
        check(eye);check(look);
        if(!Double.isFinite(reach)||reach<0||!Double.isFinite(blockDistance)||blockDistance<0)throw new IllegalArgumentException("非法交互距离");
        double norm=Math.sqrt(look[0]*look[0]+look[1]*look[1]+look[2]*look[2]);
        if(!Double.isFinite(norm)||norm==0)throw new IllegalArgumentException("非法视线");
        double[] direction={look[0]/norm,look[1]/norm,look[2]/norm};
        UUID inside=null,nearest=null;double nearestDistance=Math.min(reach,blockDistance);
        for(InstanceFacts facts:instances){
            if(facts.dimension!=dimension)continue;
            double[] min={Double.POSITIVE_INFINITY,Double.POSITIVE_INFINITY,Double.POSITIVE_INFINITY};
            double[] max={Double.NEGATIVE_INFINITY,Double.NEGATIVE_INFINITY,Double.NEGATIVE_INFINITY};
            for(int i=0;i<8;i++){
                double[] point=facts.transform.point((i&1)==0?0:facts.sizeX,(i&2)==0?0:facts.sizeY,(i&4)==0?0:facts.sizeZ);
                for(int a=0;a<3;a++){min[a]=Math.min(min[a],point[a]);max[a]=Math.max(max[a],point[a]);}
            }
            boolean contains=true;for(int a=0;a<3;a++)contains&=eye[a]>=min[a]&&eye[a]<max[a];
            if(contains){if(inside==null||facts.id.compareTo(inside)<0)inside=facts.id;continue;}
            double enter=0,exit=Math.min(reach,blockDistance);
            for(int a=0;a<3;a++){
                if(direction[a]==0){if(eye[a]<min[a]||eye[a]>max[a]){exit=-1;break;}}
                else{double first=(min[a]-eye[a])/direction[a],last=(max[a]-eye[a])/direction[a];
                    enter=Math.max(enter,Math.min(first,last));exit=Math.min(exit,Math.max(first,last));}
            }
            if(enter<=exit&&(nearest==null||enter<nearestDistance||(enter==nearestDistance&&facts.id.compareTo(nearest)<0))){nearest=facts.id;nearestDistance=enter;}
        }
        return inside==null?nearest:inside;
    }
    /** 保持原始朝向，固定右键的目标与视线；返回现有实例创建协议使用的世界锚点。 */
    public static long[] placementAnchor(long sx,long sy,long sz,long[] target,double[] look) {
        SpatialTransform.identity(sx,sy,sz);check(look);
        if(target==null||target.length!=3)throw new IllegalArgumentException("非法放置目标");
        // 中央由完整边界框 [0,size] 逐轴 floor 得到；偶数尺寸不能用格位索引中心。
        long[] align={sx/2,0,sz/2};
        if(look[0]==0&&look[2]==0){if(look[1]==0)throw new IllegalArgumentException("非法视线");align[1]=look[1]<0?sy-1:0;}
        else if(Math.abs(look[0])>=Math.abs(look[2]))align[0]=look[0]>0?0:sx-1;
        else align[2]=look[2]>0?0:sz-1;
        long[] size={sx,sy,sz},anchor=new long[3];
        for(int a=0;a<3;a++)anchor[a]=Math.addExact(target[a],Math.subtractExact(size[a]/2,align[a]));
        return anchor;
    }
    private static void check(double[] value){
        if(value==null||value.length!=3)throw new IllegalArgumentException("非法三轴值");
        for(double axis:value)if(!Double.isFinite(axis))throw new IllegalArgumentException("非法三轴值");
    }
}
