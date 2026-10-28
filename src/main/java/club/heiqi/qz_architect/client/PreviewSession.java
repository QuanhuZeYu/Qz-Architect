package club.heiqi.qz_architect.client;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import club.heiqi.qz_architect.core.library.SharedContentAccess;
import club.heiqi.qz_architect.core.space.SpatialTransform;

/** 每个用途独立持有展示条件；服务端完成事实可经completed接口接入，不做世界扫描。 */
public final class PreviewSession {
    public enum Mode { TERRAIN, BLOCKS }
    public final int id,dimension;
    public long sx,sy,sz;
    public SpatialTransform transform;
    public Mode mode=Mode.TERRAIN;
    public float opacity=.5f;
    club.heiqi.qz_architect.core.construction.ConstructionConfig construction=club.heiqi.qz_architect.core.construction.ConstructionConfig.defaults();
    double scanPosition;
    public String status="准备文件中";
    SharedContentAccess.Lease lease;
    java.nio.file.Path source;
    club.heiqi.qz_architect.core.library.BlueprintIdentity expectedContent;
    boolean opening;
    long[] openingAnchor;
    final Map<PreviewPart.Key,PreviewBackend.Mesh> meshes=new LinkedHashMap<>();
    final Set<PreviewPart.Key> completed=new HashSet<>();
    final Set<String> reportedReasons=new HashSet<>();
    final Set<Long> completedEntities=new HashSet<>();
    final Set<PreviewPart.Key> completionReady=new HashSet<>(),completionFailed=new HashSet<>();
    final Map<PreviewPart.Key,java.util.List<club.heiqi.qz_architect.core.instance.PreviewCompletions.Row>> completionRows=new LinkedHashMap<>();
    java.util.UUID instance,round;long resultRevision=-1;
    // 全图按层顺序准备；相机移动不改变需求，也不淘汰已经生成的结构。
    private long nextX,nextY,nextZ;
    PreviewPart.Key nextPart(){
        syncOrientation();
        return nextY<partCount(sy)?new PreviewPart.Key(nextX,nextY,nextZ):null;
    }
    void partRequested(){
        if(++nextX>=partCount(sx)){nextX=0;if(++nextZ>=partCount(sz)){nextZ=0;nextY++;}}
    }
    private static long partCount(long size){return (size-1)/PreviewPart.EDGE+1;}
    void replaceCompleted(PreviewPart.Key part,java.util.List<club.heiqi.qz_architect.core.instance.PreviewCompletions.Row> rows){
        completionRows.put(part,new java.util.ArrayList<>(rows));rebuildCompletions();
        completionReady.add(part);
    }
    long completionRevision;
    private void rebuildCompletions(){completionRevision++;completed.clear();completedEntities.clear();for(java.util.List<club.heiqi.qz_architect.core.instance.PreviewCompletions.Row> rows:completionRows.values())for(club.heiqi.qz_architect.core.instance.PreviewCompletions.Row row:rows)if(row.body)completed.add(new PreviewPart.Key(row.x,row.y,row.z));else completedEntities.add(row.entity);}
    void completionFacts(java.util.UUID nextRound,long revision){
        if(java.util.Objects.equals(round,nextRound)&&resultRevision==revision)return;
        completionRevision++;round=nextRound;resultRevision=revision;completionRows.clear();completed.clear();completedEntities.clear();completionReady.clear();completionFailed.clear();
    }
    long generation;
    boolean closed,active,failed;
    long transformRevision;
    private int[] modelBasis;
    private SpatialTransform observedTransform;
    /** 平移只更新绘制矩阵；姿态改变立即释放旧模型并淘汰全部在途构建。 */
    void syncOrientation(){
        if(transform==null||observedTransform==transform)return;
        observedTransform=transform;
        int[] next=transform.basis();
        if(java.util.Arrays.equals(modelBasis,next))return;
        boolean prepared=modelBasis!=null;modelBasis=next;transformRevision++;
        if(prepared)invalidate();
    }
    void transformChanged(){syncOrientation();}
    PreviewSession(int id,int dimension){this.id=id;this.dimension=dimension;}
    void opened(SharedContentAccess.Lease lease,long[] size,long x,long y,long z){
        this.lease=lease;sx=size[0];sy=size[1];sz=size[2];
        transform=SpatialTransform.identity(sx,sy,sz).move(x,y,z);openingAnchor=null;status="局部准备中";
    }
    public void completed(long x,long y,long z,boolean value){
        PreviewPart.Key key=new PreviewPart.Key(x,y,z);if(value?completed.add(key):completed.remove(key))completionRevision++;
    }
    void invalidate(){generation++;for(PreviewBackend.Mesh mesh:meshes.values())mesh.close();meshes.clear();nextX=nextY=nextZ=0;}
    final PreviewBounds bounds=new PreviewBounds();
    public double distanceSquared(double x,double y,double z){
        if(transform==null)return 0;bounds.update(transform,sx,sy,sz);return bounds.distanceSquared(x,y,z);
    }
    static double distanceSquared(SpatialTransform transform,long sx,long sy,long sz,double x,double y,double z){
        if(transform==null)return 0;
        double[] min={Double.POSITIVE_INFINITY,Double.POSITIVE_INFINITY,Double.POSITIVE_INFINITY};
        double[] max={Double.NEGATIVE_INFINITY,Double.NEGATIVE_INFINITY,Double.NEGATIVE_INFINITY};
        for(int i=0;i<8;i++){double[] p=transform.point((i&1)==0?0:sx,(i&2)==0?0:sy,(i&4)==0?0:sz);
            for(int a=0;a<3;a++){min[a]=Math.min(min[a],p[a]);max[a]=Math.max(max[a],p[a]);}}
        double[] point={x,y,z};double sum=0;for(int a=0;a<3;a++){double d=Math.max(0,Math.max(min[a]-point[a],point[a]-max[a]));sum+=d*d;}return sum;
    }
}
