package club.heiqi.qz_architect.core.instance;

import java.util.Objects;
import java.util.UUID;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.construction.ConstructionConfig;
import club.heiqi.qz_architect.core.space.SpatialTransform;

/** 仅当前实例事实；内容不可变，实例身份与蓝图身份分开。临时交互和试调不属于保存记录。 */
public final class InstanceFacts {
    public enum Type { SURVIVAL, CREATIVE }
    public enum Phase { ADJUSTING, FIXED }
    public enum Scan { NOT_REQUESTED, AWAITING_IMPLEMENTATION, STOPPED, RUNNING, COMPLETE, FAILED, STOPPING }
    public enum Display { TERRAIN, PER_BLOCK }
    public final UUID id, owner;
    public final BlueprintIdentity content;
    public final int dimension;
    public final long sizeX, sizeY, sizeZ, revision;
    public final Type type;
    public final Phase phase;
    public final Scan scan;
    public final SpatialTransform transform;
    public final Display display;
    public final float opacity;
    public final String contentProblem;
    public final ConstructionConfig construction;
    public final boolean buildOn,buildStopping,containerLocked;
    public final UUID round;public final long resultRevision,discoveredRows,completedRows;public final String buildProblem;

    public InstanceFacts(UUID id, UUID owner, BlueprintIdentity content, int dimension, long sx, long sy, long sz,
        long revision, Type type, Phase phase, Scan scan, SpatialTransform transform, Display display,
        float opacity, String contentProblem) {
        this(id,owner,content,dimension,sx,sy,sz,revision,type,phase,scan,transform,display,opacity,contentProblem,ConstructionConfig.defaults(),false,false,false,null,0,0,0,"");
    }
    public InstanceFacts(UUID id,UUID owner,BlueprintIdentity content,int dimension,long sx,long sy,long sz,long revision,Type type,Phase phase,Scan scan,SpatialTransform transform,Display display,float opacity,String contentProblem,ConstructionConfig construction,boolean buildOn,boolean buildStopping,boolean containerLocked,UUID round,long resultRevision,long discoveredRows,long completedRows,String buildProblem){
        if (sx <= 0 || sy <= 0 || sz <= 0 || revision <= 0) throw new IllegalArgumentException("非法实例尺寸或版本");
        if (!Float.isFinite(opacity) || opacity < 0 || opacity > 1) throw new IllegalArgumentException("透明度须为0..1");
        if ((phase == Phase.ADJUSTING) != (scan == Scan.NOT_REQUESTED)) throw new IllegalArgumentException("实例阶段与扫描事实矛盾");
        if(resultRevision<0||discoveredRows<0||completedRows<0||completedRows>discoveredRows)throw new IllegalArgumentException("建造进度计数无效");
        this.construction=Objects.requireNonNull(construction);this.buildOn=buildOn;this.buildStopping=buildStopping;this.containerLocked=containerLocked;this.round=round;this.resultRevision=resultRevision;this.discoveredRows=discoveredRows;this.completedRows=completedRows;this.buildProblem=Objects.requireNonNull(buildProblem);
        this.id=Objects.requireNonNull(id); this.owner=Objects.requireNonNull(owner); this.content=Objects.requireNonNull(content);
        this.dimension=dimension; sizeX=sx; sizeY=sy; sizeZ=sz; this.revision=revision; this.type=Objects.requireNonNull(type);
        this.phase=Objects.requireNonNull(phase); this.scan=Objects.requireNonNull(scan); this.transform=Objects.requireNonNull(transform);
        this.display=Objects.requireNonNull(display); this.opacity=opacity; this.contentProblem=contentProblem;
    }
    /** 配置变更保留当前扫描与建造事实，由宿主在提交边界裁决是否允许修改。 */
    public InstanceFacts construction(ConstructionConfig config) {
        return construction(config,buildOn,buildStopping,containerLocked,round,resultRevision,discoveredRows,completedRows,buildProblem);
    }
    public InstanceFacts construction(ConstructionConfig config,boolean enabled,boolean stopping,boolean locked,UUID round,long resultRevision,long rows,long completed,String problem){
        return new InstanceFacts(id,owner,content,dimension,sizeX,sizeY,sizeZ,Math.incrementExact(revision),type,phase,scan,transform,display,opacity,contentProblem,config,enabled,stopping,locked,round,resultRevision,rows,completed,problem);
    }
    /** 位置改变使旧世界扫描与建造进度失效；内容、方向和展示配置保持当前事实。 */
    public InstanceFacts move(long x,long y,long z) {
        return new InstanceFacts(id,owner,content,dimension,sizeX,sizeY,sizeZ,Math.incrementExact(revision),type,
            Phase.ADJUSTING,Scan.NOT_REQUESTED,transform.move(x,y,z),display,opacity,contentProblem,
            construction,false,false,false,null,0,0,0,"");
    }
    /** 扫描、建造和容器收尾共用同一互斥事实；复原作业的运行状态归会话维护。 */
    public boolean constructionBusy() {
        return buildOn||buildStopping||containerLocked||scan==Scan.RUNNING||scan==Scan.STOPPING;
    }
    public boolean contentAvailable() { return contentProblem == null; }
}