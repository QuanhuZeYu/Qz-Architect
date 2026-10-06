package club.heiqi.qz_architect.platform.forge.network;

import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.function.BiPredicate;
import java.util.function.Predicate;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import cpw.mods.fml.common.network.NetworkRegistry;
import cpw.mods.fml.common.network.simpleimpl.IMessage;
import cpw.mods.fml.common.network.simpleimpl.IMessageHandler;
import cpw.mods.fml.common.network.simpleimpl.MessageContext;
import cpw.mods.fml.common.network.simpleimpl.SimpleNetworkWrapper;
import cpw.mods.fml.relauncher.Side;
import net.minecraft.entity.player.EntityPlayerMP;

/** 公共FML通道不引用任何客户端类型；Netty只解码并回投，宿主重新检查运行和真实连接。 */
public final class ContentNetwork {
    private final SimpleNetworkWrapper channel;
    private final Consumer<Runnable> serverPost;
    private final Supplier<ContentService> current;
    private final Function<EntityPlayerMP,UUID> connectionFor;
    private final Map<EntityPlayerMP,Binding> bindings=new IdentityHashMap<>();
    private final PendingHellos<EntityPlayerMP> pendingHellos=new PendingHellos<>();
    private volatile Consumer<ContentMessage> client=message->{};
    public ContentNetwork(Consumer<Runnable> serverPost,Supplier<ContentService> current,Function<EntityPlayerMP,UUID> connectionFor){
        this.serverPost=serverPost;this.current=current;this.connectionFor=connectionFor;
        channel=NetworkRegistry.INSTANCE.newSimpleChannel("qz_content");
        channel.registerMessage(new ServerHandler(this),ClientPacket.class,0,Side.SERVER);
        channel.registerMessage(new ClientHandler(this),ServerPacket.class,1,Side.CLIENT);
    }
    public void clientReceiver(Consumer<ContentMessage> receiver){client=receiver;}
    public void sendRequest(ContentMessage message){channel.sendToServer(new ClientPacket(message));}
    public void send(UUID connection,ContentMessage message){
        for(Map.Entry<EntityPlayerMP,Binding> entry:bindings.entrySet())if(entry.getValue().connection.equals(connection)&&live(entry.getKey(),entry.getValue())){
            channel.sendTo(new ServerPacket(message),entry.getKey());return;
        }
    }
    public void disconnected(EntityPlayerMP player){pendingHellos.remove(player);Binding old=bindings.remove(player);if(old!=null)old.service.disconnected(old.connection);}
    public void serverStopped(){pendingHellos.clear();for(Binding binding:bindings.values())binding.service.disconnected(binding.connection);bindings.clear();}
    private boolean live(EntityPlayerMP player,Binding binding){return binding.service==current.get()&&binding.service.ready()&&open(player)&&binding.connection.equals(connectionFor.apply(player));}
    private static boolean open(EntityPlayerMP player){return player.playerNetServerHandler!=null&&player.playerNetServerHandler.netManager.isChannelOpen();}
    private void receive(ContentMessage message,EntityPlayerMP player){ContentService submitted=current.get();serverPost.accept(()->handle(message,player,submitted));}
    private void handle(ContentMessage message,EntityPlayerMP player,ContentService submitted){
        if(submitted==null||submitted!=current.get()||!open(player))return;
        if(message.kind==ContentMessage.Kind.HELLO){
            pendingHellos.remember(player,submitted,message.token);pump();return;
        }
        if(!submitted.ready())return;
        Binding binding=bindings.get(player);if(binding==null||binding.service!=submitted||!binding.connection.equals(message.epoch)||!live(player,binding))return;
        try{submitted.receive(message,binding.connection,player.getUniqueID(),player.canCommandSenderUseCommand(2,"qz_content"),true);}
        catch(IllegalArgumentException|IllegalStateException e){
            if(message.identity==null)return;
            ContentMessage failure=new ContentMessage(ContentMessage.Kind.STATE,binding.connection,message.token,message.identity);
            failure.state=club.heiqi.qz_architect.core.transfer.TransferReceiver.State.FAILED;
            String reason=e.getMessage()==null?e.toString():e.getMessage();failure.reason=reason.substring(0,Math.min(reason.length(),400));send(binding.connection,failure);
        }
    }
    /** 宿主每tick在ContentService.pump之后调用；connectionFor尚未可用时返回null，保留HELLO。 */
    public void pump(){
        ContentService service=current.get();
        pendingHellos.pump(service,ContentNetwork::open,(player,nonce)->handshake(player,service,nonce));
    }
    private boolean handshake(EntityPlayerMP player,ContentService service,UUID nonce){
        if(service!=current.get()||!service.ready()||!open(player))return false;
        UUID connection=connectionFor.apply(player);if(connection==null)return false;
        Binding previous=bindings.remove(player);if(previous!=null)previous.service.disconnected(previous.connection);
        Binding binding=new Binding(service,connection);bindings.put(player,binding);service.connected(connection);
        ContentMessage welcome=new ContentMessage(ContentMessage.Kind.WELCOME,connection,nonce,null);channel.sendTo(new ServerPacket(welcome),player);return true;
    }
    /** 宿主握手等待的纯状态；只保存当前实际player的最后一个nonce，不保存业务历史。 */
    public static final class PendingHellos<P> {
        private final Map<P,Hello> held=new IdentityHashMap<>();
        public void remember(P player,ContentService service,UUID nonce){held.put(player,new Hello(service,nonce));}
        public void remove(P player){held.remove(player);}
        public void clear(){held.clear();}
        public void pump(ContentService current,Predicate<P> open,BiPredicate<P,UUID> accepted){
            Iterator<Map.Entry<P,Hello>> iterator=held.entrySet().iterator();
            while(iterator.hasNext()){
                Map.Entry<P,Hello> entry=iterator.next();Hello hello=entry.getValue();
                if(hello.service!=current||!open.test(entry.getKey())){iterator.remove();continue;}
                if(!current.ready())continue;
                if(accepted.test(entry.getKey(),hello.nonce))iterator.remove();
            }
        }
        private static final class Hello {
            final ContentService service;final UUID nonce;
            Hello(ContentService service,UUID nonce){this.service=service;this.nonce=nonce;}
        }
    }
    private static final class Binding {
        final ContentService service;final UUID connection;
        Binding(ContentService service,UUID connection){this.service=service;this.connection=connection;}
    }
    public static final class ClientPacket extends ContentMessage {
        public ClientPacket(){}
        ClientPacket(ContentMessage message){copy(message,this);}
    }
    public static final class ServerPacket extends ContentMessage {
        public ServerPacket(){}
        ServerPacket(ContentMessage message){copy(message,this);}
    }
    private static void copy(ContentMessage from,ContentMessage to){
        to.kind=from.kind;to.epoch=from.epoch;to.token=from.token;to.request=from.request;to.identity=from.identity;
        to.bodyLength=from.bodyLength;to.offset=from.offset;to.length=from.length;to.retryable=from.retryable;to.state=from.state;to.reason=from.reason;to.bytes=from.bytes;to.sha=from.sha;
    }
    private static final class ServerHandler implements IMessageHandler<ClientPacket,IMessage> {
        private final ContentNetwork network;ServerHandler(ContentNetwork network){this.network=network;}
        @Override public IMessage onMessage(ClientPacket message,MessageContext context){network.receive(message,context.getServerHandler().playerEntity);return null;}
    }
    private static final class ClientHandler implements IMessageHandler<ServerPacket,IMessage> {
        private final ContentNetwork network;ClientHandler(ContentNetwork network){this.network=network;}
        @Override public IMessage onMessage(ServerPacket message,MessageContext context){network.client.accept(message);return null;}
    }
}
