package club.heiqi.qz_architect.client;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import club.heiqi.qz_architect.client.appearance.AppearanceTransforms;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.ContentRegistry;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.space.SpatialTransform;

/** 来源缓存保持不变；每次姿态准备在目标坐标中解释状态与邻接，输出仍归来源分区管理。 */
final class PreviewOrientation {
    final PreviewPart source, target;
    private final SpatialTransform orientation;
    private final int[] basis;
    final boolean reflected;

    PreviewOrientation(PreviewPart source, SpatialTransform transform) {
        this.source=source;basis=transform.basis();
        orientation=SpatialTransform.restore(1,1,1,0,0,0,basis);
        int parity=1;
        for(int i=0;i<3;i++){
            if(basis[i]<0)parity=-parity;
            for(int j=i+1;j<3;j++)if(Math.abs(basis[i])>Math.abs(basis[j]))parity=-parity;
        }
        reflected=parity<0;
        if(orientation.isTranslation()){target=source;return;}
        ContentRegistry<AppearanceTransforms.Capability> transforms=AppearanceTransforms.snapshot();
        Map<PreviewPart.Key,ContentRecord> neighbors=new HashMap<>();
        Map<PreviewPart.Key,SemanticValue> data=new HashMap<>();
        Map<PreviewPart.Key,String> problems=new HashMap<>();
        Map<PreviewPart.Key,club.heiqi.qz_architect.core.construction.ConstructionData.Interpretation> contentStates=new HashMap<>();
        for(Map.Entry<PreviewPart.Key,ContentRecord> entry:source.neighbors.entrySet()){
            PreviewPart.Key key=entry.getKey(),next=key(key.x,key.y,key.z);
            AppearanceTransforms.Result result=AppearanceTransforms.transform(transforms,source,key,entry.getValue(),orientation);
            neighbors.put(next,result.record);
            if(result.content!=null)contentStates.put(next,result.content);
            if(result.data!=null)data.put(next,result.data);
            String problem=source.appearanceProblems.get(key);
            if(problem==null)problem=result.problem;
            if(problem!=null)problems.put(next,problem);
        }
        target=new PreviewPart(source.key,new ArrayList<>(),neighbors,source.entities,source.entityReason,data,problems,source.blockContent,contentStates);
    }

    PreviewPart.Key key(long x,long y,long z){
        long[] point=orientation.cell(x,y,z);return new PreviewPart.Key(point[0],point[1],point[2]);
    }
    PreviewPart.Cell cell(PreviewPart.Cell source){
        PreviewPart.Key key=key(source.x,source.y,source.z);
        return new PreviewPart.Cell(key.x,key.y,key.z,target.neighbors.get(key));
    }
    /** 连续位置随实例移动；实际恢复保留 yaw/pitch，方向条必须逆消除分区的姿态矩阵。 */
    void sourceEntityVertex(double[] vertices,double x,double y,double z){
        for(int corner=0;corner<4;corner++){
            double[] target={vertices[corner*3]-x,vertices[corner*3+1]-y,vertices[corner*3+2]-z},local={0,0,0};
            for(int row=0;row<3;row++)local[Math.abs(basis[row])-1]=(basis[row]<0?-1:1)*target[row];
            vertices[corner*3]=x+local[0];vertices[corner*3+1]=y+local[1];vertices[corner*3+2]=z+local[2];
        }
        if(reflected)for(int corner=0;corner<2;corner++)for(int axis=0;axis<3;axis++){
            double value=vertices[corner*3+axis];vertices[corner*3+axis]=vertices[(3-corner)*3+axis];vertices[(3-corner)*3+axis]=value;
        }
    }
    /** 目标模型逆映射回来源分区，经绘制矩阵正向映射后呈现目标姿态。 */
    void sourceVertex(double[] vertices,int corner,long x,long y,long z,double vx,double vy,double vz){
        double[] target={vx-.5,vy-.5,vz-.5},local={0,0,0};
        for(int row=0;row<3;row++)local[Math.abs(basis[row])-1]=(basis[row]<0?-1:1)*target[row]+.5;
        vertices[corner*3]=x+local[0];vertices[corner*3+1]=y+local[1];vertices[corner*3+2]=z+local[2];
    }
}
