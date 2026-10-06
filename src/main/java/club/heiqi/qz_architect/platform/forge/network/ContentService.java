package club.heiqi.qz_architect.platform.forge.network;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.library.BlueprintLibrary;
import club.heiqi.qz_architect.core.transfer.TransferReceiver;
import club.heiqi.qz_architect.core.transfer.TransferSender;
import club.heiqi.qz_architect.storage.png.CardValidator;
import club.heiqi.qz_architect.storage.png.PngCardReader;
import club.heiqi.qz_architect.storage.transfer.LibraryTransferSource;
import club.heiqi.qz_architect.storage.transfer.TransferStores;
import static club.heiqi.qz_architect.platform.forge.network.ContentMessage.Kind;

/** 两端同一生产服务；宿主提供连接与权限，不接受上传文件的owner。
 * 本端单顺序后台/回投复用宿主；新Runtime同续传根先等旧close尾完成，不并发写同一journal。
 */
public final class ContentService {
    private static final Map<Path,CompletableFuture<Void>> ROOT_TAILS=new LinkedHashMap<>();
    private final CompletableFuture<Void> lifetime=new CompletableFuture<>();
    private final CompletableFuture<Void> predecessor;
    private final Path root;
    private final BlueprintLibrary library;
    private final Executor executor;
    private final Consumer<Runnable> mailbox;
    private final BiConsumer<UUID,ContentMessage> transport;
    private Consumer<ContentMessage> listener=message->{};
    private final TransferReceiver receiver;
    private final TransferSender sender;
    private final Map<UUID,Map<UUID,Use>> uses=new LinkedHashMap<>();
    private volatile boolean closed;
    public ContentService(BlueprintLibrary library,Path resumeRoot,Executor executor,Consumer<Runnable> mailbox,BiConsumer<UUID,ContentMessage> transport){
        this.library=library;root=resumeRoot.toAbsolutePath().normalize();this.executor=executor;this.mailbox=mailbox;this.transport=transport;
        synchronized(ROOT_TAILS){predecessor=ROOT_TAILS.getOrDefault(root,CompletableFuture.completedFuture(null));ROOT_TAILS.put(root,lifetime);}
        receiver=new TransferReceiver(new TransferStores(root,library,"收到的蓝图","远端"),(conn,id,request,range)->{
            Use use=find(conn,id,true);if(use==null)return;
            ContentMessage message=message(Kind.REQUEST,conn,use.token,id);message.request=request;message.offset=range.offset;message.length=range.length;send(conn,message);
        },(demand,state,verified,reason)->{
            Use use=findDemand(demand);if(use==null)return;
            ContentMessage message=message(Kind.STATE,demand.connection,use.token,demand.identity);message.state=state;message.bodyLength=verified;message.reason=bounded(reason);send(demand.connection,message);listener.accept(message);
        },executor,mailbox);
        receiver.configure(ContentMessage.DEFAULT_SEGMENT,3,5_000_000_000L,1_000_000_000L);
        sender=new TransferSender(new LibraryTransferSource(library),new TransferSender.Transport(){
            @Override public void send(UUID conn,BlueprintIdentity id,UUID request,long offset,byte[] bytes,byte[] sha){
                Use use=find(conn,id,false);if(use==null)return;
                ContentMessage message=message(Kind.SEGMENT,conn,use.token,id);message.request=request;message.offset=offset;message.length=bytes.length;message.bytes=bytes;message.sha=sha;ContentService.this.send(conn,message);
            }
            @Override public void failed(UUID conn,BlueprintIdentity id,UUID request,String reason,boolean retryable){
                Use use=find(conn,id,false);if(use==null)return;
                ContentMessage message=message(Kind.FAILURE,conn,use.token,id);message.request=request;message.reason=bounded(reason);message.retryable=retryable;ContentService.this.send(conn,message);
            }
        },executor,mailbox);
    }
    public void listener(Consumer<ContentMessage> listener){this.listener=listener;}
    public boolean ready(){return !closed&&predecessor.isDone()&&!predecessor.isCompletedExceptionally();}
    public BlueprintLibrary library(){return library;}
    public void connected(UUID connection){if(!closed){uses.computeIfAbsent(connection,key->new LinkedHashMap<>());sender.connected(connection);}}
    public void disconnected(UUID connection){
        Map<UUID,Use> removed=uses.remove(connection);if(removed!=null)for(Use use:removed.values())if(use.demand!=null)receiver.release(use.demand);
        receiver.disconnect(connection);sender.disconnect(connection);
    }
    public void configure(int size,int failures,long timeout,long delay){
        if(size<=0||size>ContentMessage.MAX_SEGMENT)throw new IllegalArgumentException("网络片大小超限");receiver.configure(size,failures,timeout,delay);
    }
    public void pump(){if(ready())receiver.pump(System.nanoTime());}
    public void allowSend(UUID connection,UUID token,BlueprintIdentity id){add(connection,token,id,false);}
    public void expectDownload(UUID connection,UUID token,BlueprintIdentity id){add(connection,token,id,true);}
    /** packet的epoch、connection与owner必须由宿主认证边界交付。客户端owner只用于其本地副本。 */
    public void receive(ContentMessage packet,UUID connection,UUID authenticatedOwner,boolean administrator,boolean server){
        if(!ready()||!connection.equals(packet.epoch)||!uses.containsKey(connection))return;
        Map<UUID,Use> current=uses.get(connection);Use use=current.get(packet.token);
        switch(packet.kind){
            case UPLOAD:
                if(!server)return;use=add(connection,packet.token,packet.identity,true);acquire(use,connection,authenticatedOwner,packet.bodyLength);return;
            case DOWNLOAD:
                if(!server)return;use=add(connection,packet.token,packet.identity,false);announce(use,connection);return;
            case ANNOUNCE:
                if(server||use==null||!use.receiving||!use.id.equals(packet.identity))return;acquire(use,connection,authenticatedOwner,packet.bodyLength);return;
            case RELEASE:release(connection,packet.token);return;
            case RETRY:
                if(use!=null&&use.receiving&&use.id.equals(packet.identity)&&use.demand!=null)receiver.manualRetry(use.id);return;
            case CLEAN:
                if(!server||!administrator)throw new IllegalStateException("清理续传需要管理员权限");
                if(use!=null&&use.receiving&&use.id.equals(packet.identity))receiver.cleanResume(use.id);return;
            case STATE:
                if(!server&&use!=null&&use.id.equals(packet.identity)&&(!use.receiving||packet.state!=TransferReceiver.State.READY)){listener.accept(packet);}return;
            default:
                if(use==null||!use.id.equals(packet.identity))return;
        }
        switch(packet.kind){
            case REQUEST:
                if(!use.receiving)sender.request(connection,use.id,packet.request,new TransferReceiver.Range(packet.offset,packet.length));return;
            case SEGMENT:
                if(use.receiving)receiver.receive(use.id,connection,packet.request,packet.offset,packet.bytes,packet.sha,System.nanoTime());return;
            case FAILURE:
                if(use.receiving)receiver.sourceFailure(use.id,packet.request,packet.reason,packet.retryable,System.nanoTime());return;
            default:return;
        }
    }
    private void acquire(Use use,UUID connection,UUID owner,long length){
        if(use.demand!=null)return;
        use.acquiring=true;
        try{use.demand=receiver.acquire(connection,owner,"content:"+use.token,use.id,length);}
        finally{use.acquiring=false;}
        if(uses.get(connection)==null||uses.get(connection).get(use.token)!=use)receiver.release(use.demand);
    }
    private void announce(Use use,UUID connection){
        if(use.announcing)return;use.announcing=true;
        try{executor.execute(()->{
            long length=0;String failure=null;
            try{if(!CardValidator.validate(library.file(use.id.id)).equals(use.id))throw new IOException("来源内容身份冲突");
                try(PngCardReader card=new PngCardReader(library.file(use.id.id))){length=card.length();}
            }catch(IOException|RuntimeException e){failure=e.getClass().getSimpleName()+"："+e.getMessage();}
            long result=length;String error=failure;
            mailbox.accept(()->{use.announcing=false;if(!live(connection,use))return;
                ContentMessage packet=message(error==null?Kind.ANNOUNCE:Kind.STATE,connection,use.token,use.id);
                packet.bodyLength=result;if(error!=null){packet.state=TransferReceiver.State.FAILED;packet.reason=bounded(error);}send(connection,packet);
            });
        });}catch(java.util.concurrent.RejectedExecutionException e){use.announcing=false;throw new IllegalStateException("元数据读取队列已满",e);}
    }
    /** 客户端清理自己的续传；服务端必须使用receive的管理员边界。 */
    public boolean receiving(UUID connection,UUID token){Map<UUID,Use> map=uses.get(connection);Use use=map==null?null:map.get(token);return use!=null&&use.demand!=null;}
    public void cleanLocal(BlueprintIdentity identity){receiver.cleanResume(identity);}
    public void release(UUID connection,UUID token){
        Map<UUID,Use> map=uses.get(connection);Use use=map==null?null:map.remove(token);if(use!=null&&use.demand!=null)receiver.release(use.demand);
    }
    private Use add(UUID connection,UUID token,BlueprintIdentity id,boolean receiving){
        Map<UUID,Use> map=uses.get(connection);if(map==null)throw new IllegalStateException("内容连接尚未握手");Use prior=map.get(token);
        if(prior!=null){if(!prior.id.equals(id)||prior.receiving!=receiving)throw new IllegalArgumentException("用途token冲突");return prior;}
        int total=0;for(Map<UUID,Use> values:uses.values())total+=values.size();if(total>=128)throw new IllegalStateException("内容用途达到128项上限");
        Use use=new Use(token,id,receiving);map.put(token,use);return use;
    }
    private Use find(UUID conn,BlueprintIdentity id,boolean receiving){Map<UUID,Use> map=uses.get(conn);if(map!=null)for(Use use:map.values())if(use.receiving==receiving&&use.id.equals(id))return use;return null;}
    private Use findDemand(TransferReceiver.Demand demand){Map<UUID,Use> map=uses.get(demand.connection);if(map!=null)for(Use use:map.values())
        if(use.demand==demand||(use.acquiring&&demand.purpose.equals("content:"+use.token)))return use;return null;}
    private boolean live(UUID conn,Use use){return ready()&&uses.containsKey(conn)&&uses.get(conn).get(use.token)==use;}
    private void send(UUID connection,ContentMessage packet){if(!closed&&uses.containsKey(connection))transport.accept(connection,packet);}
    private static String bounded(String reason){return reason==null?"未知错误":reason.substring(0,Math.min(reason.length(),400));}
    public static ContentMessage message(Kind kind,UUID epoch,UUID token,BlueprintIdentity id){return new ContentMessage(kind,epoch,token,id);}
    public void finishCloseOnWorker(){receiver.finishCloseOnWorker();}
    public void close(){
        if(closed)return;closed=true;sender.close();uses.clear();
        predecessor.thenCombine(receiver.close(),(left,right)->(Void)null).whenComplete((unused,failure)->{
            if(failure==null)lifetime.complete(null);else lifetime.completeExceptionally(failure);
            synchronized(ROOT_TAILS){if(ROOT_TAILS.get(root)==lifetime&&failure==null)ROOT_TAILS.remove(root);}
        });
    }
    private static final class Use {
        final UUID token;final BlueprintIdentity id;final boolean receiving;boolean acquiring,announcing;
        TransferReceiver.Demand demand;
        Use(UUID token,BlueprintIdentity id,boolean receiving){this.token=token;this.id=id;this.receiving=receiving;}
    }
}
