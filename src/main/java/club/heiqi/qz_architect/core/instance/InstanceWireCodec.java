package club.heiqi.qz_architect.core.instance;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.space.SpatialTransform;

/** 当前连接的实例事实编码，不编码权限声明、历史回复或蓝图本体。 */
public final class InstanceWireCodec {
    public static final int MAX_PACKET=1024*1024, MAX_ROWS=1024, MAX_INTENTS=64, MAX_TEXT=8192;
    public enum Action { HELLO, DIRECTORY, DETAIL, CREATE, BEGIN, COMMIT, DISPLAY, ABANDON, SCAN, CANCEL, ADMIN_CONFIRM, CANCEL_CREATE, SCAN_RESULTS, CANCEL_RESULTS, MATERIALS, DEPOSIT, WITHDRAW, FORCE_CANCEL, BUILD, CONSTRUCTION_CONFIG, AUTO_DEPOSIT, PREVIEW_COMPLETIONS, CANCEL_PREVIEW_COMPLETIONS }
    public enum Kind { WELCOME, DIRECTORY, RESULT, ERROR, ACCEPTED, SCAN_RESULTS, MATERIALS, MATERIAL_RESULT, PREVIEW_COMPLETIONS }
    public static final class Request {
        public boolean buildEnabled;public club.heiqi.qz_architect.core.construction.ConstructionConfig construction;
        public String materialKey="",keyCursor="",query="";public long amount,containerRevision;public int slot;
        public final Action action;
        public final UUID epoch, request, instance, operation;
        public final long revision, x,y,z;
        public final BlueprintIdentity content;
        public final InstanceFacts.Type type;
        public final InstanceDirectory.OperationKind operationKind;
        public final InstanceFacts.Display display;
        public final float opacity;
        public final List<Adjustment> ordered;
        public final UUID artifact;public final long cursor;public final int filter;
        public Request(Action action, UUID epoch, UUID request, UUID instance, UUID operation, long revision,
            long x,long y,long z, BlueprintIdentity content, InstanceFacts.Type type,
            InstanceDirectory.OperationKind operationKind, InstanceFacts.Display display, float opacity, List<Adjustment> ordered) {
            this(action,epoch,request,instance,operation,revision,x,y,z,content,type,operationKind,display,opacity,ordered,null,0,-1);
        }
        public Request(Action action, UUID epoch, UUID request, UUID instance, UUID operation, long revision,
            long x,long y,long z, BlueprintIdentity content, InstanceFacts.Type type, InstanceDirectory.OperationKind operationKind,
            InstanceFacts.Display display,float opacity,List<Adjustment> ordered,UUID artifact,long cursor,int filter) {
            if(cursor<0)throw new IllegalArgumentException("扫描结果游标无效");ScanResults.filter(filter);
            this.artifact=artifact;this.cursor=cursor;this.filter=filter;
            this.action=Objects.requireNonNull(action);this.epoch=Objects.requireNonNull(epoch);this.request=Objects.requireNonNull(request);
            this.instance=instance;this.operation=operation;this.revision=revision;this.x=x;this.y=y;this.z=z;
            this.content=content;this.type=type;this.operationKind=operationKind;this.display=display;this.opacity=opacity;
            if(ordered!=null&&ordered.size()>MAX_INTENTS)throw new IllegalArgumentException("调整意图过多");
            this.ordered=ordered==null?Collections.emptyList():Collections.unmodifiableList(new ArrayList<>(ordered));
        }
    }
    public static final class Row {
        public final UUID id,owner;public final int dimension;public final long revision;
        public final InstanceFacts.Type type;public final InstanceFacts.Phase phase;
        public Row(InstanceFacts f){this(f.id,f.owner,f.dimension,f.revision,f.type,f.phase);}
        public Row(UUID id,UUID owner,int dimension,long revision,InstanceFacts.Type type,InstanceFacts.Phase phase){
            if(revision<=0)throw new IllegalArgumentException("非法目录版本");
            this.id=Objects.requireNonNull(id);this.owner=Objects.requireNonNull(owner);this.dimension=dimension;this.revision=revision;
            this.type=Objects.requireNonNull(type);this.phase=Objects.requireNonNull(phase);
        }
    }
    public static final class Occupation {
        public final UUID id,player,connection;public final long revision;public final InstanceDirectory.OperationKind kind;
        public Occupation(InstanceDirectory.Operation o){this(o.id,o.player,o.connection,o.revision,o.kind);}
        public Occupation(UUID id,UUID player,UUID connection,long revision,InstanceDirectory.OperationKind kind){
            this.id=Objects.requireNonNull(id);this.player=Objects.requireNonNull(player);this.connection=Objects.requireNonNull(connection);
            if(revision<=0)throw new IllegalArgumentException("非法操作版本");this.revision=revision;this.kind=Objects.requireNonNull(kind);
        }
    }
    public static final class Detail {
        public final InstanceFacts facts;public final Occupation operation;public final boolean hasItems;
        public Detail(InstanceDirectory.Detail d){this(d.facts,d.operation==null?null:new Occupation(d.operation),d.hasItems);}
        public Detail(InstanceFacts facts,Occupation operation){this(facts,operation,false);}
        public Detail(InstanceFacts facts,Occupation operation,boolean hasItems){this.facts=Objects.requireNonNull(facts);this.operation=operation;this.hasItems=hasItems;}
    }
    public static final class Reply {
        public final Kind kind;public final UUID epoch,request,changed,token;public final long version;
        public final List<Row> rows;public final Detail detail;public final InstanceDirectory.Code code;public final String message;
        public Materials.Page materials;public Materials.Result materialResult;public PreviewCompletions.Page previewCompletions;
        public final ScanResults.Page scanResults;
        public final UUID snapshot;public final long sequence;public final int partIndex,partCount;
        public Reply(Kind kind,UUID epoch,UUID request,long version,UUID changed,UUID token,List<Row> rows,
            Detail detail,InstanceDirectory.Code code,String message){
            this(kind,epoch,request,version,changed,token,rows,detail,code,message,null,0,0,0);
        }
        public Reply(Kind kind,UUID epoch,UUID request,long version,UUID changed,UUID token,List<Row> rows,
            Detail detail,InstanceDirectory.Code code,String message,UUID snapshot,long sequence,int partIndex,int partCount){
            this(kind,epoch,request,version,changed,token,rows,detail,code,message,snapshot,sequence,partIndex,partCount,null);
        }
        public Reply(Kind kind,UUID epoch,UUID request,long version,UUID changed,UUID token,List<Row> rows,
            Detail detail,InstanceDirectory.Code code,String message,UUID snapshot,long sequence,int partIndex,int partCount,ScanResults.Page scanResults){
            if((kind==Kind.SCAN_RESULTS)!=(scanResults!=null))throw new IllegalArgumentException("扫描结果回复字段无效");
            this.scanResults=scanResults;
            this.kind=Objects.requireNonNull(kind);this.epoch=Objects.requireNonNull(epoch);this.request=request;
            if(version<0)throw new IllegalArgumentException("非法目录版本");this.version=version;this.changed=changed;this.token=token;
            if(rows!=null&&rows.size()>MAX_ROWS)throw new IllegalArgumentException("实例目录超过本包上限");
            this.rows=rows==null?Collections.emptyList():Collections.unmodifiableList(new ArrayList<>(rows));
            this.detail=detail;this.code=code;this.message=message;
            this.snapshot=snapshot;this.sequence=sequence;this.partIndex=partIndex;this.partCount=partCount;
            if(kind==Kind.DIRECTORY){
                long maxParts=((long)Integer.MAX_VALUE+MAX_ROWS-1)/MAX_ROWS;
                if(snapshot==null||sequence<=0||partCount<=0||partCount>maxParts||partIndex<0||partIndex>=partCount)
                    throw new IllegalArgumentException("非法目录分片身份或范围");
                if((partIndex<partCount-1&&this.rows.size()!=MAX_ROWS)||(partCount>1&&this.rows.isEmpty()))
                    throw new IllegalArgumentException("非法目录分片行数");
                if(detail!=null||code!=null||token!=null||message!=null)throw new IllegalArgumentException("目录片只能含轻量事实");
            }else if(snapshot!=null||sequence!=0||partIndex!=0||partCount!=0||!this.rows.isEmpty())
                throw new IllegalArgumentException("非目录回复不得携带目录分片");
        }
    }
    /** 全目录按包大小分片；MAX_ROWS限制单包，绝不限制合法实例总量。 */
    public static void directoryParts(UUID epoch,UUID request,long version,UUID changed,long sequence,
        List<Row> rows,java.util.function.Consumer<Reply> sender){
        UUID snapshot=UUID.randomUUID();int count=(int)Math.max(1,((long)rows.size()+MAX_ROWS-1)/MAX_ROWS);
        for(int index=0;index<count;index++){
            int from=index*MAX_ROWS;int to=(int)Math.min(rows.size(),(long)from+MAX_ROWS);
            sender.accept(new Reply(Kind.DIRECTORY,epoch,request,version,changed,null,rows.subList(from,to),
                null,null,null,snapshot,sequence,index,count));
        }
    }
    private interface Writer {void write(DataOutputStream out)throws IOException;}
    private static byte[] encode(Writer writer)throws IOException {
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();DataOutputStream out=new DataOutputStream(bytes);writer.write(out);out.flush();
        if(bytes.size()>MAX_PACKET)throw new IOException("实例包过大");return bytes.toByteArray();
    }
    public static byte[] encodeRequest(Request r)throws IOException{return encode(o->{
        o.writeByte(r.action.ordinal());uuid(o,r.epoch);uuid(o,r.request);
        switch(r.action){
            case HELLO:case DIRECTORY:break;
            case DETAIL:uuid(o,r.instance);break;
            case PREVIEW_COMPLETIONS:uuid(o,r.instance);optional(o,r.artifact);o.writeLong(r.revision);o.writeLong(r.x);o.writeLong(r.y);o.writeLong(r.z);o.writeLong(r.cursor);break;
            case CANCEL_PREVIEW_COMPLETIONS:uuid(o,r.operation);break;
            case SCAN_RESULTS:uuid(o,r.instance);optional(o,r.artifact);o.writeLong(r.cursor);o.writeInt(r.filter);break;
            case CANCEL_RESULTS:uuid(o,r.operation);break;
            case MATERIALS:uuid(o,r.instance);optional(o,r.artifact);text(o,r.keyCursor);text(o,r.query);break;
            case DEPOSIT:case WITHDRAW:uuid(o,r.instance);o.writeLong(r.revision);o.writeLong(r.containerRevision);o.writeInt(r.slot);text(o,r.materialKey);o.writeLong(r.amount);break;
            case AUTO_DEPOSIT:if(r.instance==null||r.revision<=0||r.containerRevision<0)throw new IOException("自动投入请求版本无效");uuid(o,r.instance);o.writeLong(r.revision);o.writeLong(r.containerRevision);break;
            case BUILD:uuid(o,r.instance);o.writeLong(r.revision);o.writeBoolean(r.buildEnabled);break;
            case CONSTRUCTION_CONFIG:uuid(o,r.instance);o.writeLong(r.revision);config(o,r.construction);break;
            case FORCE_CANCEL:uuid(o,r.instance);o.writeLong(r.revision);break;
            case CREATE:identity(o,r.content);o.writeByte(r.type.ordinal());o.writeLong(r.x);o.writeLong(r.y);o.writeLong(r.z);break;
            case BEGIN:uuid(o,r.instance);o.writeLong(r.revision);o.writeByte(r.operationKind.ordinal());break;
            case COMMIT:uuid(o,r.instance);uuid(o,r.operation);o.writeLong(r.revision);o.writeInt(r.ordered.size());for(Adjustment a:r.ordered)adjustment(o,a);break;
            case DISPLAY:uuid(o,r.instance);uuid(o,r.operation);o.writeLong(r.revision);o.writeByte(r.display.ordinal());o.writeInt(Float.floatToRawIntBits(r.opacity));break;
            case ABANDON:uuid(o,r.instance);uuid(o,r.operation);break;
            case SCAN:case ADMIN_CONFIRM:uuid(o,r.instance);o.writeLong(r.revision);break;
            case CANCEL:uuid(o,r.instance);optional(o,r.operation);o.writeLong(r.revision);break;
            case CANCEL_CREATE:uuid(o,r.operation);break;
            default:throw new IOException("未知实例动作");
        }
    });}
    public static Request decodeRequest(byte[] bytes)throws IOException {
        DataInputStream i=input(bytes);Action a=value(i,Action.values());UUID epoch=uuid(i),req=uuid(i),id=null,op=null;
        UUID artifact=null;long cursor=0;int filter=-1;
        boolean enabled=false;club.heiqi.qz_architect.core.construction.ConstructionConfig config=null;
        long rev=0,x=0,y=0,z=0;BlueprintIdentity content=null;InstanceFacts.Type type=null;
        InstanceDirectory.OperationKind operationKind=null;InstanceFacts.Display display=null;float opacity=0;List<Adjustment> ordered=new ArrayList<>();
        String materialKey="",keyCursor="",query="";long amount=0,containerRevision=0;int slot=0;
        switch(a){
            case HELLO:case DIRECTORY:break;
            case DETAIL:id=uuid(i);break;
            case PREVIEW_COMPLETIONS:id=uuid(i);artifact=optional(i);rev=i.readLong();x=i.readLong();y=i.readLong();z=i.readLong();cursor=i.readLong();if(x<0||y<0||z<0||rev<0)throw new IOException("局部完成请求无效");break;
            case CANCEL_PREVIEW_COMPLETIONS:op=uuid(i);break;
            case SCAN_RESULTS:id=uuid(i);artifact=optional(i);cursor=i.readLong();filter=i.readInt();break;
            case CANCEL_RESULTS:op=uuid(i);break;
            case MATERIALS:id=uuid(i);artifact=optional(i);keyCursor=text(i);query=text(i);break;
            case DEPOSIT:case WITHDRAW:id=uuid(i);rev=i.readLong();containerRevision=i.readLong();slot=i.readInt();materialKey=text(i);amount=i.readLong();break;
            case AUTO_DEPOSIT:id=uuid(i);rev=i.readLong();containerRevision=i.readLong();if(rev<=0||containerRevision<0)throw new IOException("自动投入请求版本无效");break;
            case BUILD:id=uuid(i);rev=i.readLong();enabled=i.readBoolean();break;
            case CONSTRUCTION_CONFIG:id=uuid(i);rev=i.readLong();config=config(i);break;
            case FORCE_CANCEL:id=uuid(i);rev=i.readLong();break;
            case CREATE:content=identity(i);type=value(i,InstanceFacts.Type.values());x=i.readLong();y=i.readLong();z=i.readLong();break;
            case BEGIN:id=uuid(i);rev=i.readLong();operationKind=value(i,InstanceDirectory.OperationKind.values());break;
            case COMMIT:id=uuid(i);op=uuid(i);rev=i.readLong();int count=count(i,MAX_INTENTS);for(int n=0;n<count;n++)ordered.add(adjustment(i));break;
            case DISPLAY:id=uuid(i);op=uuid(i);rev=i.readLong();display=value(i,InstanceFacts.Display.values());opacity=Float.intBitsToFloat(i.readInt());break;
            case ABANDON:id=uuid(i);op=uuid(i);break;
            case SCAN:case ADMIN_CONFIRM:id=uuid(i);rev=i.readLong();break;
            case CANCEL:id=uuid(i);op=optional(i);rev=i.readLong();break;
            case CANCEL_CREATE:op=uuid(i);break;
            default:throw new IOException("未知实例动作");
        }
        end(i);Request decoded=new Request(a,epoch,req,id,op,rev,x,y,z,content,type,operationKind,display,opacity,ordered,artifact,cursor,filter);decoded.materialKey=materialKey;decoded.keyCursor=keyCursor;decoded.query=query;decoded.amount=amount;decoded.containerRevision=containerRevision;decoded.slot=slot;decoded.buildEnabled=enabled;decoded.construction=config;return decoded;
    }
    public static byte[] encodeReply(Reply r)throws IOException{byte[] encoded=encode(o->{
        o.writeByte(r.kind.ordinal());uuid(o,r.epoch);optional(o,r.request);o.writeLong(r.version);optional(o,r.changed);optional(o,r.token);
        if(r.kind==Kind.DIRECTORY){uuid(o,r.snapshot);o.writeLong(r.sequence);o.writeInt(r.partIndex);o.writeInt(r.partCount);}
        o.writeInt(r.rows.size());for(Row row:r.rows){uuid(o,row.id);uuid(o,row.owner);o.writeInt(row.dimension);o.writeLong(row.revision);o.writeByte(row.type.ordinal());o.writeByte(row.phase.ordinal());}
        o.writeBoolean(r.detail!=null);if(r.detail!=null)detail(o,r.detail);
        o.writeByte(r.code==null?255:r.code.ordinal());text(o,r.message);
        if(r.kind==Kind.SCAN_RESULTS)scanPage(o,r.scanResults);
        if(r.kind==Kind.PREVIEW_COMPLETIONS)previewPage(o,r.previewCompletions);
        if(r.kind==Kind.MATERIALS)materials(o,r.materials);if(r.kind==Kind.MATERIAL_RESULT)materialResult(o,r.materialResult);
    });if((r.kind==Kind.SCAN_RESULTS||r.kind==Kind.MATERIALS||r.kind==Kind.MATERIAL_RESULT||r.kind==Kind.PREVIEW_COMPLETIONS)&&encoded.length>ScanResults.MAX_PACKET)throw new IOException("扫描结果包超限");return encoded;}
    public static Reply decodeReply(byte[] bytes)throws IOException{
        try{
            DataInputStream i=input(bytes);Kind k=value(i,Kind.values());UUID epoch=uuid(i),req=optional(i);long v=i.readLong();UUID changed=optional(i),token=optional(i);
            UUID snapshot=null;long sequence=0;int partIndex=0,partCount=0;
            if(k==Kind.DIRECTORY){snapshot=uuid(i);sequence=i.readLong();partIndex=i.readInt();partCount=i.readInt();}
            List<Row> rows=new ArrayList<>();int count=count(i,MAX_ROWS);for(int n=0;n<count;n++)rows.add(new Row(uuid(i),uuid(i),i.readInt(),i.readLong(),value(i,InstanceFacts.Type.values()),value(i,InstanceFacts.Phase.values())));
            Detail detail=i.readBoolean()?detail(i):null;int c=i.readUnsignedByte();InstanceDirectory.Code code=c==255?null:value(c,InstanceDirectory.Code.values());String msg=text(i);
            ScanResults.Page scan=k==Kind.SCAN_RESULTS?scanPage(i):null;
            PreviewCompletions.Page preview=k==Kind.PREVIEW_COMPLETIONS?previewPage(i):null;
            Materials.Page page=k==Kind.MATERIALS?materials(i):null;Materials.Result result=k==Kind.MATERIAL_RESULT?materialResult(i):null;
            if((scan!=null||page!=null||result!=null||preview!=null)&&bytes.length>ScanResults.MAX_PACKET)throw new IOException("扫描结果包超限");
            end(i);Reply decoded=new Reply(k,epoch,req,v,changed,token,rows,detail,code,msg,snapshot,sequence,partIndex,partCount,scan);decoded.materials=page;decoded.materialResult=result;decoded.previewCompletions=preview;return decoded;
        }catch(IllegalArgumentException e){throw new IOException("非法实例事实",e);}
    }
    private static void detail(DataOutputStream o,Detail d)throws IOException{
        InstanceFacts f=d.facts;uuid(o,f.id);uuid(o,f.owner);identity(o,f.content);o.writeInt(f.dimension);
        o.writeLong(f.sizeX);o.writeLong(f.sizeY);o.writeLong(f.sizeZ);o.writeLong(f.revision);
        o.writeByte(f.type.ordinal());o.writeByte(f.phase.ordinal());o.writeByte(f.scan.ordinal());
        for(SpatialTransform.Axis a:SpatialTransform.Axis.values())o.writeLong(f.transform.anchor(a));for(int b:f.transform.basis())o.writeByte(b);
        o.writeByte(f.display.ordinal());o.writeInt(Float.floatToRawIntBits(f.opacity));text(o,f.contentProblem);
        config(o,f.construction);o.writeBoolean(f.buildOn);o.writeBoolean(f.buildStopping);o.writeBoolean(f.containerLocked);optional(o,f.round);o.writeLong(f.resultRevision);o.writeLong(f.discoveredRows);o.writeLong(f.completedRows);text(o,f.buildProblem);
        o.writeBoolean(d.hasItems);o.writeBoolean(d.operation!=null);if(d.operation!=null){Occupation p=d.operation;uuid(o,p.id);uuid(o,p.player);uuid(o,p.connection);o.writeLong(p.revision);o.writeByte(p.kind.ordinal());}
    }
    private static Detail detail(DataInputStream i)throws IOException{
        UUID id=uuid(i),owner=uuid(i);BlueprintIdentity content=identity(i);int dim=i.readInt();long sx=i.readLong(),sy=i.readLong(),sz=i.readLong(),rev=i.readLong();
        InstanceFacts.Type type=value(i,InstanceFacts.Type.values());InstanceFacts.Phase phase=value(i,InstanceFacts.Phase.values());InstanceFacts.Scan scan=value(i,InstanceFacts.Scan.values());
        long x=i.readLong(),y=i.readLong(),z=i.readLong();int[] basis={i.readByte(),i.readByte(),i.readByte()};
        SpatialTransform transform=SpatialTransform.restore(sx,sy,sz,x,y,z,basis);InstanceFacts.Display display=value(i,InstanceFacts.Display.values());float alpha=Float.intBitsToFloat(i.readInt());String problem=text(i);
        club.heiqi.qz_architect.core.construction.ConstructionConfig config=config(i);boolean enabled=i.readBoolean(),stopping=i.readBoolean(),locked=i.readBoolean();UUID round=optional(i);long resultRevision=i.readLong(),rows=i.readLong(),completed=i.readLong();String buildProblem=text(i);
        InstanceFacts f=new InstanceFacts(id,owner,content,dim,sx,sy,sz,rev,type,phase,scan,transform,display,alpha,problem,config,enabled,stopping,locked,round,resultRevision,rows,completed,buildProblem);
        boolean hasItems=i.readBoolean();Occupation p=i.readBoolean()?new Occupation(uuid(i),uuid(i),uuid(i),i.readLong(),value(i,InstanceDirectory.OperationKind.values())):null;return new Detail(f,p,hasItems);
    }
    private static void config(DataOutputStream out,club.heiqi.qz_architect.core.construction.ConstructionConfig config)throws IOException{out.writeByte(config.axis.ordinal());out.writeBoolean(config.reverse);out.writeBoolean(config.chunkSlices);out.writeBoolean(config.force);out.writeBoolean(config.retainConnections);}
    private static club.heiqi.qz_architect.core.construction.ConstructionConfig config(DataInputStream in)throws IOException{return new club.heiqi.qz_architect.core.construction.ConstructionConfig(value(in,SpatialTransform.Axis.values()),in.readBoolean(),in.readBoolean(),in.readBoolean(),in.readBoolean());}
    private static void adjustment(DataOutputStream o,Adjustment a)throws IOException{
        o.writeByte(a.kind.ordinal());switch(a.kind){
            case TRANSLATE:o.writeByte(a.frame.ordinal());o.writeLong(a.x);o.writeLong(a.y);o.writeLong(a.z);break;
            case MOVE_ANCHOR:o.writeLong(a.x);o.writeLong(a.y);o.writeLong(a.z);break;
            case ROTATE:o.writeByte(a.frame.ordinal());o.writeByte(a.axis.ordinal());o.writeInt(a.turns);break;
            case MIRROR:o.writeByte(a.frame.ordinal());o.writeByte(a.axis.ordinal());break;
            default:throw new IOException("未知调整");
        }
    }
    private static Adjustment adjustment(DataInputStream i)throws IOException{
        Adjustment.Kind k=value(i,Adjustment.Kind.values());switch(k){
            case TRANSLATE:SpatialTransform.Frame f=value(i,SpatialTransform.Frame.values());return Adjustment.translate(i.readLong(),i.readLong(),i.readLong(),f);
            case MOVE_ANCHOR:return Adjustment.move(i.readLong(),i.readLong(),i.readLong());
            case ROTATE:SpatialTransform.Frame r=value(i,SpatialTransform.Frame.values());return Adjustment.rotate(value(i,SpatialTransform.Axis.values()),i.readInt(),r);
            case MIRROR:SpatialTransform.Frame m=value(i,SpatialTransform.Frame.values());return Adjustment.mirror(value(i,SpatialTransform.Axis.values()),m);
            default:throw new IOException("未知调整");
        }
    }
    private static void identity(DataOutputStream o,BlueprintIdentity b)throws IOException{uuid(o,b.id);o.write(b.hash());}
    private static BlueprintIdentity identity(DataInputStream i)throws IOException{UUID id=uuid(i);byte[] hash=new byte[32];i.readFully(hash);return new BlueprintIdentity(id,hash);}
    private static void uuid(DataOutputStream o,UUID u)throws IOException{o.writeLong(u.getMostSignificantBits());o.writeLong(u.getLeastSignificantBits());}
    private static UUID uuid(DataInputStream i)throws IOException{return new UUID(i.readLong(),i.readLong());}
    private static void optional(DataOutputStream o,UUID u)throws IOException{o.writeBoolean(u!=null);if(u!=null)uuid(o,u);}
    private static UUID optional(DataInputStream i)throws IOException{return i.readBoolean()?uuid(i):null;}
    private static void materials(DataOutputStream out,Materials.Page page)throws IOException{
        uuid(out,page.instance);optional(out,page.artifact);out.writeLong(page.containerRevision);out.writeLong(page.factsRevision);out.writeByte(page.availability.ordinal());out.writeBoolean(page.needKnown);out.writeBoolean(page.more);out.writeBoolean(page.hasItems);out.writeBoolean(page.locked);
        boundedText(out,page.nextCursor,64);boundedText(out,page.message,512);boundedText(out,page.persistenceProblem,512);out.writeInt(page.rows.size());
        for(Materials.Row row:page.rows){boundedText(out,row.key,64);boundedText(out,row.identity,256);out.writeInt(row.damage);out.writeBoolean(row.hasTag);out.writeLong(row.need);out.writeLong(row.stored);}
        out.writeInt(page.sources.size());for(Materials.Source source:page.sources){out.writeInt(source.slot);boundedText(out,source.key,64);boundedText(out,source.identity,256);out.writeInt(source.damage);out.writeBoolean(source.hasTag);boundedText(out,source.name,128);out.writeInt(source.available);}
    }
    private static Materials.Page materials(DataInputStream in)throws IOException{
        UUID instance=uuid(in),artifact=optional(in);long revision=in.readLong(),facts=in.readLong();ScanResults.Availability availability=value(in,ScanResults.Availability.values());boolean known=in.readBoolean(),more=in.readBoolean(),hasItems=in.readBoolean(),locked=in.readBoolean();String cursor=boundedText(in,64),message=boundedText(in,512),problem=boundedText(in,512);
        int size=count(in,Materials.MAX_ROWS);List<Materials.Row> rows=new ArrayList<>();for(int i=0;i<size;i++)rows.add(new Materials.Row(boundedText(in,64),boundedText(in,256),in.readInt(),in.readBoolean(),in.readLong(),in.readLong()));
        size=count(in,Materials.MAX_SOURCES);List<Materials.Source> sources=new ArrayList<>();for(int i=0;i<size;i++)sources.add(new Materials.Source(in.readInt(),boundedText(in,64),boundedText(in,256),in.readInt(),in.readBoolean(),boundedText(in,128),in.readInt()));
        return new Materials.Page(instance,artifact,revision,facts,availability,known,more,hasItems,locked,cursor,message,problem,rows,sources);
    }
    private static void materialResult(DataOutputStream out,Materials.Result result)throws IOException{uuid(out,result.instance);out.writeByte(result.code.ordinal());out.writeLong(result.actualMoved);out.writeLong(result.requested);out.writeLong(result.containerRevision);boundedText(out,result.message,512);}
    private static Materials.Result materialResult(DataInputStream in)throws IOException{return new Materials.Result(uuid(in),value(in,Materials.Code.values()),in.readLong(),in.readLong(),in.readLong(),boundedText(in,512));}
    private static void previewPage(DataOutputStream out,PreviewCompletions.Page page)throws IOException{
        uuid(out,page.instance);optional(out,page.round);out.writeLong(page.revision);out.writeLong(page.x);out.writeLong(page.y);out.writeLong(page.z);out.writeLong(page.nextCursor);out.writeByte(page.availability.ordinal());boundedText(out,page.message,ScanResults.MAX_REASON);out.writeInt(page.rows.size());
        for(PreviewCompletions.Row row:page.rows){out.writeLong(row.x);out.writeLong(row.y);out.writeLong(row.z);out.writeBoolean(row.body);out.writeLong(row.entity);}
    }
    private static PreviewCompletions.Page previewPage(DataInputStream in)throws IOException{
        UUID instance=uuid(in),round=optional(in);long revision=in.readLong(),x=in.readLong(),y=in.readLong(),z=in.readLong(),cursor=in.readLong();ScanResults.Availability availability=value(in,ScanResults.Availability.values());String message=boundedText(in,ScanResults.MAX_REASON);int count=count(in,PreviewCompletions.MAX_ROWS);List<PreviewCompletions.Row> rows=new ArrayList<>();
        for(int n=0;n<count;n++)rows.add(new PreviewCompletions.Row(in.readLong(),in.readLong(),in.readLong(),in.readBoolean(),in.readLong()));return new PreviewCompletions.Page(instance,round,revision,x,y,z,cursor,availability,rows,message);
    }
    private static void scanPage(DataOutputStream out,ScanResults.Page page)throws IOException{
        uuid(out,page.instance);optional(out,page.artifact);out.writeByte(page.availability.ordinal());out.writeLong(page.cursor);out.writeLong(page.nextCursor);out.writeLong(page.totalRows);out.writeBoolean(page.more);
        for(long count:page.counts)out.writeLong(count);boundedText(out,page.message,ScanResults.MAX_REASON);out.writeInt(page.rows.size());
        for(ScanResults.Row row:page.rows){out.writeLong(row.index);out.writeLong(row.x);out.writeLong(row.y);out.writeLong(row.z);boundedText(out,row.part,ScanResults.MAX_PART);out.writeByte(row.status.ordinal());boundedText(out,row.reason,ScanResults.MAX_REASON);
            out.writeBoolean(row.material!=null);if(row.material!=null){boundedText(out,row.material.identity,ScanResults.MAX_IDENTITY);out.writeInt(row.material.damage);out.writeLong(row.material.count);}}
    }
    private static ScanResults.Page scanPage(DataInputStream in)throws IOException{
        UUID id=uuid(in),artifact=optional(in);ScanResults.Availability availability=value(in,ScanResults.Availability.values());long cursor=in.readLong(),next=in.readLong(),total=in.readLong();boolean more=in.readBoolean();
        long[] counts=new long[4];for(int i=0;i<counts.length;i++)counts[i]=in.readLong();String message=boundedText(in,ScanResults.MAX_REASON);int size=count(in,ScanResults.MAX_ROWS);List<ScanResults.Row> rows=new ArrayList<>(size);
        for(int i=0;i<size;i++){long index=in.readLong(),x=in.readLong(),y=in.readLong(),z=in.readLong();String part=boundedText(in,ScanResults.MAX_PART);club.heiqi.qz_architect.core.construction.ScanJob.Status status=value(in,club.heiqi.qz_architect.core.construction.ScanJob.Status.values());String reason=boundedText(in,ScanResults.MAX_REASON);
            club.heiqi.qz_architect.core.construction.ScanJob.Material material=null;if(in.readBoolean())material=new club.heiqi.qz_architect.core.construction.ScanJob.Material(boundedText(in,ScanResults.MAX_IDENTITY),in.readInt(),in.readLong());
            rows.add(new ScanResults.Row(index,x,y,z,part,status,reason,material));}
        return new ScanResults.Page(id,artifact,availability,cursor,next,total,more,counts,rows,message);
    }
    private static void boundedText(DataOutputStream out,String value,int maximum)throws IOException{
        byte[] bytes=value.getBytes(StandardCharsets.UTF_8);if(bytes.length>maximum)throw new IOException("扫描结果文本超限");out.writeInt(bytes.length);out.write(bytes);
    }
    private static String boundedText(DataInputStream in,int maximum)throws IOException{
        int size=in.readInt();if(size<0||size>maximum||size>in.available())throw new IOException("扫描结果文本超限");byte[] bytes=new byte[size];in.readFully(bytes);return new String(bytes,StandardCharsets.UTF_8);
    }
    private static void text(DataOutputStream o,String text)throws IOException{if(text==null){o.writeInt(-1);return;}byte[] bytes=text.getBytes(StandardCharsets.UTF_8);if(bytes.length>MAX_TEXT)throw new IOException("实例文本过长");o.writeInt(bytes.length);o.write(bytes);}
    private static String text(DataInputStream i)throws IOException{int n=i.readInt();if(n==-1)return null;if(n<0||n>MAX_TEXT||n>i.available())throw new IOException("非法文本长度");byte[] b=new byte[n];i.readFully(b);return new String(b,StandardCharsets.UTF_8);}
    private static int count(DataInputStream i,int max)throws IOException{int n=i.readInt();if(n<0||n>max)throw new IOException("非法记录数量");return n;}
    private static <T>T value(DataInputStream i,T[] values)throws IOException{return value(i.readUnsignedByte(),values);}
    private static <T>T value(int n,T[] values)throws IOException{if(n<0||n>=values.length)throw new IOException("未知枚举值");return values[n];}
    private static DataInputStream input(byte[] b)throws IOException{if(b==null||b.length>MAX_PACKET)throw new IOException("非法包长度");return new DataInputStream(new ByteArrayInputStream(b));}
    private static void end(DataInputStream i)throws IOException{if(i.available()!=0)throw new IOException("实例包有尾随资料");}
    private InstanceWireCodec(){}
}
