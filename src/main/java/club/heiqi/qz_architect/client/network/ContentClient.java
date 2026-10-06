package club.heiqi.qz_architect.client.network;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.library.BlueprintLibrary;
import club.heiqi.qz_architect.core.transfer.TransferReceiver;
import club.heiqi.qz_architect.platform.forge.network.ContentMessage;
import club.heiqi.qz_architect.platform.forge.network.ContentNetwork;
import club.heiqi.qz_architect.platform.forge.network.ContentService;
import club.heiqi.qz_architect.storage.png.CardValidator;
import club.heiqi.qz_architect.storage.png.PngCardReader;

/** 客户端宿主装配。网络消息交注入的128有界队列；结果复用当前singleworker mailbox。
 * 下载正式cards与预览private imports分离，READY给宿主路径再按需preview import，不复制整个本体到内存。
 * 上传完成只报告用途状态，绝不自动重发旧CREATE。
 */
public final class ContentClient {
    private final ContentNetwork network;
    private final Executor executor;
    private final Consumer<Runnable> mailbox,networkPost;
    private final ContentService service;
    private final Path cards;
    private final BlueprintLibrary library;
    private final Map<UUID,Purpose> purposes=new LinkedHashMap<>();
    private UUID nonce,epoch,owner;
    private boolean closed;
    private Consumer<ContentMessage> status=message->{};
    private BiConsumer<UUID,Path> ready=(token,path)->{};
    public ContentClient(ContentNetwork network,Path root,Executor executor,Consumer<Runnable> mailbox,Consumer<Runnable> networkPost) throws IOException {
        this.network=network;this.executor=executor;this.mailbox=mailbox;this.networkPost=networkPost;
        cards=root.resolve("cards");library=new BlueprintLibrary(cards);
        service=new ContentService(library,root.resolve("resumes"),executor,mailbox,(connection,message)->{if(connection.equals(epoch))network.sendRequest(message);});
        service.listener(this::state);
        network.clientReceiver(message->{UUID submitted=nonce;networkPost.accept(()->{if(submitted!=null&&submitted.equals(nonce)&&!closed)receive(message);});});
    }
    /** 单人捕获副本复用下载发布的同一个受管库及其发布锁。 */
    public BlueprintLibrary library(){return library;}
    public void listener(Consumer<ContentMessage> status,BiConsumer<UUID,Path> downloaded){this.status=status;ready=downloaded;}
    public void connected(UUID localPlayer){disconnected();owner=localPlayer;nonce=UUID.randomUUID();}
    private boolean helloSent;
    public void pump(){
        if(closed)return;service.pump();
        if(nonce==null||!service.ready())return;
        if(epoch==null){if(!helloSent){helloSent=true;network.sendRequest(new ContentMessage(ContentMessage.Kind.HELLO,nonce,nonce,null));}return;}
        for(Purpose purpose:new ArrayList<>(purposes.values()))if(!purpose.sent&&purpose.id!=null)sendPurpose(purpose);
        service.pump();
    }
    public UUID upload(Path file){
        requireConnection();if(purposes.size()>=128)throw new IllegalStateException("内容用途达到128项上限");
        Purpose purpose=new Purpose(true);purposes.put(purpose.token,purpose);UUID submitted=nonce;
        try{executor.execute(()->{
            BlueprintIdentity id=null;long length=0;String failure=null;Path temporary=null;
            try{
                temporary=Files.createTempFile(cards,".upload-",".png");Files.copy(file,temporary,StandardCopyOption.REPLACE_EXISTING);
                id=CardValidator.validate(temporary);try(PngCardReader card=new PngCardReader(temporary)){length=card.length();}
                Path target=service.library().file(id.id);
                synchronized(service.library()){
                    if(Files.exists(target)){if(!CardValidator.validate(target).equals(id))throw new IOException("同UUID不同本体，拒绝覆盖");}
                    else Files.move(temporary,target,StandardCopyOption.ATOMIC_MOVE);
                }
            }catch(IOException|RuntimeException e){failure=e.getClass().getSimpleName()+"："+e.getMessage();}
            finally{if(temporary!=null)try{Files.deleteIfExists(temporary);}catch(IOException e){failure="上传临时卡片清理失败："+e.getMessage();}}
            BlueprintIdentity result=id;long size=length;String error=failure;
            mailbox.accept(()->{if(closed||!submitted.equals(nonce)||purposes.get(purpose.token)!=purpose)return;
                if(error!=null){purposes.remove(purpose.token);ContentMessage message=new ContentMessage(ContentMessage.Kind.STATE,nonce,purpose.token,result);message.state=TransferReceiver.State.FAILED;message.reason=error;status.accept(message);return;}
                purpose.id=result;purpose.length=size;
            });
        });}catch(java.util.concurrent.RejectedExecutionException e){purposes.remove(purpose.token);throw e;}
        return purpose.token;
    }
    public UUID download(BlueprintIdentity identity){
        requireConnection();if(purposes.size()>=128)throw new IllegalStateException("内容用途达到128项上限");
        Purpose purpose=new Purpose(false);purpose.id=identity;purposes.put(purpose.token,purpose);return purpose.token;
    }
    public void release(UUID token){
        Purpose purpose=purposes.remove(token);if(purpose==null||epoch==null||purpose.id==null)return;
        service.release(epoch,token);network.sendRequest(new ContentMessage(ContentMessage.Kind.RELEASE,epoch,token,purpose.id));
    }
    public void retry(UUID token){Purpose purpose=required(token);if(epoch==null||purpose.id==null)return;
        if(!purpose.upload&&!service.receiving(epoch,token)){purpose.sent=false;return;}
        if(!purpose.upload){service.receive(new ContentMessage(ContentMessage.Kind.RETRY,epoch,token,purpose.id),epoch,owner,true,false);return;}
        network.sendRequest(new ContentMessage(ContentMessage.Kind.RETRY,epoch,token,purpose.id));
    }
    public void clean(UUID token,boolean remote){Purpose purpose=required(token);if(epoch==null||purpose.id==null)return;
        ContentMessage packet=new ContentMessage(ContentMessage.Kind.CLEAN,epoch,token,purpose.id);
        if(remote)network.sendRequest(packet);else service.cleanLocal(purpose.id);
    }
    public void configure(int size,int failures,long timeout,long retry){service.configure(size,failures,timeout,retry);}
    private void sendPurpose(Purpose purpose){
        if(purpose.upload)service.allowSend(epoch,purpose.token,purpose.id);else service.expectDownload(epoch,purpose.token,purpose.id);
        ContentMessage packet=new ContentMessage(purpose.upload?ContentMessage.Kind.UPLOAD:ContentMessage.Kind.DOWNLOAD,epoch,purpose.token,purpose.id);
        packet.bodyLength=purpose.length;purpose.sent=true;network.sendRequest(packet);
    }
    private void receive(ContentMessage message){
        if(message.kind==ContentMessage.Kind.WELCOME){
            if(epoch!=null||!message.token.equals(nonce))return;epoch=message.epoch;service.connected(epoch);return;
        }
        if(epoch==null||!epoch.equals(message.epoch))return;
        Purpose purpose=purposes.get(message.token);if(purpose==null||purpose.id==null||!purpose.id.equals(message.identity))return;
        service.receive(message,epoch,owner,true,false);
    }
    private void state(ContentMessage message){
        Purpose purpose=purposes.get(message.token);if(purpose==null)return;status.accept(message);
        if(purposes.get(message.token)!=purpose)return;
        if(message.state==TransferReceiver.State.READY){if(!purpose.upload)ready.accept(purpose.token,service.library().file(purpose.id.id));release(purpose.token);}
    }
    public void disconnected(){
        UUID old=epoch;nonce=null;epoch=null;helloSent=false;purposes.clear();if(old!=null)service.disconnected(old);
    }
    public void finishCloseOnWorker(){service.finishCloseOnWorker();}
    public void close(){if(closed)return;closed=true;disconnected();service.close();network.clientReceiver(message->{});}
    private void requireConnection(){if(closed||nonce==null)throw new IllegalStateException("尚未连接内容服务");}
    private Purpose required(UUID token){Purpose p=purposes.get(token);if(p==null)throw new IllegalArgumentException("用途已结束");return p;}
    private static final class Purpose {
        final UUID token=UUID.randomUUID();final boolean upload;BlueprintIdentity id;long length;boolean sent;
        Purpose(boolean upload){this.upload=upload;}
    }
}
