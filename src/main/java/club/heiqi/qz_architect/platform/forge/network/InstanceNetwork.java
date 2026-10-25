package club.heiqi.qz_architect.platform.forge.network;

import java.io.IOException;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;
import io.netty.buffer.ByteBuf;
import cpw.mods.fml.common.network.NetworkRegistry;
import cpw.mods.fml.common.network.simpleimpl.IMessage;
import cpw.mods.fml.common.network.simpleimpl.IMessageHandler;
import cpw.mods.fml.common.network.simpleimpl.MessageContext;
import cpw.mods.fml.common.network.simpleimpl.SimpleNetworkWrapper;
import cpw.mods.fml.relauncher.Side;
import net.minecraft.entity.player.EntityPlayerMP;
import club.heiqi.qz_architect.core.instance.InstanceDirectory;
import club.heiqi.qz_architect.core.instance.ScanResults;
import club.heiqi.qz_architect.core.instance.Materials;
import java.util.concurrent.atomic.AtomicBoolean;
import club.heiqi.qz_architect.core.instance.InstanceWireCodec;
import club.heiqi.qz_architect.core.instance.InstanceWireCodec.Action;
import club.heiqi.qz_architect.core.instance.InstanceWireCodec.Detail;
import club.heiqi.qz_architect.core.instance.InstanceWireCodec.Kind;
import club.heiqi.qz_architect.core.instance.InstanceWireCodec.Reply;
import club.heiqi.qz_architect.core.instance.InstanceWireCodec.Request;
import club.heiqi.qz_architect.core.instance.InstanceWireCodec.Row;
import club.heiqi.qz_architect.platform.forge.instance.ForgeInstanceService;

