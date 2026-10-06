package club.heiqi.qz_architect.core.transfer;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;

/** 按请求读本体并send；宿主负责连接权限。FIFO最多16等待，单个在途。
 * 宿主线程调用connected/request/disconnect及回投，不保存历史断线黑名单。
 */
public final class TransferSender {
    public interface Source extends AutoCloseable {
        long length();
        void read(long offset,byte[] bytes) throws IOException;
        @Override void close() throws IOException;
    }
    public interface Sources { Source open(UUID connection,BlueprintIdentity identity) throws IOException; }
    public interface Transport {
        void send(UUID connection,BlueprintIdentity identity,UUID request,long offset,byte[] bytes,byte[] sha256);
        void failed(UUID connection,BlueprintIdentity identity,UUID request,String reason,boolean retryable);
    }
    private final Sources sources;private final Transport transport;private final Executor executor;private final Consumer<Runnable> mailbox;
    private final Map<UUID,Object> connected=new HashMap<>();
    private final ArrayDeque<Request> waiting=new ArrayDeque<>();
    private boolean busy;
    public TransferSender(Sources sources,Transport transport,Executor executor,Consumer<Runnable> mailbox){
        this.sources=sources;this.transport=transport;this.executor=executor;this.mailbox=mailbox;
    }
    public void connected(UUID connection){connected.put(connection,new Object());}
    public void close(){connected.clear();waiting.clear();}
    public void disconnect(UUID connection){connected.remove(connection);waiting.removeIf(request->request.connection.equals(connection));}
    public void request(UUID connection,BlueprintIdentity identity,UUID request,TransferReceiver.Range range){
        Object epoch=connected.get(connection);if(epoch==null)return;
        if(range.offset<0||range.length<=0||range.length>1024*1024){transport.failed(connection,identity,request,"传输片范围无效",false);return;}
        if(waiting.size()>=16){transport.failed(connection,identity,request,"发送等待队列已满，请间隔重试",true);return;}
        waiting.addLast(new Request(connection,epoch,identity,request,range));next();
    }
    private void next(){
        if(busy)return;Request request;
        do{request=waiting.pollFirst();if(request==null)return;}while(connected.get(request.connection)!=request.epoch);
        Request current=request;busy=true;
        try{executor.execute(()->{
            byte[] bytes=null,hash=null;String failure=null;
            try(Source source=sources.open(current.connection,current.identity)){
                if(current.range.offset>source.length()-current.range.length)throw new IOException("请求范围超过本体");
                bytes=new byte[current.range.length];source.read(current.range.offset,bytes);hash=sha256(bytes);
            }catch(IOException|RuntimeException e){failure=e.getClass().getSimpleName()+"："+e.getMessage();}
            byte[] data=bytes,checksum=hash;String reason=failure;
            mailbox.accept(()->{
                busy=false;
                try{if(connected.get(current.connection)==current.epoch){
                    if(reason==null)transport.send(current.connection,current.identity,current.request,current.range.offset,data,checksum);
                    else transport.failed(current.connection,current.identity,current.request,reason,false);
                }}finally{next();}
            });
        });}catch(RejectedExecutionException e){busy=false;
            try{transport.failed(current.connection,current.identity,current.request,"发送队列已满，请手动重试",false);}finally{next();}
        }
    }
    private static byte[] sha256(byte[] bytes){try{return MessageDigest.getInstance("SHA-256").digest(bytes);}
        catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}}
    private static final class Request {
        final UUID connection,request;final Object epoch;final BlueprintIdentity identity;final TransferReceiver.Range range;
        Request(UUID connection,Object epoch,BlueprintIdentity identity,UUID request,TransferReceiver.Range range){
            this.connection=connection;this.epoch=epoch;this.identity=identity;this.request=request;this.range=range;
        }
    }
}
