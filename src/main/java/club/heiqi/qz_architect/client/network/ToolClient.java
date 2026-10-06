package club.heiqi.qz_architect.client.network;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import club.heiqi.qz_architect.platform.forge.network.ToolMessage;
import club.heiqi.qz_architect.platform.forge.network.ToolNetwork;

/** 正式面板只发业务请求。一次响应回调有界，断线清除；全局观察者不覆盖父点击回调。 */
public final class ToolClient {
    private final ToolNetwork network;
    private static final org.apache.logging.log4j.Logger LOG=org.apache.logging.log4j.LogManager.getLogger("QzArchitect");
    private static final class Pending {
        final Consumer<ToolMessage> callback;final ToolMessage.Kind kind;final UUID epoch;final long started=System.nanoTime();
        Pending(ToolMessage message,Consumer<ToolMessage> callback){this.callback=callback;kind=message.kind;epoch=message.epoch;}
        long elapsedMs(){return java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-started);}
    }
    private final Map<UUID,Pending> pending=new LinkedHashMap<>();
    private final Set<Consumer<ToolMessage>> listeners=new LinkedHashSet<>();
    private UUID nonce,epoch;
    private long helloStarted;
    private boolean helloSent,administrator,creative;
    public ToolClient(ToolNetwork network,Consumer<Runnable> networkPost){
        this.network=network;network.clientReceiver(message->{UUID submitted=nonce;networkPost.accept(()->{if(submitted!=null&&submitted.equals(nonce))receive(message);else LOG.info("tool.reply_discard connection request={} kind={} epoch={}",message.request,message.kind,message.epoch);});});
    }
    public void connected(){disconnected();nonce=UUID.randomUUID();}
    public void disconnected(){nonce=null;epoch=null;helloSent=false;administrator=false;creative=false;for(Map.Entry<UUID,Pending> entry:pending.entrySet())LOG.info("tool.pending_clear request={} kind={} epoch={} elapsedMs={}",entry.getKey(),entry.getValue().kind,entry.getValue().epoch,entry.getValue().elapsedMs());pending.clear();}
    public void pump(){if(nonce!=null&&epoch==null&&!helloSent){helloSent=true;helloStarted=System.nanoTime();LOG.info("tool.handshake_submit request={}",nonce);network.sendRequest(new ToolMessage(ToolMessage.Kind.HELLO,nonce,nonce));}}
    public boolean ready(){return epoch!=null;}
    public boolean administrator(){return administrator;}
    public boolean creative(){return creative;}
    public void addListener(Consumer<ToolMessage> listener){if(!listeners.contains(listener)&&listeners.size()>=16)throw new IllegalStateException("工具观察者超过16项");listeners.add(listener);}
    public void removeListener(Consumer<ToolMessage> listener){listeners.remove(listener);}
    public UUID capture(long x1,long y1,long z1,long x2,long y2,long z2,String name,Consumer<ToolMessage> callback){
        ToolMessage message=request(ToolMessage.Kind.CAPTURE);message.x1=x1;message.y1=y1;message.z1=z1;message.x2=x2;message.y2=y2;message.z2=z2;message.name=name;return send(message,callback);
    }
    public UUID library(UUID cursor,String query,Consumer<ToolMessage> callback){ToolMessage message=request(ToolMessage.Kind.LIBRARY);message.cursor=cursor;message.name=query;return send(message,callback);}
    public UUID rename(club.heiqi.qz_architect.core.library.BlueprintIdentity identity,String name,Consumer<ToolMessage> callback){ToolMessage.validateRenameName(name);ToolMessage message=request(ToolMessage.Kind.LIBRARY_RENAME);message.identity=java.util.Objects.requireNonNull(identity);message.name=name;return send(message,callback);}
    public UUID delete(club.heiqi.qz_architect.core.library.BlueprintIdentity identity,String confirmedName,Consumer<ToolMessage> callback){ToolMessage.validateRenameName(confirmedName);ToolMessage message=request(ToolMessage.Kind.LIBRARY_DELETE);message.identity=java.util.Objects.requireNonNull(identity);message.name=confirmedName;return send(message,callback);}
    public UUID libraryStatus(club.heiqi.qz_architect.core.library.BlueprintIdentity identity,Consumer<ToolMessage> callback){ToolMessage message=request(ToolMessage.Kind.LIBRARY_STATUS);message.identity=java.util.Objects.requireNonNull(identity);return send(message,callback);}
    public UUID progress(boolean mine,UUID cursor,Consumer<ToolMessage> callback){ToolMessage message=request(ToolMessage.Kind.PROGRESS);message.mine=mine;message.cursor=cursor;return send(message,callback);}
    public UUID pick(double[] eye,double[] look,double reach,double blockDistance,Consumer<ToolMessage> callback){
        ToolMessage message=request(ToolMessage.Kind.PICK);message.eye=eye.clone();message.look=look.clone();message.reach=reach;message.blockDistance=blockDistance;return send(message,callback);
    }
    /** 面板关闭仅解除回调，不取消服务端已接管动作。 */
    public void detach(UUID request){Pending removed=pending.remove(request);if(removed!=null)LOG.info("tool.detach request={} kind={} epoch={} elapsedMs={}",request,removed.kind,removed.epoch,removed.elapsedMs());}
    public UUID authority(Consumer<ToolMessage> callback){return send(request(ToolMessage.Kind.AUTHORITY),callback);}
    private ToolMessage request(ToolMessage.Kind kind){if(epoch==null)throw new IllegalStateException("工具正在等待服务端握手");return new ToolMessage(kind,epoch,UUID.randomUUID());}
    private UUID send(ToolMessage message,Consumer<ToolMessage> callback){
        if(pending.size()>=128)throw new IllegalStateException("工具查询已达128项，请刷新或重新连接");
        Pending waiting=new Pending(message,callback);pending.put(message.request,waiting);LOG.info("tool.submit request={} kind={} epoch={} cursor={} mine={}",message.request,message.kind,message.epoch,message.cursor,message.mine);try{network.sendRequest(message);}catch(RuntimeException e){pending.remove(message.request);LOG.error("tool.send_failed request="+message.request+" kind="+message.kind+" epoch="+message.epoch+" elapsedMs="+waiting.elapsedMs(),e);throw e;}return message.request;
    }
    private void receive(ToolMessage message){
        if(message.kind==ToolMessage.Kind.WELCOME){if(epoch!=null||!message.request.equals(nonce)){LOG.info("tool.handshake_discard request={} epoch={}",message.request,message.epoch);return;}LOG.info("tool.handshake_reply request={} epoch={} elapsedMs={}",message.request,message.epoch,java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-helloStarted));epoch=message.epoch;administrator=message.administrator;creative=message.creative;}
        else{if(epoch==null||!epoch.equals(message.epoch)){LOG.info("tool.reply_discard epoch request={} kind={} epoch={}",message.request,message.kind,message.epoch);return;}Pending waiting=pending.remove(message.request);if(waiting==null){LOG.info("tool.reply_discard detached_or_unknown request={} kind={} epoch={}",message.request,message.kind,message.epoch);return;}LOG.info("tool.reply request={} kind={} submittedKind={} epoch={} elapsedMs={} failed={} capture={}",message.request,message.kind,waiting.kind,message.epoch,waiting.elapsedMs(),!message.error.isEmpty(),message.capture);if(message.kind==ToolMessage.Kind.AUTHORITY_REPLY){administrator=message.administrator;creative=message.creative;}waiting.callback.accept(message);}
        for(Consumer<ToolMessage> listener:new ArrayList<>(listeners))if(listeners.contains(listener))listener.accept(message);
    }
}