/** Netty仅解码并交宿主。common接收器无客户端类型，ClientProxy注入真实客户端端点。 */
public final class InstanceNetwork {
    public interface ResultsHandler {void query(Request request,AtomicBoolean active,Consumer<ScanResults.Page> reply);}
    public interface PreviewHandler {void query(Request request,AtomicBoolean active,Consumer<club.heiqi.qz_architect.core.instance.PreviewCompletions.Page> reply);}
    private PreviewHandler previews;
    public void previewHandler(PreviewHandler handler){previews=Objects.requireNonNull(handler);}
    private ResultsHandler results;
    public void scanResultsHandler(ResultsHandler handler){results=Objects.requireNonNull(handler);}
    private final SimpleNetworkWrapper channel;
    private final Consumer<Runnable> mailbox;
    private final Supplier<ForgeInstanceService> current;
    private volatile Consumer<Reply> clientReceiver=reply -> {};
    // 只保存当前真实连接的握手，不保存请求或旧回复。
    private final Map<EntityPlayerMP,Binding> bindings=new IdentityHashMap<>();
    private static final class Binding {
        final ForgeInstanceService service;final UUID epoch;long sequence;UUID resultsRequest,autoRequest;AtomicBoolean resultsActive,autoActive;
        UUID previewRequest;AtomicBoolean previewActive;
        void cancelPreview(){if(previewActive!=null)previewActive.set(false);previewActive=null;previewRequest=null;}
        void cancelResults(){if(resultsActive!=null)resultsActive.set(false);resultsActive=null;resultsRequest=null;}
        Binding(ForgeInstanceService service,UUID epoch){this.service=service;this.epoch=epoch;}
    }
    public InstanceNetwork(Consumer<Runnable> serverHostMailbox,Supplier<ForgeInstanceService> currentService){
        mailbox=Objects.requireNonNull(serverHostMailbox);current=Objects.requireNonNull(currentService);
        channel=NetworkRegistry.INSTANCE.newSimpleChannel("qz_instance");
        channel.registerMessage(new RequestHandler(this),ClientPacket.class,0,Side.SERVER);
        channel.registerMessage(new ReplyHandler(this),ServerPacket.class,1,Side.CLIENT);
    }
    public void clientReceiver(Consumer<Reply> receiver){clientReceiver=Objects.requireNonNull(receiver);}
    public void sendRequest(Request request){channel.sendToServer(new ClientPacket(request));}
    /** 宿主logout接入；旧player不得影响同UUID新连接。 */
    public void disconnected(EntityPlayerMP player){Binding binding=bindings.remove(player);if(binding!=null){binding.cancelResults();binding.cancelPreview();}}
    /** 宿主onChanged接入。目录全同步只含轻量事实，详情由观察端按需查询。 */
    public void changed(UUID id){
        ForgeInstanceService service=current.get();if(service==null||!service.ready())return;
        final List<Row> rows;final long version;
        try{rows=rows(service);version=service.version();}catch(RuntimeException e){logSend(e);return;}
        Iterator<Map.Entry<EntityPlayerMP,Binding>> iterator=bindings.entrySet().iterator();
        while(iterator.hasNext()){
            Map.Entry<EntityPlayerMP,Binding> e=iterator.next();
            if(e.getValue().service!=service||!open(e.getKey())){e.getValue().cancelResults();e.getValue().cancelPreview();iterator.remove();continue;}
            try{directory(e.getKey(),e.getValue(),null,version,id,rows);}catch(RuntimeException failure){logSend(failure);}
        }
    }
    /** 服务端停止时由宿主清理握手；已排队请求仍检查current及ready。 */
    public void serverStopped(){for(Binding binding:bindings.values()){binding.cancelResults();binding.cancelPreview();}bindings.clear();}
    private static boolean open(EntityPlayerMP player){return player.playerNetServerHandler!=null&&player.playerNetServerHandler.netManager.isChannelOpen();}
    private static List<Row> rows(ForgeInstanceService service){
        List<Row> rows=new ArrayList<>();for(InstanceDirectory.Entry entry:service.directory()){
            InstanceDirectory.Detail d=service.detail(entry.id);if(d!=null)rows.add(new Row(d.facts));
        }return rows;
    }
    private void receive(Request request,EntityPlayerMP player){
        // current是父装配的运行引用，不在Netty上访问世界/actor/目录。
        ForgeInstanceService submitted=current.get();
        mailbox.accept(()->handle(request,player,submitted));
    }
    private void handle(Request r,EntityPlayerMP player,ForgeInstanceService submitted){
        if(submitted==null||submitted!=current.get()||!open(player))return;
        if(!submitted.ready()){
            send(player,new Reply(Kind.ERROR,r.epoch,r.request,0,null,null,null,null,null,submitted.status()));return;
        }
        if(r.action==Action.HELLO){
            InstanceDirectory.Actor actor=submitted.actor(player);Binding binding=new Binding(submitted,actor.connection);Binding previous=bindings.put(player,binding);if(previous!=null){previous.cancelResults();previous.cancelPreview();}
            try{
                send(player,new Reply(Kind.WELCOME,binding.epoch,r.request,submitted.version(),null,null,null,null,null,null));
                directory(player,binding,null,submitted.version(),null,rows(submitted));
            }catch(RuntimeException e){logSend(e);error(player,binding,r.request,"实例目录发送失败，请显式查询目录");}return;
        }
        Binding binding=bindings.get(player);
        if(binding==null||binding.service!=submitted||!binding.epoch.equals(r.epoch))return;
        InstanceDirectory.Actor actor=submitted.actor(player);
        if(!actor.connection.equals(binding.epoch)){bindings.remove(player);return;}
        try{
            switch(r.action){
                case CANCEL_PREVIEW_COMPLETIONS:if(r.operation.equals(binding.previewRequest))binding.cancelPreview();return;
                case PREVIEW_COMPLETIONS:
                    // 一连接一个独立局部槽，不抢占面板的扫描/材料读取；取消、断线和握手全部退休。
                    if(binding.previewActive!=null)throw new IllegalStateException("局部完成读取正在进行");
                    if(previews==null)throw new IllegalStateException("局部完成读取尚未装配");
                    AtomicBoolean previewActive=new AtomicBoolean(true);binding.previewActive=previewActive;binding.previewRequest=r.request;
                    try{previews.query(r,previewActive,page->{
                        if(!live(player,binding)||binding.previewActive!=previewActive||!previewActive.get()||!submitted.actor(player).connection.equals(binding.epoch))return;
                        binding.cancelPreview();Reply previewReply=new Reply(Kind.PREVIEW_COMPLETIONS,binding.epoch,r.request,submitted.version(),null,null,null,null,null,null);previewReply.previewCompletions=page;send(player,previewReply);
                    });}catch(RuntimeException failure){binding.cancelPreview();throw failure;}return;
                case CANCEL_RESULTS:
                    if(r.operation.equals(binding.resultsRequest)){binding.cancelResults();club.heiqi.qz_architect.platform.forge.ServerRuntime.LOG.info("scan_results detach request={} connection={}",r.operation,binding.epoch);}return;
                case MATERIALS:
                    if(binding.resultsActive!=null)throw new IllegalStateException("该连接只读结果查询仍在进行，请结束旧查询");
                    AtomicBoolean materialActive=new AtomicBoolean(true);binding.resultsActive=materialActive;binding.resultsRequest=r.request;
                    try{submitted.materials().query(r.instance,r.artifact,r.keyCursor,r.query,binding.epoch,materialActive,player,page->{
                        if(!live(player,binding)||binding.resultsActive!=materialActive||!materialActive.get()||!submitted.actor(player).connection.equals(binding.epoch)){if(binding.resultsActive==materialActive)binding.cancelResults();return;}
                        binding.cancelResults();Reply reply=new Reply(Kind.MATERIALS,binding.epoch,r.request,submitted.version(),null,null,null,null,null,null);reply.materials=page;send(player,reply);
                    });}catch(RuntimeException failure){binding.cancelResults();throw failure;}return;
                case AUTO_DEPOSIT:
                    if(binding.resultsActive!=null||binding.autoActive!=null)throw new IllegalStateException("该连接材料读取尚未收尾");
                    AtomicBoolean autoActive=new AtomicBoolean(true);binding.autoActive=autoActive;binding.autoRequest=r.request;
                    // 已受理的材料修改独立于可取消的只读查询；关闭视图不撤回投入。
                    Runnable finishAuto=()->{if(binding.autoActive==autoActive){binding.autoActive=null;binding.autoRequest=null;}};
                    try{submitted.materials().autoDeposit(r.instance,actor,player,r.request,r.revision,r.containerRevision,binding.epoch,autoActive,()->live(player,binding)&&submitted.actor(player).connection.equals(binding.epoch),finishAuto,result->{finishAuto.run();if(live(player,binding))materialResult(player,binding,r,result);});}catch(RuntimeException failure){finishAuto.run();throw failure;}return;
                case DEPOSIT:case WITHDRAW:
                    materialResult(player,binding,r,submitted.materials().transfer(r.instance,actor,player,r.revision,r.containerRevision,r.slot,r.materialKey,r.amount,r.action==Action.DEPOSIT));return;
                case FORCE_CANCEL:
                    InstanceDirectory.Result cancellation=submitted.forceCancel(r.instance,actor,r.revision,player);
                    materialResult(player,binding,r,new Materials.Result(r.instance,cancellation.code==InstanceDirectory.Code.ACCEPTED?Materials.Code.ACCEPTED:cancellation.code==InstanceDirectory.Code.OK?Materials.Code.OK:Materials.Code.INVALID,0,0,0,cancellation.message));return;
                case SCAN_RESULTS:
                    if(binding.resultsActive!=null){scanResult(player,binding,r,ScanResults.unavailable(r.instance,r.artifact,ScanResults.Availability.FAILED,r.cursor,"该连接正在读取结果，请结束旧查询后再试"));return;}
                    if(results==null){scanResult(player,binding,r,ScanResults.unavailable(r.instance,null,ScanResults.Availability.UNAVAILABLE,r.cursor,"扫描结果服务尚未装配"));return;}
                    AtomicBoolean active=new AtomicBoolean(true);binding.resultsActive=active;binding.resultsRequest=r.request;
                    try{results.query(r,active,page->{
                        if(!live(player,binding)||binding.resultsActive!=active||!active.get()||!submitted.actor(player).connection.equals(binding.epoch)){
                            active.set(false);if(binding.resultsActive==active)binding.cancelResults();
                            club.heiqi.qz_architect.platform.forge.ServerRuntime.LOG.info("scan_results late_drop instance={} request={} artifact={} filter={} cursor={}",r.instance,r.request,page.artifact,r.filter,r.cursor);return;}
                        binding.cancelResults();scanResult(player,binding,r,page);
                    });}catch(RuntimeException failure){binding.cancelResults();throw failure;}return;
                case DIRECTORY:directory(player,binding,r.request,submitted.version(),null,rows(submitted));return;
                case DETAIL:
                    InstanceDirectory.Detail detail=submitted.detail(r.instance);
                    send(player,new Reply(Kind.RESULT,binding.epoch,r.request,submitted.version(),null,null,null,
                        detail==null?null:new Detail(detail),detail==null?InstanceDirectory.Code.NOT_FOUND:InstanceDirectory.Code.OK,
                        detail==null?"实例不存在":"当前实例事实"));return;
                case CREATE:
                    UUID token=submitted.create(actor,r.content,player.dimension,r.x,r.y,r.z,r.type,reply->{
                        if(!live(player,binding))return;
                        if(reply.error!=null)error(player,binding,r.request,reply.error+"；缺少本体时先上传，完成后由玩家主动再创建");
                        else result(player,binding,r.request,reply.result);
                    });
                    if(live(player,binding))send(player,new Reply(Kind.ACCEPTED,binding.epoch,r.request,submitted.version(),null,token,null,null,null,"创建校验已接管，结果未确认时只查询目录"));return;
                case BEGIN:result(player,binding,r.request,submitted.begin(r.instance,actor,r.revision,r.operationKind));return;
                case COMMIT:result(player,binding,r.request,submitted.commit(r.instance,actor,r.operation,r.revision,r.ordered));return;
                case DISPLAY:result(player,binding,r.request,submitted.display(r.instance,actor,r.operation,r.revision,r.display,r.opacity));return;
                case ABANDON:result(player,binding,r.request,submitted.abandon(r.instance,actor,r.operation));return;
                case BUILD:result(player,binding,r.request,submitted.build(r.instance,actor,r.revision,r.buildEnabled));return;
                case CONSTRUCTION_CONFIG:result(player,binding,r.request,submitted.constructionConfig(r.instance,actor,r.revision,r.construction));return;
                case SCAN:result(player,binding,r.request,submitted.scan(r.instance,actor,r.revision));return;
                case CANCEL:result(player,binding,r.request,submitted.cancel(r.instance,actor,r.operation,r.revision,false));return;
                case ADMIN_CONFIRM:result(player,binding,r.request,submitted.cancel(r.instance,actor,null,r.revision,true));return;
                case CANCEL_CREATE:
                    boolean cancelled=submitted.cancelCreation(actor,r.operation);
                    send(player,new Reply(Kind.RESULT,binding.epoch,r.request,submitted.version(),null,r.operation,null,null,
                        cancelled?InstanceDirectory.Code.OK:InstanceDirectory.Code.ENDED_OPERATION,cancelled?"创建意图已结束":"创建意图已结束或不属于当前连接"));return;
                default:throw new IllegalArgumentException("未知实例操作");
            }
        }catch(IllegalArgumentException|IllegalStateException|ArithmeticException e){error(player,binding,r.request,e.getMessage()==null?e.toString():e.getMessage());}
    }
    private void materialResult(EntityPlayerMP player,Binding binding,Request request,Materials.Result result){
        Reply reply=new Reply(Kind.MATERIAL_RESULT,binding.epoch,request.request,binding.service.version(),null,null,null,null,null,null);reply.materialResult=result;
        club.heiqi.qz_architect.platform.forge.ServerRuntime.LOG.info("materials request_result instance={} request={} action={} status={} actual_moved={}",request.instance,request.request,request.action,result.code,result.actualMoved);send(player,reply);
    }
    private void scanResult(EntityPlayerMP player,Binding binding,Request request,ScanResults.Page page){
        send(player,new Reply(Kind.SCAN_RESULTS,binding.epoch,request.request,binding.service.version(),null,null,null,null,null,null,null,0,0,0,page));
    }
    private boolean live(EntityPlayerMP player,Binding binding){return bindings.get(player)==binding&&binding.service==current.get()&&binding.service.ready()&&open(player);}
    private void result(EntityPlayerMP player,Binding binding,UUID request,InstanceDirectory.Result result){
        if(!live(player,binding))return;
        send(player,new Reply(Kind.RESULT,binding.epoch,request,binding.service.version(),null,null,null,
            result.detail==null?null:new Detail(result.detail),result.code,result.message));
    }
    private void error(EntityPlayerMP player,Binding binding,UUID request,String message){
        if(live(player,binding))send(player,new Reply(Kind.ERROR,binding.epoch,request,binding.service.version(),null,null,null,null,null,message));
    }
    private void directory(EntityPlayerMP player,Binding binding,UUID request,long version,UUID changed,List<Row> rows){
        binding.sequence=Math.incrementExact(binding.sequence);
        InstanceWireCodec.directoryParts(binding.epoch,request,version,changed,binding.sequence,rows,reply->send(player,reply));
    }
    private static void logSend(RuntimeException failure){
        org.apache.logging.log4j.LogManager.getLogger("QzArchitect").error("实例网络发送失败，当前业务事实保留",failure);
    }
    private void send(EntityPlayerMP player,Reply reply){
        try{channel.sendTo(new ServerPacket(reply),player);}catch(RuntimeException e){logSend(e);}
    }
    private static byte[] read(ByteBuf buf){
        if(buf.readableBytes()<4)throw new IllegalArgumentException("实例包无长度");int n=buf.readInt();
        if(n<0||n>InstanceWireCodec.MAX_PACKET||n!=buf.readableBytes())throw new IllegalArgumentException("非法实例包长度");
        byte[] bytes=new byte[n];buf.readBytes(bytes);return bytes;
    }
    public static final class ClientPacket implements IMessage {
        private byte[] payload;private Request request;
        public ClientPacket(){}
        ClientPacket(Request request){try{payload=InstanceWireCodec.encodeRequest(request);this.request=request;}catch(IOException e){throw new IllegalArgumentException("无法编码实例请求",e);}}
        @Override public void fromBytes(ByteBuf buf){payload=read(buf);try{request=InstanceWireCodec.decodeRequest(payload);}catch(IOException e){throw new IllegalArgumentException("非法实例请求",e);}}
        @Override public void toBytes(ByteBuf buf){buf.writeInt(payload.length);buf.writeBytes(payload);}
    }
    public static final class ServerPacket implements IMessage {
        private byte[] payload;private Reply reply;
        public ServerPacket(){}
        ServerPacket(Reply reply){try{payload=InstanceWireCodec.encodeReply(reply);this.reply=reply;}catch(IOException e){throw new IllegalArgumentException("无法编码实例回复",e);}}
        @Override public void fromBytes(ByteBuf buf){payload=read(buf);try{reply=InstanceWireCodec.decodeReply(payload);}catch(IOException e){throw new IllegalArgumentException("非法实例回复",e);}}
        @Override public void toBytes(ByteBuf buf){buf.writeInt(payload.length);buf.writeBytes(payload);}
    }
    public static final class RequestHandler implements IMessageHandler<ClientPacket,IMessage>{
        private final InstanceNetwork network;RequestHandler(InstanceNetwork network){this.network=network;}
        @Override public IMessage onMessage(ClientPacket packet,MessageContext ctx){network.receive(packet.request,ctx.getServerHandler().playerEntity);return null;}
    }
    public static final class ReplyHandler implements IMessageHandler<ServerPacket,IMessage>{
        private final InstanceNetwork network;ReplyHandler(InstanceNetwork network){this.network=network;}
        @Override public IMessage onMessage(ServerPacket packet,MessageContext ctx){network.clientReceiver.accept(packet.reply);return null;}
    }
}
