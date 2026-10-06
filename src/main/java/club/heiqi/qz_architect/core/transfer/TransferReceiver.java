package club.heiqi.qz_architect.core.transfer;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;

/** 每接收端一份。业务状态仅宿主线程变更，磁盘操作交注入的有界顺序executor。
 * pump由宿主时间预算驱动；没有tick/网络类型、没有后台线程或历史创建重放。
 */
public final class TransferReceiver {
    public enum State { WAITING, RECEIVING, VERIFYING, READY, STOPPED, FAILED }
    public interface Store extends AutoCloseable {
        Range missing(int chunkSize) throws IOException;
        void save(long offset,byte[] bytes,byte[] checksum) throws IOException;
        long verifiedBytes();
        void publish(UUID authenticatedOwner) throws IOException;
        void discardInvalid() throws IOException;
        @Override void close() throws IOException;
    }
    public interface Stores {
        Store open(BlueprintIdentity identity,long length) throws IOException;
        void clearResume(BlueprintIdentity identity,long length) throws IOException;
    }
    public interface Transport { void request(UUID connection,BlueprintIdentity identity,UUID request,Range range); }
    public interface Listener { void changed(Demand demand,State state,long verifiedBytes,String reason); }
    public static final class Range {
        public final long offset;public final int length;
        public Range(long offset,int length){this.offset=offset;this.length=length;}
    }
    public static final class RetryableChunkException extends IOException {
        private static final long serialVersionUID=1L;
        public RetryableChunkException(String reason,Throwable cause){super(reason,cause);}
    }
    public static final class InvalidContentException extends IOException {
        private static final long serialVersionUID=1L;
        public InvalidContentException(String reason,Throwable cause){super(reason,cause);}
    }
    public static final class Demand {
        public final UUID token=UUID.randomUUID(),connection,authenticatedOwner;
        public final String purpose;
        public final BlueprintIdentity identity;
        private Demand(UUID connection,UUID owner,String purpose,BlueprintIdentity identity){
            this.connection=connection;authenticatedOwner=owner;this.purpose=purpose;this.identity=identity;
        }
    }
    private final Stores stores;
    private final Transport transport;
    private final Listener listener;
    private final Executor executor;
    private final Consumer<Runnable> mailbox;
    private final Map<BlueprintIdentity,Entry> entries=new LinkedHashMap<>();
    private boolean diskBusy;
    private volatile boolean closed;
    private final java.util.concurrent.atomic.AtomicInteger pendingTasks=new java.util.concurrent.atomic.AtomicInteger();
    private final java.util.concurrent.CompletableFuture<Void> closeFinished=new java.util.concurrent.CompletableFuture<>();
    private final java.util.Set<Store> ownedStores=java.util.concurrent.ConcurrentHashMap.newKeySet();
    private int chunkSize=64*1024,failureLimit=3;
    private long timeoutNanos=5_000_000_000L,retryNanos=1_000_000_000L;
    public TransferReceiver(Stores stores,Transport transport,Listener listener,Executor executor,Consumer<Runnable> mailbox){
        this.stores=Objects.requireNonNull(stores);this.transport=Objects.requireNonNull(transport);this.listener=Objects.requireNonNull(listener);
        this.executor=Objects.requireNonNull(executor);this.mailbox=Objects.requireNonNull(mailbox);
    }
    public void configure(int chunkSize,int failureLimit,long timeoutNanos,long retryNanos){
        if(chunkSize<=0||chunkSize>1024*1024||failureLimit<=0||timeoutNanos<=0||retryNanos<0)throw new IllegalArgumentException("传输参数无效");
        this.chunkSize=chunkSize;this.failureLimit=failureLimit;this.timeoutNanos=timeoutNanos;this.retryNanos=retryNanos;
    }
    /** identity/length由本次连接的来源查询确认；owner由认证会话提供，绝不取上传文件字段。 */
    public Demand acquire(UUID connection,UUID authenticatedOwner,String purpose,BlueprintIdentity identity,long length){
        if(closed)throw new IllegalStateException("接收端已关闭");
        if(length<=0)throw new IllegalArgumentException("本体长度无效");
        for(Entry e:entries.values())if(e.identity.id.equals(identity.id)&&!e.identity.equals(identity))throw new IllegalArgumentException("同UUID不同本体，拒绝替换");
        Entry entry=entries.get(identity);
        if(entry==null){
            if(entries.size()>=128)throw new IllegalStateException("当前接收端内容状态达到128项上限");
            entry=new Entry(identity,length);entries.put(identity,entry);
        }
        if(entry.demands.size()>=128)throw new IllegalStateException("同内容用途达到128项上限");
        if(entry.length!=length)throw new IllegalArgumentException("同本体长度冲突");
        Demand demand=new Demand(Objects.requireNonNull(connection),Objects.requireNonNull(authenticatedOwner),Objects.requireNonNull(purpose),identity);
        entry.demands.put(demand.token,demand);
        if(entry.state==State.STOPPED)entry.state=State.WAITING;
        listener.changed(demand,entry.state,entry.verified,entry.reason);return demand;
    }
    public void release(Demand demand){
        Entry entry=entries.get(demand.identity);if(entry==null||entry.demands.remove(demand.token)!=demand)return;
        if(entry.demands.isEmpty()&&entry.state!=State.READY&&entry.state!=State.FAILED){
            entry.state=State.STOPPED;entry.request=null;entry.generation++;
        }
    }
    public void disconnect(UUID connection){
        for(Entry entry:entries.values())for(Demand demand:new ArrayList<>(entry.demands.values()))
            if(demand.connection.equals(connection))release(demand);
        // request归属已经断开的来源时换有效来源，其他用途仍持续。
        for(Entry entry:entries.values())if(connection.equals(entry.requestConnection)){
            entry.request=null;entry.requestConnection=null;
            if(!entry.demands.isEmpty()&&entry.state==State.RECEIVING)entry.state=State.WAITING;
        }
    }
    public void manualRetry(BlueprintIdentity identity){
        Entry entry=required(identity);if(entry.state!=State.FAILED||entry.cleanRequested)return;
        entry.reason="";entry.failures=0;entry.request=null;entry.generation++;entry.retryAt=0;
        entry.state=entry.demands.isEmpty()?State.STOPPED:State.WAITING;notify(entry);
    }
    /** 宿主先验证本端管理员权限；只排队清理续传，现存需求停在FAILED等待手动重试。 */
    public void cleanResume(BlueprintIdentity identity){
        Entry entry=required(identity);entry.generation++;entry.request=null;entry.cleanRequested=true;
        entry.state=State.FAILED;entry.reason="续传资料正在清理，请手动重试";notify(entry);
    }
    public State state(BlueprintIdentity identity){return required(identity).state;}
    public long verifiedBytes(BlueprintIdentity identity){return required(identity).verified;}
    /** 只发一个有界磁盘任务；FAILED不会因新需求或常规pump自动恢复。 */
    public void pump(long nowNanos){
        if(closed)return;
        for(Entry e:entries.values())if(e.state==State.RECEIVING&&e.request!=null&&nowNanos-e.sentAt>=timeoutNanos)
            failedAttempt(e,"等待片段超时",nowNanos);
        if(diskBusy)return;
        for(Entry e:entries.values())if(e.cleanRequested){clearResume(e);return;}
        // 接收端只等待一片响应，磁盘在途不丢掉另一片响应。
        for(Entry e:entries.values())if(e.state==State.RECEIVING&&e.request!=null)return;
        entries.values().removeIf(e->e.demands.isEmpty()&&e.store==null&&(e.state==State.STOPPED||e.state==State.READY));
        for(Entry entry:entries.values()){
            if(entry.demands.isEmpty()&&entry.store!=null){closeStore(entry);return;}
            if(entry.state!=State.WAITING||entry.demands.isEmpty()||nowNanos<entry.retryAt)continue;
            prepare(entry,nowNanos);return;
        }
    }
    private void prepare(Entry entry,long now){
        long generation=entry.generation;int size=chunkSize;diskBusy=true;
        submit(()->{
            Store store=entry.store;boolean created=store==null;
            try{
                if(created){store=stores.open(entry.identity,entry.length);ownedStores.add(store);}
                if(closed){store.close();ownedStores.remove(store);return;}
                Range range=store.missing(size);long verified=store.verifiedBytes();Store result=store;
                mailbox.accept(()->{
                    diskBusy=false;if(closed)return;entry.store=result;entry.verified=verified;
                    if(generation!=entry.generation||entry.demands.isEmpty())return;
                    if(range==null){publish(entry);return;}
                    if(range.offset<0||range.length<=0||range.length>size||range.offset>entry.length-range.length){
                        terminal(entry,"续传存储返回无效范围");return;
                    }
                    Demand demand=entry.demands.values().iterator().next();
                    entry.range=range;entry.request=UUID.randomUUID();entry.requestConnection=demand.connection;
                    UUID request=entry.request,connection=entry.requestConnection;
                    entry.state=State.RECEIVING;entry.sentAt=System.nanoTime();notify(entry);
                    // listener可同步解除用途/断线/清理；通知之后不能继续使用旧请求。
                    if(entries.get(entry.identity)!=entry||generation!=entry.generation||entry.state!=State.RECEIVING
                        ||!Objects.equals(entry.request,request)||!Objects.equals(entry.requestConnection,connection))return;
                    boolean ownsConnection=false;
                    for(Demand current:entry.demands.values())if(current.connection.equals(connection)){ownsConnection=true;break;}
                    if(!ownsConnection){entry.request=null;entry.state=entry.demands.isEmpty()?State.STOPPED:State.WAITING;return;}
                    try{transport.request(connection,entry.identity,request,range);}
                    catch(RuntimeException e){terminal(entry,"传输入口异常："+e.getMessage());}
                });
            }catch(IOException|RuntimeException e){Store bad=store;
                if(created&&bad!=null)try{bad.close();}catch(IOException close){e.addSuppressed(close);}finally{ownedStores.remove(bad);}
                mailbox.accept(()->{diskBusy=false;terminal(entry,"接收端不能读取续传资料："+e.getMessage());});
            }
        },entry);
    }
    public void receive(BlueprintIdentity identity,UUID connection,UUID request,long offset,byte[] bytes,byte[] checksum,long now){
        Entry entry=entries.get(identity);
        if(closed||entry==null||entry.state!=State.RECEIVING||!Objects.equals(entry.request,request)
            ||!Objects.equals(entry.requestConnection,connection))return;
        if(entry.range.offset!=offset||entry.range.length!=bytes.length||checksum.length!=32){failedAttempt(entry,"片段范围或校验格式不符",now);return;}
        if(diskBusy)return;
        byte[] data=bytes.clone(),hash=checksum.clone();long generation=entry.generation;
        Store savingStore=entry.store;
        entry.request=null;entry.state=State.WAITING;diskBusy=true;
        submit(()->{try{
            savingStore.save(offset,data,hash);long verified=savingStore.verifiedBytes();
            mailbox.accept(()->{diskBusy=false;entry.verified=verified;
                if(generation==entry.generation&&!entry.demands.isEmpty()){entry.failures=0;entry.reason="";notify(entry);}});
        }catch(RetryableChunkException e){mailbox.accept(()->{diskBusy=false;if(generation==entry.generation)failedAttempt(entry,e.getMessage(),now);});}
        catch(IOException e){
            // append可能只留下半尾；不能在同一个store后面继续写。后台关句柄，手动重试重新open修整日志。
            try{savingStore.close();}catch(IOException close){e.addSuppressed(close);}finally{ownedStores.remove(savingStore);}
            mailbox.accept(()->{diskBusy=false;
                if(entries.get(entry.identity)==entry&&entry.store==savingStore)entry.store=null;
                if(generation==entry.generation)terminal(entry,"接收端不能写入："+e.getMessage());
            });
        }
        catch(RuntimeException e){mailbox.accept(()->{diskBusy=false;terminal(entry,"接收片段内部异常："+e.getMessage());});}},entry);
    }
    public void sourceFailure(BlueprintIdentity identity,UUID request,String reason,boolean retryable,long now){
        Entry entry=entries.get(identity);if(entry==null||!Objects.equals(entry.request,request))return;
        if(retryable)failedAttempt(entry,reason,now);else terminal(entry,reason);
    }
    private void failedAttempt(Entry entry,String reason,long now){
        entry.request=null;entry.failures++;entry.reason=reason;
        entry.state=entry.failures>=failureLimit?State.FAILED:State.WAITING;entry.retryAt=now+retryNanos;notify(entry);
    }
    private void terminal(Entry entry,String reason){entry.request=null;entry.state=State.FAILED;entry.reason=reason;notify(entry);}
    private void publish(Entry entry){
        if(diskBusy||entry.demands.isEmpty())return;
        UUID owner=entry.demands.values().iterator().next().authenticatedOwner;long generation=entry.generation;
        diskBusy=true;entry.state=State.VERIFYING;
        try{notify(entry);}catch(RuntimeException e){diskBusy=false;throw e;}
        // busy只保留给仍有效的实际提交；同步取消不能将接收端永久锁在忙状态。
        if(entries.get(entry.identity)!=entry||generation!=entry.generation||entry.state!=State.VERIFYING||entry.demands.isEmpty()){
            diskBusy=false;return;
        }
        submit(()->{try{
            // 排队尚未开工时取消只保留有效续传。通过此检查后进入publish IO，后来的取消不回滚正式卡片。
            // 后台仅读volatile代次，不读取宿主用途Map；取消仍回投解除busy，让其它内容推进。
            if(closed||generation!=entry.generation){mailbox.accept(()->diskBusy=false);return;}
            entry.store.publish(owner);
            mailbox.accept(()->{diskBusy=false;if(generation!=entry.generation||entry.demands.isEmpty())return;
                entry.state=State.READY;entry.reason="";entry.request=null;notify(entry);
                // 只通知尚有效用途；READY不执行实例操作，后台用途由宿主在回调中解除。
            });
        }catch(InvalidContentException e){try{entry.store.discardInvalid();}catch(IOException cleanup){e.addSuppressed(cleanup);}finally{ownedStores.remove(entry.store);}
            mailbox.accept(()->{diskBusy=false;entry.store=null;entry.verified=0;terminal(entry,e.getMessage());});}
        catch(IOException|RuntimeException e){mailbox.accept(()->{diskBusy=false;terminal(entry,"正式入库失败："+e.getMessage());});}},entry);
    }
    private void clearResume(Entry entry){
        Store store=entry.store;entry.store=null;diskBusy=true;
        if(!submit(()->{try{
            if(store!=null){store.close();ownedStores.remove(store);}stores.clearResume(entry.identity,entry.length);
            mailbox.accept(()->{diskBusy=false;entry.cleanRequested=false;entry.verified=0;terminal(entry,"续传资料已清理，请手动重试");});
        }catch(IOException|RuntimeException e){mailbox.accept(()->{diskBusy=false;entry.cleanRequested=false;terminal(entry,"清理续传失败："+e.getMessage());});}},entry)){entry.store=store;entry.cleanRequested=false;}
    }
    private void closeStore(Entry entry){
        Store store=entry.store;entry.store=null;diskBusy=true;
        if(!submit(()->{try{store.close();ownedStores.remove(store);mailbox.accept(()->{diskBusy=false;});}
            catch(IOException e){mailbox.accept(()->{diskBusy=false;terminal(entry,"关闭续传资料失败："+e.getMessage());});}},entry))entry.store=store;
    }
    private boolean submit(Runnable task,Entry entry){
        pendingTasks.incrementAndGet();
        try{executor.execute(()->{try{task.run();}finally{if(pendingTasks.decrementAndGet()==0)finishCloseOnWorker();}});return true;}
        catch(RejectedExecutionException e){pendingTasks.decrementAndGet();diskBusy=false;terminal(entry,"接收队列已满，请手动重试");return false;}
    }
    /** 宿主必须在shutdown共享顺序executor前调用。队尾关句柄，不删有效续传或正式内容。 */
    public java.util.concurrent.CompletableFuture<Void> close(){
        if(closed)return closeFinished;closed=true;
        for(Entry e:entries.values()){e.generation++;e.demands.clear();e.request=null;}
        entries.clear();
        if(pendingTasks.get()==0){
            try{executor.execute(this::finishCloseOnWorker);}
            catch(RejectedExecutionException e){
                // 队列已满：宿主executor.afterExecute在现有后台任务结束时调用finishCloseOnWorker。
                // 保留关闭需求，不在宿主文件IO，不另造线程或无限重试。
            }
        }
        return closeFinished;
    }
    /** 仅共享顺序worker的afterExecute调用；不依赖宿主停止后的mailbox。 */
    public void finishCloseOnWorker(){
        if(!closed||pendingTasks.get()!=0||closeFinished.isDone())return;
        IOException failure=null;
        for(Store store:ownedStores){try{store.close();}catch(IOException e){if(failure==null)failure=e;else failure.addSuppressed(e);}}
        ownedStores.clear();
        if(failure!=null)closeFinished.completeExceptionally(failure);else closeFinished.complete(null);
    }
    private void notify(Entry entry){
        if(closed)return;for(Demand demand:new ArrayList<>(entry.demands.values()))
        if(entry.demands.get(demand.token)==demand)listener.changed(demand,entry.state,entry.verified,entry.reason);}
    private Entry required(BlueprintIdentity identity){Entry entry=entries.get(identity);if(entry==null)throw new IllegalArgumentException("未知传输");return entry;}
    private static final class Entry {
        final BlueprintIdentity identity;final long length;
        final Map<UUID,Demand> demands=new LinkedHashMap<>();
        boolean cleanRequested;
        Store store;State state=State.WAITING;long verified,retryAt,sentAt;volatile long generation;int failures;
        UUID request,requestConnection;Range range;String reason="";
        Entry(BlueprintIdentity identity,long length){this.identity=identity;this.length=length;}
    }
}
