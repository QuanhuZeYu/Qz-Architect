package club.heiqi.qz_architect.platform.forge.network;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import io.netty.buffer.ByteBuf;
import cpw.mods.fml.common.network.simpleimpl.IMessage;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.transfer.TransferReceiver;

/** 固定有界内容包；实际C17CustomPayload要求小于32767，业务包最多24KiB，片最多20KiB。
 * 1.7.10 FML下不依赖大包分帧；身份始终UUID+本体SHA，长度是原始本体而非PNG。
 */
public class ContentMessage implements IMessage {
    public static final int MAX_SEGMENT=20*1024,MAX_PACKET=24*1024,DEFAULT_SEGMENT=16*1024;
    public enum Kind { HELLO, WELCOME, UPLOAD, DOWNLOAD, ANNOUNCE, REQUEST, SEGMENT, FAILURE, STATE, RELEASE, RETRY, CLEAN }
    public Kind kind;
    public UUID epoch,token,request;
    public BlueprintIdentity identity;
    public long bodyLength,offset;
    public int length;
    public boolean retryable;
    public TransferReceiver.State state=TransferReceiver.State.WAITING;
    public String reason="";
    public byte[] bytes=new byte[0],sha=new byte[32];
    public ContentMessage(){}
    public ContentMessage(Kind kind,UUID epoch,UUID token,BlueprintIdentity identity){this.kind=kind;this.epoch=epoch;this.token=token;this.identity=identity;}
    @Override public void toBytes(ByteBuf b){
        check();int start=b.writerIndex();b.writeByte(kind.ordinal());uuid(b,epoch);uuid(b,token);uuid(b,request);
        b.writeBoolean(identity!=null);if(identity!=null){uuid(b,identity.id);b.writeBytes(identity.hash());}
        b.writeLong(bodyLength);b.writeLong(offset);b.writeInt(length);b.writeBoolean(retryable);b.writeByte(state.ordinal());
        byte[] text=reason.getBytes(StandardCharsets.UTF_8);b.writeShort(text.length);b.writeBytes(text);b.writeInt(bytes.length);b.writeBytes(bytes);b.writeBytes(sha);
        if(b.writerIndex()-start>MAX_PACKET)throw new IllegalArgumentException("内容包超限");
    }
    @Override public void fromBytes(ByteBuf b){
        if(b.readableBytes()>MAX_PACKET)throw new IllegalArgumentException("内容包超限");
        int ordinal=b.readUnsignedByte();if(ordinal>=Kind.values().length)throw new IllegalArgumentException("未知内容操作");kind=Kind.values()[ordinal];
        epoch=uuid(b);token=uuid(b);request=uuid(b);
        if(b.readBoolean()){UUID id=uuid(b);byte[] hash=new byte[32];b.readBytes(hash);identity=new BlueprintIdentity(id,hash);}else identity=null;
        bodyLength=b.readLong();offset=b.readLong();length=b.readInt();retryable=b.readBoolean();int s=b.readUnsignedByte();
        if(s>=TransferReceiver.State.values().length)throw new IllegalArgumentException("未知传输状态");state=TransferReceiver.State.values()[s];
        int n=b.readUnsignedShort();if(n>2048||n>b.readableBytes())throw new IllegalArgumentException("内容原因文本超限");byte[] text=new byte[n];b.readBytes(text);reason=new String(text,StandardCharsets.UTF_8);
        n=b.readInt();if(n<0||n>MAX_SEGMENT||n>b.readableBytes()-32)throw new IllegalArgumentException("内容片超限");bytes=new byte[n];b.readBytes(bytes);sha=new byte[32];b.readBytes(sha);
        if(b.isReadable())throw new IllegalArgumentException("内容包尾随字节");check();
    }
    private void check(){
        if(kind==null||epoch==null||token==null||state==null||reason==null||reason.getBytes(StandardCharsets.UTF_8).length>2048
            ||sha.length!=32||bytes.length>MAX_SEGMENT||offset<0||length<0||length>MAX_SEGMENT||bodyLength<0)throw new IllegalArgumentException("内容包字段无效");
        if(kind!=Kind.HELLO&&kind!=Kind.WELCOME&&identity==null)throw new IllegalArgumentException("内容身份缺失");
        if((kind==Kind.UPLOAD||kind==Kind.ANNOUNCE)&&bodyLength<=0)throw new IllegalArgumentException("本体长度无效");
        if((kind==Kind.REQUEST||kind==Kind.SEGMENT||kind==Kind.FAILURE)&&request==null)throw new IllegalArgumentException("片请求身份缺失");
        if(kind==Kind.REQUEST&&length<=0)throw new IllegalArgumentException("请求片为空");
        if(kind==Kind.SEGMENT&&(bytes.length==0||bytes.length!=length))throw new IllegalArgumentException("片段长度不符");
    }
    private static void uuid(ByteBuf b,UUID id){b.writeBoolean(id!=null);if(id!=null){b.writeLong(id.getMostSignificantBits());b.writeLong(id.getLeastSignificantBits());}}
    private static UUID uuid(ByteBuf b){return b.readBoolean()?new UUID(b.readLong(),b.readLong()):null;}
}
