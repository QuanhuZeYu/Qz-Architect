package club.heiqi.qz_architect.platform.forge.network;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import io.netty.buffer.ByteBuf;
import cpw.mods.fml.common.network.simpleimpl.IMessage;
import club.heiqi.qz_architect.core.capture.CaptureJob;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;

/** 正式工具只请求捕获、目录及活动作业；请求无owner、dimension或creative字段。 */
public class ToolMessage implements IMessage {
    public static final int MAX_PACKET=24*1024,MAX_ROWS=4,MAX_NAME=4096;
    public enum Kind { HELLO, WELCOME, CAPTURE, CAPTURED, LIBRARY, LIBRARY_PAGE, PROGRESS, PROGRESS_PAGE, PICK, PICKED, AUTHORITY, AUTHORITY_REPLY, FAILURE, LIBRARY_RENAME, RENAMED, LIBRARY_DELETE, DELETED, LIBRARY_STATUS, STATUS_REPLY }
    public Kind kind;
    public BlueprintIdentity identity,currentIdentity;
    public boolean present;
    public UUID epoch,request,capture,cursor,picked;
    public boolean mine,more,administrator,creative;
    public double[] eye=new double[3],look=new double[3];public double reach,blockDistance;
    public long x1,y1,z1,x2,y2,z2;
    public String name="",error="";
    public List<LibraryRow> library=Collections.emptyList();
    public List<ProgressRow> progress=Collections.emptyList();
    public ToolMessage(){}
    public ToolMessage(Kind kind,UUID epoch,UUID request){this.kind=kind;this.epoch=epoch;this.request=request;}
    public static final class LibraryRow {
        public final BlueprintIdentity identity;public final UUID owner;public final String name;
        public final long sizeX,sizeY,sizeZ,bodyLength;
        public LibraryRow(BlueprintIdentity identity,UUID owner,String name,long sizeX,long sizeY,long sizeZ,long bodyLength){
            this.identity=identity;this.owner=owner;this.name=name;this.sizeX=sizeX;this.sizeY=sizeY;this.sizeZ=sizeZ;this.bodyLength=bodyLength;
            if(identity==null||owner==null||sizeX<=0||sizeY<=0||sizeZ<=0||bodyLength<=0)throw new IllegalArgumentException("目录摘要无效");
        }
    }
    public static final class ProgressRow {
        public final UUID id,owner;public final String name,world,status;public final CaptureJob.State state;
        public final long sizeX,sizeY,sizeZ;
        public ProgressRow(UUID id,UUID owner,String name,String world,CaptureJob.State state,String status,long sizeX,long sizeY,long sizeZ){
            this.id=id;this.owner=owner;this.name=name;this.world=world;this.state=state;this.status=status;this.sizeX=sizeX;this.sizeY=sizeY;this.sizeZ=sizeZ;
            if(id==null||owner==null||state==null||sizeX<=0||sizeY<=0||sizeZ<=0)throw new IllegalArgumentException("活动捕获摘要无效");
        }
    }
    @Override public void toBytes(ByteBuf b){
        check();int start=b.writerIndex();b.writeByte(kind.ordinal());uuid(b,epoch);uuid(b,request);uuid(b,capture);uuid(b,cursor);uuid(b,picked);b.writeBoolean(mine);b.writeBoolean(more);b.writeBoolean(administrator);b.writeBoolean(creative);
        for(double v:eye)b.writeDouble(v);for(double v:look)b.writeDouble(v);b.writeDouble(reach);b.writeDouble(blockDistance);
        b.writeLong(x1);b.writeLong(y1);b.writeLong(z1);b.writeLong(x2);b.writeLong(y2);b.writeLong(z2);text(b,name,MAX_NAME);text(b,error,1024);
        b.writeByte(library.size());for(LibraryRow row:library){uuid(b,row.identity.id);b.writeBytes(row.identity.hash());uuid(b,row.owner);text(b,row.name,MAX_NAME);b.writeLong(row.sizeX);b.writeLong(row.sizeY);b.writeLong(row.sizeZ);b.writeLong(row.bodyLength);}
        b.writeByte(progress.size());for(ProgressRow row:progress){uuid(b,row.id);uuid(b,row.owner);text(b,row.name,MAX_NAME);text(b,row.world,256);b.writeByte(row.state.ordinal());text(b,row.status,1024);b.writeLong(row.sizeX);b.writeLong(row.sizeY);b.writeLong(row.sizeZ);}
        if(kind==Kind.LIBRARY_RENAME||kind==Kind.RENAMED||kind==Kind.LIBRARY_DELETE||kind==Kind.DELETED||kind==Kind.LIBRARY_STATUS||kind==Kind.STATUS_REPLY){uuid(b,identity.id);b.writeBytes(identity.hash());}
        if(kind==Kind.STATUS_REPLY){b.writeBoolean(present);if(present){uuid(b,currentIdentity.id);b.writeBytes(currentIdentity.hash());}}
        if(b.writerIndex()-start>MAX_PACKET)throw new IllegalArgumentException("工具消息超限");
    }
    @Override public void fromBytes(ByteBuf b){
        if(b.readableBytes()>MAX_PACKET)throw new IllegalArgumentException("工具消息超限");int k=b.readUnsignedByte();if(k>=Kind.values().length)throw new IllegalArgumentException("未知工具操作");kind=Kind.values()[k];
        epoch=uuid(b);request=uuid(b);capture=uuid(b);cursor=uuid(b);picked=uuid(b);mine=b.readBoolean();more=b.readBoolean();administrator=b.readBoolean();creative=b.readBoolean();
        eye=new double[3];look=new double[3];for(int i=0;i<3;i++)eye[i]=b.readDouble();for(int i=0;i<3;i++)look[i]=b.readDouble();reach=b.readDouble();blockDistance=b.readDouble();
        x1=b.readLong();y1=b.readLong();z1=b.readLong();x2=b.readLong();y2=b.readLong();z2=b.readLong();name=text(b,MAX_NAME);error=text(b,1024);
        int count=b.readUnsignedByte();if(count>MAX_ROWS)throw new IllegalArgumentException("目录页超限");List<LibraryRow> cards=new ArrayList<>(count);
        for(int n=0;n<count;n++){UUID id=uuid(b);byte[] hash=new byte[32];b.readBytes(hash);cards.add(new LibraryRow(new BlueprintIdentity(id,hash),uuid(b),text(b,MAX_NAME),b.readLong(),b.readLong(),b.readLong(),b.readLong()));}library=Collections.unmodifiableList(cards);
        count=b.readUnsignedByte();if(count>MAX_ROWS)throw new IllegalArgumentException("进度页超限");List<ProgressRow> jobs=new ArrayList<>(count);
        for(int n=0;n<count;n++){UUID id=uuid(b),owner=uuid(b);String name=text(b,MAX_NAME),world=text(b,256);int s=b.readUnsignedByte();if(s>=CaptureJob.State.values().length)throw new IllegalArgumentException("未知捕获阶段");jobs.add(new ProgressRow(id,owner,name,world,CaptureJob.State.values()[s],text(b,1024),b.readLong(),b.readLong(),b.readLong()));}progress=Collections.unmodifiableList(jobs);
        if(kind==Kind.LIBRARY_RENAME||kind==Kind.RENAMED||kind==Kind.LIBRARY_DELETE||kind==Kind.DELETED||kind==Kind.LIBRARY_STATUS||kind==Kind.STATUS_REPLY){UUID id=uuid(b);byte[] hash=new byte[32];b.readBytes(hash);identity=new BlueprintIdentity(id,hash);}
        if(kind==Kind.STATUS_REPLY){present=b.readBoolean();if(present){UUID id=uuid(b);byte[] hash=new byte[32];b.readBytes(hash);currentIdentity=new BlueprintIdentity(id,hash);}}
        if(b.isReadable())throw new IllegalArgumentException("工具消息尾随字段");check();
    }
    public static void validateRenameName(String name){if(name==null||name.trim().isEmpty())throw new IllegalArgumentException("蓝图名称不能为空或仅为空白");if(name.getBytes(StandardCharsets.UTF_8).length>MAX_NAME)throw new IllegalArgumentException("蓝图名称UTF-8超过"+MAX_NAME+"字节");}
    private void check(){
        if(kind==Kind.LIBRARY_RENAME||kind==Kind.RENAMED||kind==Kind.LIBRARY_DELETE||kind==Kind.DELETED||kind==Kind.LIBRARY_STATUS||kind==Kind.STATUS_REPLY){if(identity==null||identity.id==null)throw new IllegalArgumentException("蓝图库操作缺少正式蓝图身份");if(kind==Kind.LIBRARY_RENAME||kind==Kind.RENAMED||kind==Kind.LIBRARY_DELETE||kind==Kind.DELETED)validateRenameName(name);if(kind==Kind.STATUS_REPLY&&present&&(currentIdentity==null||!currentIdentity.id.equals(identity.id)))throw new IllegalArgumentException("状态回复身份无效");}
        if(eye.length!=3||look.length!=3||!Double.isFinite(reach)||!Double.isFinite(blockDistance)||reach<0||blockDistance<0)throw new IllegalArgumentException("点击射线无效");
        for(double value:eye)if(!Double.isFinite(value))throw new IllegalArgumentException("点击视点无效");
        for(double value:look)if(!Double.isFinite(value))throw new IllegalArgumentException("点击方向无效");
        if(kind==null||epoch==null||request==null||library.size()>MAX_ROWS||progress.size()>MAX_ROWS)throw new IllegalArgumentException("工具消息字段无效");}
    private static void uuid(ByteBuf b,UUID id){b.writeBoolean(id!=null);if(id!=null){b.writeLong(id.getMostSignificantBits());b.writeLong(id.getLeastSignificantBits());}}
    private static UUID uuid(ByteBuf b){return b.readBoolean()?new UUID(b.readLong(),b.readLong()):null;}
    private static void text(ByteBuf b,String value,int max){byte[] bytes=value.getBytes(StandardCharsets.UTF_8);if(bytes.length>max)throw new IllegalArgumentException("工具文本超限");b.writeShort(bytes.length);b.writeBytes(bytes);}
    private static String text(ByteBuf b,int max){int n=b.readUnsignedShort();if(n>max||n>b.readableBytes())throw new IllegalArgumentException("工具文本超限");byte[] bytes=new byte[n];b.readBytes(bytes);return new String(bytes,StandardCharsets.UTF_8);}
    public static String bounded(String value,int max){if(value==null)return "";StringBuilder out=new StringBuilder();int bytes=0;for(int i=0;i<value.length();){int point=value.codePointAt(i);String next=new String(Character.toChars(point));int n=next.getBytes(StandardCharsets.UTF_8).length;if(bytes+n>max)break;out.append(next);bytes+=n;i+=Character.charCount(point);}return out.toString();}
}
