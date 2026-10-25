package club.heiqi.qz_architect.client;

import java.io.IOException;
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
    public String status="准备文件中";
    SharedContentAccess.Lease lease;
    java.nio.file.Path source;
    club.heiqi.qz_architect.core.library.BlueprintIdentity expectedContent;
    boolean opening;
    final Map<PreviewPart.Key,PreviewBackend.Mesh> meshes=new LinkedHashMap<>();
    final Set<PreviewPart.Key> pending=new HashSet<>();
    final Set<PreviewPart.Key> completed=new HashSet<>();
    final Set<String> reportedReasons=new HashSet<>();
    final Set<Long> completedEntities=new HashSet<>();
    final Set<PreviewPart.Key> completionReady=new HashSet<>(),completionFailed=new HashSet<>();
    final Map<PreviewPart.Key,java.util.List<club.heiqi.qz_architect.core.instance.PreviewCompletions.Row>> completionRows=new LinkedHashMap<>();
    java.util.UUID instance,round;long resultRevision=-1;
    java.util.List<PreviewPart.Key> demanded=java.util.Collections.emptyList();
    SpatialTransform demandTransform;double demandX,demandY,demandZ;float demandYaw,demandPitch;
    void replaceCompleted(PreviewPart.Key part,java.util.List<club.heiqi.qz_architect.core.instance.PreviewCompletions.Row> rows){
        completionRows.put(part,new java.util.ArrayList<>(rows));rebuildCompletions();
        completionReady.add(part);
    }
    void retainCompletions(Set<PreviewPart.Key> keys){
        if(completionRows.keySet().retainAll(keys))rebuildCompletions();completionReady.retainAll(keys);completionFailed.retainAll(keys);
    }
    private void rebuildCompletions(){completed.clear();completedEntities.clear();for(java.util.List<club.heiqi.qz_architect.core.instance.PreviewCompletions.Row> rows:completionRows.values())for(club.heiqi.qz_architect.core.instance.PreviewCompletions.Row row:rows)if(row.body)completed.add(new PreviewPart.Key(row.x,row.y,row.z));else completedEntities.add(row.entity);}
    void completionFacts(java.util.UUID nextRound,long revision){
        if(java.util.Objects.equals(round,nextRound)&&resultRevision==revision)return;
        round=nextRound;resultRevision=revision;completionRows.clear();completed.clear();completedEntities.clear();completionReady.clear();completionFailed.clear();
    }
    long generation;
    boolean closed,active,failed;
    long transformRevision;
    void transformChanged(){transformRevision++;pending.clear();}
    PreviewSession(int id,int dimension){this.id=id;this.dimension=dimension;}
    void opened(SharedContentAccess.Lease lease,long[] size,long x,long y,long z){
        this.lease=lease;sx=size[0];sy=size[1];sz=size[2];
        transform=SpatialTransform.identity(sx,sy,sz).move(x,y,z);status="局部准备中";
    }
    public void completed(long x,long y,long z,boolean value){
        PreviewPart.Key key=new PreviewPart.Key(x,y,z);if(value)completed.add(key);else completed.remove(key);
    }
    void invalidate(){generation++;meshes.clear();pending.clear();}
    void release() throws IOException {closed=true;invalidate();if(lease!=null){lease.close();lease=null;}}
    public double distanceSquared(double x,double y,double z){return distanceSquared(transform,sx,sy,sz,x,y,z);}
    static double distanceSquared(SpatialTransform transform,long sx,long sy,long sz,double x,double y,double z){
        if(transform==null)return 0;
        double[] min={Double.POSITIVE_INFINITY,Double.POSITIVE_INFINITY,Double.POSITIVE_INFINITY};
        double[] max={Double.NEGATIVE_INFINITY,Double.NEGATIVE_INFINITY,Double.NEGATIVE_INFINITY};
        for(int i=0;i<8;i++){double[] p=transform.point((i&1)==0?0:sx,(i&2)==0?0:sy,(i&4)==0?0:sz);
            for(int a=0;a<3;a++){min[a]=Math.min(min[a],p[a]);max[a]=Math.max(max[a],p[a]);}}
        double[] point={x,y,z};double sum=0;for(int a=0;a<3;a++){double d=Math.max(0,Math.max(min[a]-point[a],point[a]-max[a]));sum+=d*d;}return sum;
    }
}
