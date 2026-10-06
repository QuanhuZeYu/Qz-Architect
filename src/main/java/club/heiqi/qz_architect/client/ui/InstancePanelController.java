package club.heiqi.qz_architect.client.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import club.heiqi.qz_architect.client.network.InstanceClient;
import club.heiqi.qz_architect.core.instance.Adjustment;
import club.heiqi.qz_architect.core.instance.InstanceDirectory.Code;
import club.heiqi.qz_architect.core.instance.InstanceDirectory.OperationKind;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.instance.Materials;
import club.heiqi.qz_architect.core.construction.ConstructionConfig;
import club.heiqi.qz_architect.core.instance.InstanceWireCodec;
import club.heiqi.qz_architect.core.instance.InstanceWireCodec.Detail;
import club.heiqi.qz_architect.core.instance.InstanceWireCodec.Kind;
import club.heiqi.qz_architect.core.instance.InstanceWireCodec.Occupation;
import club.heiqi.qz_architect.core.instance.InstanceWireCodec.Reply;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.space.SpatialTransform;

/** 只组织当前观察和一次交互。资格只能来自本面板的 BEGIN 回复，不由 owner/同玩家占用猜测。 */
public final class InstancePanelController implements AutoCloseable {
    public final InstanceClient client;
    private final UUID player;
    private final List<Adjustment> ordered=new ArrayList<>();
    private Runnable changed;
    private UUID selected, beginRequest, mutation, operation, operationEpoch, connectionEpoch;
    private long operationRevision;
    private OperationKind editing;
    private SpatialTransform trial;
    private String message="选择实例查看；观察不占用编辑权";
    private Confirmation confirmation;
    private boolean closed;
    private UUID materialMutation;
    private boolean materialUnknown,materialQueried;
    private long materialVersion,materialQueriedRevision,materialGeneration;
    private String materialDescription="";
    private boolean needsForce;
    private UUID controlRequest,controlQuery;
    private boolean controlUnconfirmed,controlQueried;
    private long controlStarted,controlQueriedRevision;
    private String controlAction;
    private ConstructionConfig confirmedConfig;
    private final java.util.function.BooleanSupplier sourceScope;
    private boolean sourceCurrent(){return !closed&&sourceScope.getAsBoolean();}
    private static final org.apache.logging.log4j.Logger LOG=org.apache.logging.log4j.LogManager.getLogger("QzArchitect");
    private static final class Confirmation {
        final UUID id; final long revision; final String action,text;final boolean hasItems;
        Confirmation(UUID id,long revision,String action,String text,boolean hasItems){this.id=id;this.revision=revision;this.action=action;this.text=text;this.hasItems=hasItems;}
    }
    public InstancePanelController(InstanceClient client,UUID player,Runnable changed) {this(client,player,changed,()->true);}
    public InstancePanelController(InstanceClient client,UUID player,Runnable changed,java.util.function.BooleanSupplier sourceScope) {
        this.sourceScope=Objects.requireNonNull(sourceScope);
        this.client=Objects.requireNonNull(client);this.player=Objects.requireNonNull(player);this.changed=Objects.requireNonNull(changed);
        client.onChanged(this::sync);client.onResult(this::result);
    }
    public UUID selected(){return selected;}
    public Detail detail(){return selected==null?null:client.detail(selected);}
    public String message(){return message;}
    public SpatialTransform trial(){return trial;}
    public int intentCount(){return ordered.size();}
    public OperationKind editing(){return editing;}
    public boolean waiting(){return mutation!=null||beginRequest!=null||materialMutation!=null||controlRequest!=null;}
    public boolean current(){return client.ready()&&selected!=null&&detail()!=null&&!client.detailStale(selected);}
    public boolean qualified(){
        Detail d=detail();Occupation o=d==null?null:d.operation;
        return current()&&operation!=null&&Objects.equals(operationEpoch,client.epoch())&&o!=null&&operation.equals(o.id)
            &&player.equals(o.player)&&o.revision==operationRevision&&d.facts.revision==operationRevision;
    }
    private void signal(){if(!closed)changed.run();}
    private void sync(){
        if(closed)return;
        if(!client.ready()||connectionEpoch!=null&&!Objects.equals(connectionEpoch,client.epoch())){
            clearEdit();beginRequest=null;mutation=null;controlRequest=null;controlQuery=null;controlQueried=false;materialMutation=null;materialUnknown=false;confirmation=null;message="连接已变化，请查询当前事实；旧交互已结束";
        }
        connectionEpoch=client.epoch();
        // 发送只读请求也会同步触发 changed；未收到完整目录前，缺行不等于服务端已删除目标。
        if(selected!=null&&!client.directoryUpdating()&&!client.directory().containsKey(selected)){LOG.info("ui.selection_removed instance={} directoryVersion={}",selected,client.version());selected=null;controlRequest=null;controlQuery=null;clearEdit();confirmation=null;materialMutation=null;materialUnknown=false;needsForce=false;}
        Detail d=detail();
        if(controlQueried&&(!current()||d.facts.revision!=controlQueriedRevision))controlQueried=false;
        if(materialQueried&&(!current()||d.facts.revision!=materialQueriedRevision))materialQueried=false;
        if(operation!=null&&d!=null&&!client.detailStale(selected)&&!qualified())clearEdit();
        if(confirmation!=null&&(!current()||d.facts.revision!=confirmation.revision||d.hasItems!=confirmation.hasItems))confirmation=null;
        signal();
    }
    private void result(Reply reply){
        if(closed)return;
        if(reply.request!=null&&reply.request.equals(controlQuery)){
            controlQuery=null;controlQueried=sourceCurrent()&&reply.kind==Kind.RESULT&&reply.code==Code.OK&&reply.detail!=null&&Objects.equals(selected,reply.detail.facts.id)&&current()&&reply.detail.facts.revision==detail().facts.revision;if(controlQueried)controlQueriedRevision=detail().facts.revision;
        }
        if(reply.request!=null&&reply.request.equals(controlRequest)){
            if(!sourceCurrent())return;
            LOG.info("ui.construction_result instance={} request={} action={} code={} elapsedMs={}",selected,controlRequest,controlAction,reply.code,java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-controlStarted));
            controlRequest=null;controlQueried=false;message=reply.message;sync();return;
        }
        if(reply.request!=null&&reply.request.equals(beginRequest)){
            beginRequest=null;
            if(reply.kind==Kind.RESULT&&reply.code==Code.OK&&reply.detail!=null&&reply.detail.operation!=null
                &&Objects.equals(reply.detail.facts.id,selected)&&player.equals(reply.detail.operation.player)){
                Occupation o=reply.detail.operation;operation=o.id;operationRevision=o.revision;operationEpoch=reply.epoch;editing=o.kind;
                trial=reply.detail.facts.transform;ordered.clear();
            }
            message=reply.message;
        }
        if(reply.request!=null&&reply.request.equals(mutation)){
            mutation=null;clearEdit();needsForce=reply.code==Code.NEEDS_FORCE;message=reply.code==Code.ACCEPTED?"服务端已接管取消或删除；请查询目录确认完成，尚未确认删除或持久化":reply.message;
            if(reply.code==Code.OK&&reply.detail!=null&&selected==null&&client.directory().containsKey(reply.detail.facts.id))select(reply.detail.facts.id);
        }
        sync();
    }
    private void clearEdit(){operation=null;operationEpoch=null;editing=null;trial=null;ordered.clear();}
    public void select(UUID id){
        if(waiting()||operation!=null)throw new IllegalStateException("请先结束当前编辑或查询未确认结果");
        if(selected!=null)client.unobserve(selected);
        selected=id;confirmation=null;needsForce=false;message="正在读取当前详情";client.observe(id);signal();
    }
    public String materialDescription(){return materialDescription;}
    public long materialVersion(){return materialVersion;}
    public void markMaterialUnconfirmed(){if(materialMutation!=null){materialUnknown=true;materialQueried=false;message=materialDescription+" · 已显式查询，旧操作结果未确认；不会重发";LOG.info("ui.material_query_unconfirmed request={} generation={}",materialMutation,materialGeneration);}}
    public void materialFactsQueried(){if(materialMutation!=null&&materialUnknown){materialQueried=true;materialQueriedRevision=detail().facts.revision;message=materialDescription+" · 已查询当前库存与背包，可显式结束本次等待；历史移动量仍未确认";signal();}}
    public boolean needsForce(){return needsForce;}
    public boolean dangerousConfirmation(){return confirmation!=null&&!confirmation.action.equals("scan");}
    public String confirmationLabel(){return confirmation==null?"确认操作":confirmation.action.equals("buildOn")?"确认开启建造":confirmation.action.equals("buildOff")?"确认关闭建造":confirmation.action.equals("config")?"确认修改配置":confirmation.action.equals("admin")?"确认删除":confirmation.action.equals("force")?"确认强制取消":confirmation.action.equals("cancel")?"确认取消":"确认扫描操作";}
    public boolean materialWaiting(){return materialMutation!=null;}
    public void autoDeposit(Materials.Page page){requireMaterialPage(page);if(!page.needKnown)throw new IllegalStateException("当前需求尚未确认，请刷新材料");materialDescription="按缺额投入背包材料 · 实例 "+page.instance;submitMaterial("auto_deposit",page.instance,callback->client.autoDeposit(page.instance,page.factsRevision,page.containerRevision,callback),0);}
    public void deposit(Materials.Page page,Materials.Source source,long amount){
        requireMaterialPage(page);if(source==null||!page.sources.contains(source))throw new IllegalArgumentException("请重新选择已确认的背包物品");
        materialDescription="投入 · 实例 "+page.instance+" · 背包槽位 "+source.slot+" · "+source.name+" · 物品 "+source.identity+" · damage "+source.damage+" · 请求数量 "+amount;
        submitMaterial("deposit",page.instance,callback->client.deposit(page.instance,page.factsRevision,page.containerRevision,source.slot,source.key,amount,callback),amount);
    }
    public void withdraw(Materials.Page page,Materials.Row row,long amount){
        requireMaterialPage(page);if(row==null||!page.rows.contains(row)||row.stored<=0)throw new IllegalArgumentException("请选择有库存的物品");
        materialDescription="取出 · 实例 "+page.instance+" · 物品 "+row.identity+" · damage "+row.damage+" · 请求数量 "+amount;
        submitMaterial("withdraw",page.instance,callback->client.withdraw(page.instance,page.factsRevision,page.containerRevision,row.key,amount,callback),amount);
    }
    private void requireMaterialPage(Materials.Page page){
        requireCurrent();if(!sourceCurrent()||waiting()||page==null||!selected.equals(page.instance)||page.factsRevision!=detail().facts.revision||page.locked)throw new IllegalStateException("材料快照已失效、容器锁定或已有请求等待；请查询当前事实");
        if(detail().operation!=null)throw new IllegalStateException("当前实例有编辑占用，请先结束编辑");
    }
    private void submitMaterial(String action,UUID instance,java.util.function.Function<java.util.function.Consumer<Materials.Result>,UUID> send,long amount){
        if(action.equals("auto_deposit")?amount!=0:amount<1)throw new IllegalArgumentException("数量须为正整数");final UUID epoch=client.epoch();final long started=System.nanoTime();final long generation=++materialGeneration;materialUnknown=false;materialQueried=false;
        materialMutation=send.apply(reply->{
            if(generation!=materialGeneration||!sourceCurrent()||!Objects.equals(epoch,client.epoch())||!instance.equals(selected)||!instance.equals(reply.instance))return;
            materialUnknown=reply.code==Materials.Code.UNKNOWN;materialQueried=false;materialVersion++;
            if(!materialUnknown)materialMutation=null;
            message=materialUnknown?materialDescription+" · 结果未确认，请刷新材料与背包事实；不自动重发":reply.message+" · 实际移动 "+reply.actualMoved+(action.equals("auto_deposit")?" / 服务端计划 ":" / 请求 ")+reply.requested;
            LOG.info("ui.material_result instance={} action={} code={} actualMoved={} requested={} elapsedMs={}",instance,action,reply.code,reply.actualMoved,reply.requested,java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-started));signal();
        });message=materialDescription+" · 等待服务端实际移动结果";LOG.info("ui.material_submit instance={} action={} request={} amount={}",instance,action,materialMutation,amount);signal();
    }
    public void query(){
        if(controlRequest!=null){controlUnconfirmed=true;controlQueried=false;client.markUnconfirmed(controlRequest);if(selected!=null&&client.ready())controlQuery=client.queryDetail(selected);}
        markMaterialUnconfirmed();
        if(mutation!=null)client.markUnconfirmed(mutation);
        if(beginRequest!=null)client.markUnconfirmed(beginRequest);
        client.queryDirectory();if(selected!=null&&client.ready())client.queryDetail(selected);
        message=waiting()?"结果尚未确认；正在查询当前事实，不重发修改":"正在查询当前事实";signal();
    }
    /** 已显式查询后放下旧等待；不根据当前状态推断一次旧请求的历史结果。 */
    public void endWaiting(){
        if(controlRequest!=null){if(!sourceCurrent()||!current()||!controlUnconfirmed||!controlQueried||detail().facts.revision!=controlQueriedRevision)throw new IllegalStateException("请先查询成功的当前建造事实，再结束本次等待");UUID old=controlRequest;controlRequest=null;controlQuery=null;client.forgetUnconfirmed(old);message="已结束建造或配置的本地等待；历史结果未确认，不会重发";signal();return;}
        if(materialMutation!=null){if(!sourceCurrent()||!current()||!materialUnknown||!materialQueried||detail().facts.revision!=materialQueriedRevision)throw new IllegalStateException("请先刷新材料与背包事实，再显式结束未知结果等待");materialGeneration++;client.detachMaterialMutation(materialMutation);materialMutation=null;materialUnknown=false;message="已查询当前库存并结束本次等待；历史移动量仍未确认，不会重发存取";signal();return;}
        if(beginRequest!=null||mutation!=null){
            if(beginRequest!=null)client.cancelPendingBegin(beginRequest);
            if(mutation!=null){client.markUnconfirmed(mutation);client.forgetUnconfirmed(mutation);}
            beginRequest=null;mutation=null;clearEdit();message="已结束本地等待；以当前事实为准，旧修改不会重发";signal();
        }
    }
    public void begin(OperationKind kind){
        requireCurrent();if(waiting()||operation!=null)throw new IllegalStateException("当前交互尚未结束");
        beginRequest=client.begin(selected,detail().facts.revision,kind);message="正在请求编辑资格";signal();
    }
    public void append(Adjustment intention){
        if(!qualified()||editing!=OperationKind.ADJUSTMENT||waiting())throw new IllegalStateException("尚未取得当前调整资格");
        if(ordered.size()>=InstanceWireCodec.MAX_INTENTS)throw new IllegalStateException("本次试调已达上限，请提交或放弃");
        SpatialTransform next=intention.apply(trial);ordered.add(intention);trial=next;confirmation=null;signal();
    }
    public void resetTrial(){
        if(!qualified()||waiting())throw new IllegalStateException("当前编辑资格不可用");
        ordered.clear();trial=detail().facts.transform;signal();
    }
    public void commit(){
        requireQualified(OperationKind.ADJUSTMENT);mutation=client.commit(selected,operation,operationRevision,new ArrayList<>(ordered));
        message="调整已提交，等待服务端确认";signal();
    }
    public void display(InstanceFacts.Display mode,float opacity){
        requireQualified(OperationKind.DISPLAY);
        if(!Float.isFinite(opacity)||opacity<0||opacity>1)throw new IllegalArgumentException("透明度须在0到1之间");
        mutation=client.display(selected,operation,operationRevision,mode,opacity);message="展示设置已提交，等待确认";signal();
    }
    public void abandon(){
        if(!qualified()||waiting())throw new IllegalStateException("仅可放弃当前已确认且未提交的编辑");
        mutation=client.abandon(selected,operation);message="已请求放弃本地试调";signal();
    }
    public void abandonObserved(){
        requireCurrent();Occupation observed=detail().operation;
        if(waiting()||observed==null||!player.equals(observed.player))throw new IllegalStateException("先结束本地等待并查询自己的当前编辑");
        mutation=client.abandon(selected,observed.id);message="已显式请求结束当前查询到的本人编辑";signal();
    }
    public void create(BlueprintIdentity content,long x,long y,long z,InstanceFacts.Type type){
        if(waiting()||operation!=null)throw new IllegalStateException("请先结束当前交互");
        mutation=client.create(content,x,y,z,type);message="正在校验正式蓝图并创建；缺文件将由服务端报告";signal();
    }
    public void prepareBuild(){
        requireCurrent();if(waiting()||detail().operation!=null||detail().facts.buildStopping)throw new IllegalStateException("请先结束当前操作或等待收尾");
        InstanceFacts f=detail().facts;String action=f.buildOn?"buildOff":"buildOn";
        String text=f.buildOn?"确认关闭建造？等待在途动作结果记录与材料结算后才解锁容器，保留已建世界内容、需求和完成记录；扫描可以继续。":"确认开启建造？将恢复世界内容，生存实例消耗实例库存；缺料或暂无可执行内容时仍锁定容器。扫描可与建造并行，关闭面板不会停止作业。";
        confirmation=new Confirmation(selected,f.revision,action,text+" 实例："+selected,detail().hasItems);signal();
    }
    public void prepareConfig(ConstructionConfig config){
        requireCurrent();InstanceFacts f=detail().facts;if(waiting()||detail().operation!=null||f.scan==InstanceFacts.Scan.RUNNING||f.scan==InstanceFacts.Scan.STOPPING||f.buildOn||f.buildStopping||f.containerLocked)throw new IllegalStateException("请先停止扫描与建造并等待收尾");
        confirmedConfig=config;String text="确认修改建造配置？方向 "+config.axis+(config.reverse?" 负向":" 正向")+"，区块切片 "+config.chunkSlices+"，创造强制覆盖 "+config.force+"，保留连接 "+config.retainConnections+"。";
        if(config.retainConnections!=f.construction.retainConnections)text+="保留连接信息改变后需手动重新扫描，不撤销已有世界结果。";else text+="保留现有需求与完成记录，按新配置处理剩余内容。";
        confirmation=new Confirmation(selected,f.revision,"config",text+" 实例："+selected,detail().hasItems);signal();
    }
    public void prepare(String action){
        requireCurrent();if(waiting())throw new IllegalStateException("当前修改结果尚未确认");
        if(!action.equals("scan")&&!action.equals("cancel")&&!action.equals("admin")&&!action.equals("force"))throw new IllegalArgumentException("未知确认动作");
        if(action.equals("scan")&&detail().operation!=null)throw new IllegalStateException("请先提交或放弃编辑再固定阶段");
        String description=action.equals("scan")?scanConfirmation(detail().facts.scan):action.equals("admin")?"确认以管理员权限删除该实例？":action.equals("force")?"确认强制取消该实例？":"确认取消该实例？";
        if(!action.equals("scan")){
            description+=detail().hasItems?(action.equals("cancel")?" 当前容器有物品。普通取消会要求先取空，或另行确认强制取消。":" 当前容器有物品，服务端接管操作时固定你所在的维度和坐标，容器物品将按该位置掉落。"):" 当前容器为空，没有物品需要掉落。";
            description+=" 蓝图和已建世界内容保留。接管不等于删除完成，请查询目录确认最终状态。";
        }
        description+=" 实例："+selected+"，实例维度："+detail().facts.dimension+"，锚点："+position(detail().facts.transform);
        confirmation=new Confirmation(selected,detail().facts.revision,action,description,detail().hasItems);signal();
    }
    public String confirmation(){
        if(confirmation==null)return "";
        return confirmation.text;
    }
    private static String scanConfirmation(InstanceFacts.Scan scan){
        if(scan==InstanceFacts.Scan.NOT_REQUESTED)return "确认永久结束调整并固定内容及位置，然后开始需求扫描？扫描不会自动建造。";
        if(scan==InstanceFacts.Scan.RUNNING)return "确认停止本轮需求扫描？同时关闭建造，等待在途动作结果记录和材料结算后丢弃本轮结果与进度。已建世界内容与剩余物品保留，固定内容和位置保持。";
        if(scan==InstanceFacts.Scan.AWAITING_IMPLEMENTATION)return "扫描器尚待接入，确认重新请求扫描？固定内容和位置保持。";
        return "确认手动重新扫描当前需求？扫描不会自动建造，固定内容和位置保持。";
    }
    public void dismissConfirmation(){confirmation=null;signal();}
    public void confirm(){
        requireCurrent();Confirmation c=confirmation;
        if(c==null||!c.id.equals(selected)||c.revision!=detail().facts.revision||c.hasItems!=detail().hasItems||waiting())throw new IllegalStateException("确认已失效，请查看当前详情后重新确认");
        if(c.action.equals("buildOn")||c.action.equals("buildOff")||c.action.equals("config")){
            controlStarted=System.nanoTime();controlAction=c.action;controlUnconfirmed=false;controlQueried=false;controlQuery=null;
            controlRequest=c.action.equals("config")?client.constructionConfig(c.id,c.revision,confirmedConfig):client.build(c.id,c.revision,c.action.equals("buildOn"));
            LOG.info("ui.construction_submit instance={} request={} action={} revision={}",c.id,controlRequest,c.action,c.revision);
        }
        else if(c.action.equals("force")){
            final UUID instance=c.id,epoch=client.epoch();final long generation=++materialGeneration;materialDescription=c.text;materialUnknown=false;materialQueried=false;
            materialMutation=client.forceCancel(c.id,c.revision,reply->{if(generation!=materialGeneration||!sourceCurrent()||!Objects.equals(epoch,client.epoch())||!instance.equals(selected)||!instance.equals(reply.instance))return;materialUnknown=reply.code==Materials.Code.UNKNOWN;if(!materialUnknown)materialMutation=null;needsForce=reply.code==Materials.Code.NEEDS_FORCE;materialVersion++;message=reply.code==Materials.Code.ACCEPTED?"服务端已接管强制取消与物品掉落；尚未确认删除完成，请查询目录":reply.code==Materials.Code.UNKNOWN?"强制取消结果未确认；查询当前事实，不重发":reply.message;LOG.info("ui.force_cancel_result instance={} code={}",instance,reply.code);signal();});
        }
        else if(c.action.equals("scan"))mutation=client.scan(c.id,c.revision);
        else if(c.action.equals("admin"))mutation=client.adminConfirm(c.id,c.revision);
        else mutation=client.cancel(c.id,qualified()?operation:null,c.revision);
        confirmation=null;message="已发送确认，等待当前事实";signal();
    }
    private void requireCurrent(){if(!current())throw new IllegalStateException("请先取得当前详情；过时资料不能用于确认修改");}
    private void requireQualified(OperationKind kind){if(!qualified()||editing!=kind||waiting())throw new IllegalStateException("当前编辑资格不可用或结果尚未确认");}
    public void run(Runnable action){try{action.run();}catch(IllegalArgumentException|IllegalStateException|ArithmeticException e){message=e.getMessage();signal();}}
    public static String position(SpatialTransform t){return t.anchor(SpatialTransform.Axis.X)+", "+t.anchor(SpatialTransform.Axis.Y)+", "+t.anchor(SpatialTransform.Axis.Z);}
    @Override public void close(){
        if(closed)return;
        // 不在关闭时重发已提交修改；只有这次 BEGIN 确认的当前未提交编辑可放弃。
        try{
            if(qualified()&&!waiting())client.abandon(selected,operation);
            if(beginRequest!=null)client.cancelPendingBegin(beginRequest);
        }finally{
            closed=true;client.onChanged(()->{});client.onResult(reply->{});
            if(selected!=null)client.unobserve(selected);clearEdit();changed=()->{};
        }
    }
}
