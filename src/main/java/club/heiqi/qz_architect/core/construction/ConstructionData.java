package club.heiqi.qz_architect.core.construction;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import club.heiqi.qz_architect.core.content.ContentRecord;
import club.heiqi.qz_architect.core.content.RecordRef;
import club.heiqi.qz_architect.core.content.SemanticValue;
import club.heiqi.qz_architect.core.construction.ConstructionStatus.Mode;

/** 内容安装、现场复核和材料结算共用的施工数据，与扫描作业生命周期无关。 */
public final class ConstructionData {
    private ConstructionData(){}
    public enum Status { SATISFIED, NEEDED, CONFLICT, UNSUPPORTED }
    public static final class Material {
        public final String identity; public final int damage; public final long count;
        public Material(String identity,int damage,long count) { this.identity=Objects.requireNonNull(identity);this.damage=damage;this.count=count;if(count<=0)throw new IllegalArgumentException("非法材料数量"); }
    }
    public static final class Result {
        public final Status status; public final Material material; public final String reason;
        public Result(Status status,Material material,String reason) {this.status=status;this.material=material;this.reason=reason;}
        public static Result of(Status status,String reason) {return new Result(status,null,reason);}
    }
    public interface Capability { Result compare(ContentRecord target,Actual actual,Mode mode); }
    public static final class Target {
        public final long x,y,z; public final RecordRef ref;
        /** 持有解析内容、来源坐标与实际捕获的格位成员，供安装与现场复核共享。 */
        public final ContentRecord content;public final List<Target> members;public final long semanticBytes;
        public Target(long x,long y,long z,RecordRef ref){this(x,y,z,ref,null,java.util.Collections.emptyList());}
        public Target(long x,long y,long z,RecordRef ref,ContentRecord content,List<Target> members){this(x,y,z,ref,content,members,0);}
        public Target(long x,long y,long z,RecordRef ref,ContentRecord content,List<Target> members,long semanticBytes){
            if(members.size()>64)throw new IllegalArgumentException("安装组成员超限");
            this.x=x;this.y=y;this.z=z;this.ref=Objects.requireNonNull(ref);this.content=content;this.members=java.util.Collections.unmodifiableList(new ArrayList<>(members));this.semanticBytes=semanticBytes;
        }
    }
    public static final class Actual {
        public final Target target;public final String identity;public final SemanticValue state;public final boolean tileEntity;
        /** 同一 Source 内的原始观测凭证，用途限定为并发核对与诊断。 */
        public final int sourceToken;
        public final List<Actual> members;public final boolean solidSupport,replaceable;
        /** state 为 null 表示正式解释缺失，现场变化仍由 sourceToken 标识。 */
        public Actual(Target target,String identity,SemanticValue state,int sourceToken,boolean tileEntity,boolean solidSupport,List<Actual> members){
            this(target,identity,state,sourceToken,tileEntity,solidSupport,members,"minecraft:air".equals(identity)&&!tileEntity);
        }
        public Actual(Target target,String identity,SemanticValue state,int sourceToken,boolean tileEntity,boolean solidSupport,List<Actual> members,boolean replaceable){
            this.replaceable=replaceable&&!tileEntity;
            this.target=target;this.identity=Objects.requireNonNull(identity);this.state=state;this.sourceToken=sourceToken;this.tileEntity=tileEntity;this.solidSupport=solidSupport;this.members=java.util.Collections.unmodifiableList(new ArrayList<>(members));
        }
        public long bytes(){long size=Math.addExact(target.semanticBytes,224L+identity.length()*2L);if(state!=null)size=Math.addExact(size,state.memoryBytes());for(Actual member:members)size=Math.addExact(size,member.bytes());return size;}
    }
    public interface Source extends AutoCloseable { Actual read(Target target) throws IOException;
        /** 单个现场值的保守上界；平台注册表变化后，新用途重新声明。 */
        default long maximumCellBytes(){return 512;}
        @Override void close() throws IOException;
    }
    public static final class Prepared {
        public final List<Target> targets;public final long bytes,minimum;
        public Prepared(List<Target> targets,long bytes,long minimum){this.targets=java.util.Collections.unmodifiableList(new ArrayList<>(targets));this.bytes=bytes;this.minimum=minimum;}
    }
}
