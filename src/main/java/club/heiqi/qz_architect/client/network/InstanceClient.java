package club.heiqi.qz_architect.client.network;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import club.heiqi.qz_architect.core.instance.Adjustment;
import club.heiqi.qz_architect.core.instance.ScanResults;
import club.heiqi.qz_architect.core.instance.Materials;
import club.heiqi.qz_architect.core.instance.InstanceDirectory;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.instance.InstanceWireCodec;
import club.heiqi.qz_architect.core.instance.InstanceWireCodec.Action;
import club.heiqi.qz_architect.core.instance.InstanceWireCodec.Detail;
import club.heiqi.qz_architect.core.instance.InstanceWireCodec.Kind;
import club.heiqi.qz_architect.core.instance.InstanceWireCodec.Reply;
import club.heiqi.qz_architect.core.instance.InstanceWireCodec.Request;
import club.heiqi.qz_architect.core.instance.InstanceWireCodec.Row;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.platform.forge.network.InstanceNetwork;

/** 客户端宿主线程上的当前事实端点。没有历史回复、修改重试或断线交互重放。 */
public final class InstanceClient {
    public static final int MAX_PENDING=128;
    public static final class Pending {
        public final Request request;
        private UUID creationToken;private boolean unconfirmed;
        Pending(Request request){this.request=request;}
        public UUID creationToken(){return creationToken;}
        public boolean unconfirmed(){return unconfirmed;}
    }
    private final Consumer<Request> sender;
    private final Consumer<Runnable> mailbox;
    private final Map<UUID,Row> directory=new LinkedHashMap<>();
    private final Map<UUID,Detail> details=new LinkedHashMap<>();
    private final Map<UUID,Pending> pending=new LinkedHashMap<>();
    private final Map<UUID,Consumer<club.heiqi.qz_architect.core.instance.PreviewCompletions.Page>> previewCallbacks=new LinkedHashMap<>();
    private final Map<UUID,Long> failedDetails=new LinkedHashMap<>();
    private final Map<UUID,Consumer<ScanResults.Page>> scanCallbacks=new LinkedHashMap<>();
    private final Map<UUID,Consumer<Materials.Page>> materialPages=new LinkedHashMap<>();
    private final Map<UUID,Consumer<Materials.Result>> materialActions=new LinkedHashMap<>();
    private final Set<UUID> observed=new LinkedHashSet<>();
    private final Map<UUID,Integer> worldObserved=new LinkedHashMap<>();
    private final Map<UUID,Runnable> changeSubscriptions=new LinkedHashMap<>();
    private final Map<UUID,Consumer<Reply>> resultSubscriptions=new LinkedHashMap<>();
    public interface Subscription extends AutoCloseable { @Override void close(); }
    private final Set<UUID> staleDetails=new HashSet<>(), refreshNeeded=new LinkedHashSet<>();
    private Assembly assembly;private long directorySequence;private String refreshError;
    private final Set<UUID> cancelledBegins=new HashSet<>();
    private static final class Assembly {
        final Reply first;final Map<Integer,List<Row>> parts=new LinkedHashMap<>();
        Assembly(Reply first){this.first=first;}
    }
    private Consumer<Reply> resultListener=reply -> {};
    private Runnable changed=()->{};
    private volatile long generation;
    private boolean connected,directoryKnown;private UUID epoch,hello;private long directoryVersion=-1;
    public InstanceClient(InstanceNetwork network,Consumer<Runnable> clientHostMailbox){
        this(Objects.requireNonNull(network)::sendRequest,clientHostMailbox);
        network.clientReceiver(this::receive);
    }
    /** 正式传输/宿主接缝：UI模型只组织当前事实，Forge通道仍由上面的装配入口真实发送。 */
    public InstanceClient(Consumer<Request> sender,Consumer<Runnable> clientHostMailbox){
        this.sender=Objects.requireNonNull(sender);mailbox=Objects.requireNonNull(clientHostMailbox);
    }
    public void onChanged(Runnable listener){changed=Objects.requireNonNull(listener);}
    public void onResult(Consumer<Reply> listener){resultListener=Objects.requireNonNull(listener);}
    /** 独立用途的订阅不占用面板的单消费者槽；关闭只解除自己的订阅。 */
    public Subscription subscribeChanged(Runnable listener){UUID id=UUID.randomUUID();changeSubscriptions.put(id,Objects.requireNonNull(listener));return ()->changeSubscriptions.remove(id);}
    public Subscription subscribeResults(Consumer<Reply> listener){UUID id=UUID.randomUUID();resultSubscriptions.put(id,Objects.requireNonNull(listener));return ()->resultSubscriptions.remove(id);}
    private void notifyChanged(){notifyOne(changed);for(Runnable listener:new ArrayList<>(changeSubscriptions.values()))notifyOne(listener);}
    private static void notifyOne(Runnable listener){try{listener.run();}catch(RuntimeException failure){org.apache.logging.log4j.LogManager.getLogger("Qz-Architect").error("实例事实订阅通知失败 listener="+listener.getClass().getName(),failure);}}
    private void notifyResult(Reply reply){notifyOne(()->resultListener.accept(reply));for(Consumer<Reply> listener:new ArrayList<>(resultSubscriptions.values()))notifyOne(()->listener.accept(reply));}
    private boolean needed(UUID id){return observed.contains(id)||worldObserved.containsKey(id);}
    private Set<UUID> demands(){Set<UUID> all=new LinkedHashSet<>(observed);all.addAll(worldObserved.keySet());return all;}
    public Subscription observeWorld(UUID id){
        Objects.requireNonNull(id);long acquiredGeneration=generation;boolean first=!needed(id);
        worldObserved.put(id,worldObserved.getOrDefault(id,0)+1);
        if(first){refreshNeeded.add(id);drainRefresh();}
        return new Subscription(){private boolean closed;public void close(){if(closed)return;closed=true;if(acquiredGeneration!=generation)return;
            Integer count=worldObserved.get(id);if(count==null)return;if(count==1)worldObserved.remove(id);else worldObserved.put(id,count-1);releaseDetail(id);}};
    }
    private void releaseDetail(UUID id){if(!needed(id)){details.remove(id);staleDetails.remove(id);refreshNeeded.remove(id);}notifyChanged();}
    /** 失败用途停住后由显式重试唤醒；不会由tick重复发请求。 */
    public void retryWorld(UUID id){if(!needed(id))return;failedDetails.remove(id);refreshNeeded.add(id);drainRefresh();}
    public boolean ready(){return connected&&epoch!=null;}
    public UUID epoch(){return epoch;}
    public long version(){return directoryVersion;}
    public boolean directoryUpdating(){
        if(!ready())return true;
        if(!directoryKnown||assembly!=null)return true;
        for(Pending request:pending.values())if(request.request.action==Action.DIRECTORY)return true;
        return false;
    }
    public String refreshError(){return refreshError;}
    public Map<UUID,Row> directory(){return Collections.unmodifiableMap(new LinkedHashMap<>(directory));}
    public Detail detail(UUID id){return details.get(id);}
    public boolean detailStale(UUID id){Row row=directory.get(id);Detail d=details.get(id);return row==null||d==null||d.facts.revision<row.revision||staleDetails.contains(id);}
    public Map<UUID,Pending> pending(){return Collections.unmodifiableMap(new LinkedHashMap<>(pending));}
    /** 由父连接生命周期在客户端宿主调用，不由回复自行建立连接。 */
    public void connected(){reset();connected=true;handshake();}
    public void disconnected(){reset();connected=false;notifyChanged();}
    private void reset(){generation++;epoch=null;hello=null;directoryVersion=-1;directoryKnown=false;directory.clear();details.clear();pending.clear();scanCallbacks.clear();previewCallbacks.clear();failedDetails.clear();materialPages.clear();materialActions.clear();observed.clear();worldObserved.clear();staleDetails.clear();refreshNeeded.clear();assembly=null;directorySequence=0;refreshError=null;cancelledBegins.clear();}
    /** 服务端还在恢复时，用户再次显式查询可重发只读握手；不恢复任何修改。 */
    public UUID handshake(){
        if(!connected)throw new IllegalStateException("连接已结束");
        if(hello!=null&&pending.containsKey(hello))return hello;
        UUID request=UUID.randomUUID();hello=request;
        send(new Request(Action.HELLO,UUID.randomUUID(),request,null,null,0,0,0,0,null,null,null,null,0,null));return request;
    }
    public UUID previewCompletions(UUID instance,UUID round,long revision,long x,long y,long z,long cursor,Consumer<club.heiqi.qz_architect.core.instance.PreviewCompletions.Page> callback){
        requireReady();if(!previewCallbacks.isEmpty())throw new IllegalStateException("局部完成用途已有在途查询");
        UUID id=UUID.randomUUID();Request request=new Request(Action.PREVIEW_COMPLETIONS,epoch,id,instance,null,revision,x,y,z,null,null,null,null,0,null,round,cursor,-1);
        previewCallbacks.put(id,Objects.requireNonNull(callback));try{send(request);}catch(RuntimeException e){previewCallbacks.remove(id);pending.remove(id);throw e;}return id;
    }
    public void detachPreviewCompletions(UUID request){if(previewCallbacks.remove(request)!=null){pending.remove(request);if(ready())sender.accept(new Request(Action.CANCEL_PREVIEW_COMPLETIONS,epoch,UUID.randomUUID(),null,request,0,0,0,0,null,null,null,null,0,null));}}
    /** 返回本轮完成账本，cursor为全部结果的绝对行序号；坐标是蓝图坐标。 */
    public UUID scanResults(UUID instance,UUID artifact,long cursor,int filter,Consumer<ScanResults.Page> callback){
        requireReady();Objects.requireNonNull(instance);Objects.requireNonNull(callback);ScanResults.filter(filter);
        if(pending.size()>=MAX_PENDING)throw new IllegalStateException("当前等待回复已满");
        UUID request=UUID.randomUUID();Row row=directory.get(instance);long revision=row==null?0:row.revision;
        Request message=new Request(Action.SCAN_RESULTS,epoch,request,instance,null,revision,0,0,0,null,null,null,null,0,null,artifact,cursor,filter);
        scanCallbacks.put(request,callback);try{send(message);}catch(RuntimeException failure){scanCallbacks.remove(request);pending.remove(request);throw failure;}return request;
    }
    /** 结束只读结果用途；不停止扫描、不取消已接管的业务操作。 */
    public void detachScanResults(UUID request){
        Consumer<ScanResults.Page> callback=scanCallbacks.remove(request);Pending prior=pending.remove(request);
        if(callback!=null&&prior!=null&&ready())sender.accept(new Request(Action.CANCEL_RESULTS,epoch,UUID.randomUUID(),null,request,0,0,0,0,null,null,null,null,0,null));
    }
    public UUID materials(UUID instance,UUID artifact,String cursor,String query,Consumer<Materials.Page> callback){
        requireReady();UUID id=UUID.randomUUID();Request request=new Request(Action.MATERIALS,epoch,id,Objects.requireNonNull(instance),null,0,0,0,0,null,null,null,null,0,null,artifact,0,-1);request.keyCursor=cursor==null?"":cursor;request.query=query==null?"":query;materialPages.put(id,Objects.requireNonNull(callback));try{send(request);}catch(RuntimeException error){materialPages.remove(id);pending.remove(id);throw error;}return id;
    }
    public void detachMaterials(UUID id){if(materialPages.remove(id)!=null){pending.remove(id);if(ready())sender.accept(new Request(Action.CANCEL_RESULTS,epoch,UUID.randomUUID(),null,id,0,0,0,0,null,null,null,null,0,null));}}
    /** 仅结束本地回调用途；已经接管的真实转移不可撤销，迟到回复不再安装。 */
    public void detachMaterialMutation(UUID request){materialActions.remove(request);pending.remove(request);}
    public UUID deposit(UUID instance,long factsRevision,long containerRevision,int slot,String expectedKey,long amount,Consumer<Materials.Result> callback){return materialAction(Action.DEPOSIT,instance,factsRevision,containerRevision,slot,expectedKey,amount,callback);}
    public UUID withdraw(UUID instance,long factsRevision,long containerRevision,String key,long amount,Consumer<Materials.Result> callback){return materialAction(Action.WITHDRAW,instance,factsRevision,containerRevision,0,key,amount,callback);}
    public UUID autoDeposit(UUID instance,long factsRevision,long containerRevision,Consumer<Materials.Result> callback){return materialAction(Action.AUTO_DEPOSIT,instance,factsRevision,containerRevision,0,"",0,callback);}
    public UUID forceCancel(UUID instance,long factsRevision,Consumer<Materials.Result> callback){return materialAction(Action.FORCE_CANCEL,instance,factsRevision,0,0,"",0,callback);}
    private UUID materialAction(Action action,UUID instance,long factsRevision,long revision,int slot,String key,long amount,Consumer<Materials.Result> callback){
        requireReady();UUID id=UUID.randomUUID();Request request=new Request(action,epoch,id,instance,null,factsRevision,0,0,0,null,null,null,null,0,null);request.containerRevision=revision;request.slot=slot;request.materialKey=key;request.amount=amount;materialActions.put(id,Objects.requireNonNull(callback));try{send(request);}catch(RuntimeException error){materialActions.remove(id);throw error;}return id;
    }
    public UUID queryDirectory(){if(!ready())return handshake();return request(Action.DIRECTORY,null,null,0,0,0,0,null,null,null,null,0,null);}
    public UUID queryDetail(UUID id){
        requireReady();failedDetails.remove(id);for(Pending p:pending.values())if(p.request.action==Action.DETAIL&&Objects.equals(p.request.instance,id)&&!p.unconfirmed)return p.request.request;
        return request(Action.DETAIL,id,null,0,0,0,0,null,null,null,null,0,null);
    }
    public UUID observe(UUID id){
        observed.add(Objects.requireNonNull(id));
        // 点选目标来自服务端，但目录可能仍在握手或等待完整快照；保留观察需求，快照安装后只读取得详情。
        if(directoryUpdating()){refreshNeeded.add(id);return null;}
        return queryDetail(id);
    }
    public void unobserve(UUID id){observed.remove(id);releaseDetail(id);}
    public UUID create(BlueprintIdentity content,long x,long y,long z,InstanceFacts.Type type){return request(Action.CREATE,null,null,0,x,y,z,content,type,null,null,0,null);}
    public UUID begin(UUID id,long revision,InstanceDirectory.OperationKind kind){return request(Action.BEGIN,id,null,revision,0,0,0,null,null,kind,null,0,null);}
    public UUID commit(UUID id,UUID operation,long revision,List<Adjustment> ordered){return request(Action.COMMIT,id,operation,revision,0,0,0,null,null,null,null,0,ordered);}
    public UUID display(UUID id,UUID operation,long revision,InstanceFacts.Display display,float opacity){return request(Action.DISPLAY,id,operation,revision,0,0,0,null,null,null,display,opacity,null);}
    public UUID abandon(UUID id,UUID operation){return request(Action.ABANDON,id,operation,0,0,0,0,null,null,null,null,0,null);}
    /** 界面结束尚在途的BEGIN。确定取得操作身份后只结束该操作，绝不重发BEGIN。 */
    public void cancelPendingBegin(UUID request){
        Pending p=pending.get(request);if(p!=null&&p.request.action==Action.BEGIN)cancelledBegins.add(request);
    }
    public UUID build(UUID instance,long factsRevision,boolean enabled){requireReady();UUID id=UUID.randomUUID();Request message=new Request(Action.BUILD,epoch,id,instance,null,factsRevision,0,0,0,null,null,null,null,0,null);message.buildEnabled=enabled;send(message);return id;}
    public UUID constructionConfig(UUID instance,long factsRevision,club.heiqi.qz_architect.core.construction.ConstructionConfig config){requireReady();UUID id=UUID.randomUUID();Request message=new Request(Action.CONSTRUCTION_CONFIG,epoch,id,instance,null,factsRevision,0,0,0,null,null,null,null,0,null);message.construction=Objects.requireNonNull(config);send(message);return id;}
    public UUID scan(UUID id,long revision){return request(Action.SCAN,id,null,revision,0,0,0,null,null,null,null,0,null);}
    public UUID cancel(UUID id,UUID operation,long revision){return request(Action.CANCEL,id,operation,revision,0,0,0,null,null,null,null,0,null);}
    /** UI必须先展示当前身份/位置及掉落去向的确认；权限仍由service真实actor裁决。 */
    public UUID adminConfirm(UUID id,long revision){return request(Action.ADMIN_CONFIRM,id,null,revision,0,0,0,null,null,null,null,0,null);}
    public UUID cancelCreation(UUID createRequest){
        Pending p=pending.get(createRequest);if(p==null||p.request.action!=Action.CREATE||p.creationToken==null)throw new IllegalStateException("尚未取得当前创建意图身份，请查询目录确认状态");
        return request(Action.CANCEL_CREATE,null,p.creationToken,0,0,0,0,null,null,null,null,0,null);
    }
    /** 通信结果不明是当前交互状态，显式查询只读事实，不重新发起修改。 */
    public void markUnconfirmed(UUID request){Pending p=pending.get(request);if(p!=null){p.unconfirmed=true;notifyChanged();}}
    public void forgetUnconfirmed(UUID request){Pending p=pending.get(request);if(p!=null&&p.unconfirmed){pending.remove(request);cancelledBegins.remove(request);drainRefresh();notifyChanged();}}
    private UUID request(Action action,UUID id,UUID operation,long revision,long x,long y,long z,BlueprintIdentity content,
        InstanceFacts.Type type,InstanceDirectory.OperationKind kind,InstanceFacts.Display display,float opacity,List<Adjustment> ordered){
        requireReady();UUID request=UUID.randomUUID();send(new Request(action,epoch,request,id,operation,revision,x,y,z,content,type,kind,display,opacity,ordered));return request;
    }
    private void requireReady(){if(!ready())throw new IllegalStateException("实例连接尚未握手，先查询目录");}
    private void send(Request request){
        if(pending.size()>=MAX_PENDING)throw new IllegalStateException("当前等待回复已满；请显式查询未确认状态后结束等待");
        Pending p=new Pending(request);pending.put(request.request,p);
        try{sender.accept(request);}catch(RuntimeException e){p.unconfirmed=true;notifyChanged();throw e;}notifyChanged();
    }
    public void receive(Reply reply){long receivedGeneration=generation;mailbox.accept(()->{if(receivedGeneration==generation&&connected)apply(reply);});}
    private void apply(Reply reply){
        Pending p=reply.request==null?null:pending.get(reply.request);
        if(reply.kind==Kind.WELCOME){
            if(p==null||p.request.action!=Action.HELLO||!reply.request.equals(hello))return;
            pending.remove(reply.request);hello=null;epoch=reply.epoch;notifyChanged();return;
        }
        if(epoch==null){
            if(reply.kind==Kind.ERROR&&p!=null&&p.request.action==Action.HELLO&&reply.epoch.equals(p.request.epoch)){
                pending.remove(reply.request);hello=null;notifyResult(reply);notifyChanged();
            }return;
        }
        if(!epoch.equals(reply.epoch))return;
        if(reply.kind==Kind.DIRECTORY){
            if(reply.request!=null&&(p==null||p.request.action!=Action.DIRECTORY))return;
            receiveDirectory(reply);notifyChanged();return;
        }
        if(p==null)return;
        if(p.request.action==Action.PREVIEW_COMPLETIONS){
            pending.remove(reply.request);Consumer<club.heiqi.qz_architect.core.instance.PreviewCompletions.Page> callback=previewCallbacks.remove(reply.request);if(callback==null)return;
            club.heiqi.qz_architect.core.instance.PreviewCompletions.Page page=reply.kind==Kind.PREVIEW_COMPLETIONS?reply.previewCompletions:club.heiqi.qz_architect.core.instance.PreviewCompletions.unavailable(p.request.instance,p.request.artifact,p.request.revision,p.request.x,p.request.y,p.request.z,ScanResults.Availability.FAILED,reply.message==null?"局部完成读取失败":reply.message);
            if(!p.request.instance.equals(page.instance)||p.request.x!=page.x||p.request.y!=page.y||p.request.z!=page.z)return;
            callback.accept(page);drainRefresh();return;
        }
        if(p.request.action==Action.MATERIALS){
            pending.remove(reply.request);Consumer<Materials.Page> callback=materialPages.remove(reply.request);if(callback==null)return;
            if(reply.kind==Kind.MATERIALS&&p.request.instance.equals(reply.materials.instance)&&directory.containsKey(p.request.instance)){
                Materials.Page page=reply.materials;Row current=directory.get(p.request.instance);if(current.revision!=page.factsRevision)page=new Materials.Page(page.instance,page.artifact,page.containerRevision,page.factsRevision,ScanResults.Availability.STALE,false,false,page.hasItems,page.locked,page.nextCursor,"材料结果已过时，请刷新",page.persistenceProblem,Collections.emptyList(),Collections.emptyList());callback.accept(page);
            }else{
                Row current=directory.get(p.request.instance);callback.accept(new Materials.Page(p.request.instance,p.request.artifact,0,current==null?1:current.revision,current==null?ScanResults.Availability.NOT_FOUND:ScanResults.Availability.FAILED,false,false,false,true,"",reply.message==null?"查询未能取得一致材料快照，请刷新":reply.message,"",Collections.emptyList(),Collections.emptyList()));
            }return;
        }
        if(p.request.action==Action.DEPOSIT||p.request.action==Action.WITHDRAW||p.request.action==Action.FORCE_CANCEL){
            pending.remove(reply.request);Consumer<Materials.Result> callback=materialActions.remove(reply.request);if(callback!=null)callback.accept(reply.kind==Kind.MATERIAL_RESULT?reply.materialResult:new Materials.Result(p.request.instance,Materials.Code.UNKNOWN,0,p.request.amount,0,reply.message==null?"结果未确认，请查询当前库存":reply.message));return;
        }
        if(p.request.action==Action.SCAN_RESULTS){
            pending.remove(reply.request);Consumer<ScanResults.Page> callback=scanCallbacks.remove(reply.request);
            if(callback==null)return;
            Row current=directory.get(p.request.instance);
            if(current==null){callback.accept(ScanResults.unavailable(p.request.instance,null,ScanResults.Availability.NOT_FOUND,p.request.cursor,"实例已移除"));return;}
            ScanResults.Page page=reply.kind==Kind.SCAN_RESULTS?reply.scanResults:ScanResults.unavailable(p.request.instance,p.request.artifact,ScanResults.Availability.FAILED,p.request.cursor,reply.message==null?"扫描结果取得失败":reply.message);
            if(!p.request.instance.equals(page.instance))return;
            if(current.revision!=p.request.revision)page=ScanResults.unavailable(p.request.instance,page.artifact,ScanResults.Availability.STALE,p.request.cursor,"实例事实已更新，请刷新详情后重新查询");
            callback.accept(page);return;
        }
        if(reply.kind==Kind.ACCEPTED){p.creationToken=reply.token;notifyChanged();return;}
        pending.remove(reply.request);
        if(p.request.action==Action.DIRECTORY&&assembly!=null&&Objects.equals(assembly.first.request,reply.request))assembly=null;
        boolean cleanup=cancelledBegins.remove(reply.request);
        if(cleanup&&p.request.action==Action.BEGIN&&reply.code==InstanceDirectory.Code.OK&&reply.detail!=null
            &&p.request.instance.equals(reply.detail.facts.id)&&reply.detail.operation!=null
            &&epoch.equals(reply.detail.operation.connection)&&p.request.operationKind==reply.detail.operation.kind){
            // BEGIN回复先释放自己的槽，结束已确定的当前操作优先于自动只读刷新。
            try{abandon(p.request.instance,reply.detail.operation.id);}
            catch(RuntimeException e){refreshError="结束交互结果未确认，请查询当前实例："+e.getMessage();}
        }
        if(reply.version>=directoryVersion){
            // 当前回复也建立版本下界，旧目录不能覆盖已经确认的新事实。
            directoryVersion=reply.version;
            if(reply.code==InstanceDirectory.Code.NOT_FOUND&&p.request.instance!=null){
                UUID id=p.request.instance;directory.remove(id);details.remove(id);observed.remove(id);worldObserved.remove(id);clearInstancePending(id);
            }else if(reply.detail!=null){
                Detail d=reply.detail;Row row=directory.get(d.facts.id);Detail prior=details.get(d.facts.id);
                // 成功 CREATE 是新实例的权威事实，可先于广播目录到达；普通迟到详情仍不得复活已移除实例。
                if((row!=null&&d.facts.revision>=row.revision||p.request.action==Action.CREATE&&reply.code==InstanceDirectory.Code.OK)&&(prior==null||d.facts.revision>=prior.facts.revision)){
                    directory.put(d.facts.id,new Row(d.facts));if(needed(d.facts.id)){details.put(d.facts.id,d);staleDetails.remove(d.facts.id);}
                }
            }
        }
        if(p.request.action==Action.CANCEL_CREATE&&reply.code==InstanceDirectory.Code.OK){
            pending.values().removeIf(waiting->Objects.equals(waiting.creationToken,p.request.operation));
        }
        if(p.request.action==Action.DETAIL&&(reply.kind==Kind.ERROR||reply.code!=InstanceDirectory.Code.OK)){Row row=directory.get(p.request.instance);if(row!=null)failedDetails.put(row.id,row.revision);refreshNeeded.remove(p.request.instance);refreshError=reply.message;}
        drainRefresh();notifyResult(reply);notifyChanged();
    }
    private void receiveDirectory(Reply reply){
        if(reply.version<directoryVersion||reply.sequence<directorySequence){
            retireDirectory(reply.request);drainRefresh();return;
        }
        if(reply.sequence>directorySequence){
            directorySequence=reply.sequence;assembly=new Assembly(reply);
        }else if(assembly==null||!assembly.first.snapshot.equals(reply.snapshot)){retireDirectory(reply.request);drainRefresh();return;}
        Reply first=assembly.first;
        if(first.version!=reply.version||first.partCount!=reply.partCount
            ||!Objects.equals(first.request,reply.request)||!Objects.equals(first.changed,reply.changed)){
            refreshError="目录分片身份矛盾，请显式重新查询";retireDirectory(first.request);retireDirectory(reply.request);assembly=null;return;
        }
        if(assembly.parts.containsKey(reply.partIndex))return;
        assembly.parts.put(reply.partIndex,reply.rows);
        // 被新完整快照替换的在途快照，其占用通知也不能漏掉；只保存当前观察需求。
        if(reply.changed!=null&&needed(reply.changed)){
            staleDetails.add(reply.changed);refreshNeeded.add(reply.changed);
        }
        if(assembly.parts.size()!=reply.partCount)return;
        Map<UUID,Row> complete=new LinkedHashMap<>();
        for(int index=0;index<reply.partCount;index++)for(Row row:assembly.parts.get(index)){
            if(complete.put(row.id,row)!=null){refreshError="目录分片含重复实例，请显式重新查询";retireDirectory(first.request);assembly=null;return;}
        }
        assembly=null;
        // 新权威完整快照已满足只读目录用途，退休被取代的旧查询，避免它永久阻塞详情。
        pending.values().removeIf(p->p.request.action==Action.DIRECTORY);
        applyDirectory(complete,reply.version);drainRefresh();
    }
    private void retireDirectory(UUID request){
        Pending waiting=pending.get(request);
        if(waiting!=null&&waiting.request.action==Action.DIRECTORY)pending.remove(request);
        if(assembly!=null&&Objects.equals(assembly.first.request,request))assembly=null;
    }
    private void applyDirectory(Map<UUID,Row> complete,long version){
        if(version<directoryVersion)return;directoryVersion=version;directoryKnown=true;
        Set<UUID> previous=new HashSet<>(directory.keySet());directory.clear();directory.putAll(complete);
        previous.removeAll(directory.keySet());for(UUID id:previous){details.remove(id);observed.remove(id);worldObserved.remove(id);clearInstancePending(id);}
        details.keySet().retainAll(directory.keySet());
        staleDetails.retainAll(directory.keySet());refreshNeeded.retainAll(demands());
        for(UUID id:demands())if(directory.containsKey(id)&&detailStale(id)&&!Objects.equals(failedDetails.get(id),directory.get(id).revision))refreshNeeded.add(id);
    }
    /** 自动只读刷新受当前等待槽限制；满槽只保留需求，回复释放槽后继续。 */
    private void drainRefresh(){
        if(directoryUpdating())return;
        for(UUID id:new ArrayList<>(refreshNeeded)){
            if(pending.size()>=MAX_PENDING)break;
            if(!needed(id)||!directory.containsKey(id)){refreshNeeded.remove(id);continue;}
            boolean inFlight=false;
            for(Pending p:pending.values())if(p.request.action==Action.DETAIL&&id.equals(p.request.instance)){inFlight=true;break;}
            if(inFlight)continue;
            refreshNeeded.remove(id);
            try{queryDetail(id);refreshError=null;}
            catch(RuntimeException e){refreshNeeded.add(id);staleDetails.add(id);refreshError="详情取得未确认："+e.getMessage();break;}
        }
    }
    private void clearInstancePending(UUID id){
        failedDetails.remove(id);for(Pending p:new ArrayList<>(pending.values()))if(id.equals(p.request.instance)&&p.request.action==Action.PREVIEW_COMPLETIONS)detachPreviewCompletions(p.request.request);
        for(Pending p:new ArrayList<>(pending.values()))if(id.equals(p.request.instance)&&p.request.action==Action.SCAN_RESULTS)detachScanResults(p.request.request);
        for(Pending p:new ArrayList<>(pending.values()))if(id.equals(p.request.instance)){if(p.request.action==Action.MATERIALS)detachMaterials(p.request.request);else materialActions.remove(p.request.request);}
        pending.values().removeIf(p->id.equals(p.request.instance));cancelledBegins.retainAll(pending.keySet());
        staleDetails.remove(id);refreshNeeded.remove(id);
    }
}
