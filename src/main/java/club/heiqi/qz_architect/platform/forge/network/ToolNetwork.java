package club.heiqi.qz_architect.platform.forge.network;

import java.util.IdentityHashMap;
import java.util.Iterator;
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

/** 正式工具通道，Netty只decode+post；current runtime与真实连接在宿主再次核验。 */
public final class ToolNetwork {
    private static final org.apache.logging.log4j.Logger LOG=org.apache.logging.log4j.LogManager.getLogger("QzArchitect");
    private final SimpleNetworkWrapper channel;
    private final Consumer<Runnable> serverPost;
    private final Supplier<ToolService> current;
    private final Function<EntityPlayerMP,UUID> connectionFor;
    private final Map<EntityPlayerMP,Binding> bindings=new IdentityHashMap<>();
    private final Map<EntityPlayerMP,Hello> pending=new IdentityHashMap<>();
    private volatile Consumer<ToolMessage> client=message->{};
    public ToolNetwork(Consumer<Runnable> serverPost,Supplier<ToolService> current,Function<EntityPlayerMP,UUID> connectionFor){
        this.serverPost=serverPost;this.current=current;this.connectionFor=connectionFor;channel=NetworkRegistry.INSTANCE.newSimpleChannel("qz_tools");
        channel.registerMessage(new ServerHandler(this),ClientPacket.class,0,Side.SERVER);
        channel.registerMessage(new ClientHandler(this),ServerPacket.class,1,Side.CLIENT);
    }
    public void clientReceiver(Consumer<ToolMessage> receiver){client=receiver;}
    public void sendRequest(ToolMessage message){channel.sendToServer(new ClientPacket(message));}
    public void pump(){
        ToolService service=current.get();Iterator<Map.Entry<EntityPlayerMP,Hello>> iterator=pending.entrySet().iterator();
        while(iterator.hasNext()){
            Map.Entry<EntityPlayerMP,Hello> entry=iterator.next();EntityPlayerMP player=entry.getKey();Hello hello=entry.getValue();
            if(service!=hello.service||!open(player)){iterator.remove();continue;}if(!service.ready())continue;
            UUID connection=connectionFor.apply(player);if(connection==null)continue;
            Binding binding=new Binding(service,connection);bindings.put(player,binding);iterator.remove();
            ToolMessage welcome=new ToolMessage(ToolMessage.Kind.WELCOME,connection,hello.nonce);welcome.administrator=player.canCommandSenderUseCommand(2,"qz_tools");welcome.creative=player.capabilities.isCreativeMode;send(player,binding,welcome);
            LOG.info("工具连接就绪 玩家={} 连接={} 管理员={} 创造={}",player.getUniqueID(),connection,welcome.administrator,welcome.creative);
        }
    }
    public void disconnected(EntityPlayerMP player){pending.remove(player);Binding removed=bindings.remove(player);if(removed!=null){LOG.info("工具连接关闭 玩家={} 连接={}",player.getUniqueID(),removed.connection);removed.service.disconnected(player);}}
    public void serverStopped(){for(Map.Entry<EntityPlayerMP,Binding> entry:bindings.entrySet())entry.getValue().service.disconnected(entry.getKey());bindings.clear();pending.clear();}
    private boolean live(EntityPlayerMP player,Binding binding){return current.get()==binding.service&&binding.service.ready()&&open(player)&&binding.connection.equals(connectionFor.apply(player));}
    private static boolean open(EntityPlayerMP player){return player.playerNetServerHandler!=null&&player.playerNetServerHandler.netManager.isChannelOpen();}
    private void send(EntityPlayerMP player,Binding binding,ToolMessage message){if(bindings.get(player)==binding&&live(player,binding))channel.sendTo(new ServerPacket(message),player);}
    private void receive(ToolMessage message,EntityPlayerMP player){ToolService submitted=current.get();long started=System.nanoTime();serverPost.accept(()->{
        if(submitted==null||current.get()!=submitted||!open(player)){LOG.debug("工具请求丢弃 原因=宿主或连接已失效 请求={} 操作={}",message.request,message.kind);return;}
        if(message.kind==ToolMessage.Kind.HELLO){LOG.info("工具握手 玩家={} 请求={}",player.getUniqueID(),message.request);pending.put(player,new Hello(submitted,message.request));pump();return;}
        Binding binding=bindings.get(player);if(binding==null||binding.service!=submitted||!message.epoch.equals(binding.connection)||!live(player,binding)){LOG.debug("工具请求丢弃 原因=连接身份失效 请求={} 操作={} 连接={}",message.request,message.kind,message.epoch);return;}
        LOG.info("工具请求开始 玩家={} 请求={} 连接={} 操作={}",player.getUniqueID(),message.request,binding.connection,message.kind);
        try{submitted.receive(message,player,result->{
            if(bindings.get(player)!=binding||!live(player,binding)){LOG.debug("工具结果丢弃 请求={} 连接={} 原因=连接已失效",message.request,binding.connection);return;}
            LOG.info("工具请求完成 请求={} 连接={} 操作={} 结果={} 捕获={} 命中={} 返回行数={} 更多={} 耗时毫秒={}",message.request,binding.connection,message.kind,result.kind,result.capture,result.picked,result.library.size()+result.progress.size(),result.more,(System.nanoTime()-started)/1_000_000L);
            send(player,binding,result);
        });}
        catch(IllegalArgumentException|IllegalStateException e){LOG.warn("工具请求拒绝 请求={} 操作={} 原因={}",message.request,message.kind,e.getMessage());send(player,binding,ToolService.failure(message,e.getMessage()));}
    });}
    private static final class Binding {final ToolService service;final UUID connection;Binding(ToolService service,UUID connection){this.service=service;this.connection=connection;}}
    private static final class Hello {final ToolService service;final UUID nonce;Hello(ToolService service,UUID nonce){this.service=service;this.nonce=nonce;}}
    public static final class ClientPacket extends ToolMessage {public ClientPacket(){}ClientPacket(ToolMessage from){copy(from,this);}}
    public static final class ServerPacket extends ToolMessage {public ServerPacket(){}ServerPacket(ToolMessage from){copy(from,this);}}
    private static void copy(ToolMessage from,ToolMessage to){
        to.present=from.present;to.currentIdentity=from.currentIdentity;to.identity=from.identity;to.kind=from.kind;to.epoch=from.epoch;to.request=from.request;to.capture=from.capture;to.cursor=from.cursor;to.picked=from.picked;to.mine=from.mine;to.more=from.more;to.administrator=from.administrator;to.creative=from.creative;
        to.eye=from.eye;to.look=from.look;to.reach=from.reach;to.blockDistance=from.blockDistance;to.x1=from.x1;to.y1=from.y1;to.z1=from.z1;to.x2=from.x2;to.y2=from.y2;to.z2=from.z2;to.name=from.name;to.error=from.error;to.library=from.library;to.progress=from.progress;
    }
    private static final class ServerHandler implements IMessageHandler<ClientPacket,IMessage> {
        private final ToolNetwork network;ServerHandler(ToolNetwork network){this.network=network;}
        @Override public IMessage onMessage(ClientPacket message,MessageContext context){network.receive(message,context.getServerHandler().playerEntity);return null;}
    }
    private static final class ClientHandler implements IMessageHandler<ServerPacket,IMessage> {
        private final ToolNetwork network;ClientHandler(ToolNetwork network){this.network=network;}
        @Override public IMessage onMessage(ServerPacket message,MessageContext context){network.client.accept(message);return null;}
    }
}
