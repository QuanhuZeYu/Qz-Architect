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
    private static final class Confirmation {
        final UUID id; final long revision; final String action;
        Confirmation(UUID id,long revision,String action){this.id=id;this.revision=revision;this.action=action;}
    }
    public InstancePanelController(InstanceClient client,UUID player,Runnable changed) {
        this.client=Objects.requireNonNull(client);this.player=Objects.requireNonNull(player);this.changed=Objects.requireNonNull(changed);
        client.onChanged(this::sync);client.onResult(this::result);
    }
    public UUID selected(){return selected;}
    public Detail detail(){return selected==null?null:client.detail(selected);}
    public String message(){return message;}
    public SpatialTransform trial(){return trial;}
    public int intentCount(){return ordered.size();}
    public OperationKind editing(){return editing;}
    public boolean waiting(){return mutation!=null||beginRequest!=null;}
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
            clearEdit();beginRequest=null;mutation=null;confirmation=null;message="连接已变化，请查询当前事实；旧交互已结束";
        }
        connectionEpoch=client.epoch();
        if(selected!=null&&!client.directory().containsKey(selected)){selected=null;clearEdit();confirmation=null;}
        Detail d=detail();
        if(operation!=null&&d!=null&&!client.detailStale(selected)&&!qualified())clearEdit();
        if(confirmation!=null&&(!current()||d.facts.revision!=confirmation.revision))confirmation=null;
        signal();
    }
    private void result(Reply reply){
        if(closed)return;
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
            mutation=null;clearEdit();message=reply.message;
            if(reply.code==Code.OK&&reply.detail!=null&&selected==null&&client.directory().containsKey(reply.detail.facts.id))select(reply.detail.facts.id);
        }
        sync();
    }
    private void clearEdit(){operation=null;operationEpoch=null;editing=null;trial=null;ordered.clear();}
    public void select(UUID id){
        if(waiting()||operation!=null)throw new IllegalStateException("请先结束当前编辑或查询未确认结果");
        if(selected!=null)client.unobserve(selected);
        selected=id;confirmation=null;message="正在读取当前详情";client.observe(id);signal();
    }
    public void query(){
        if(mutation!=null)client.markUnconfirmed(mutation);
        if(beginRequest!=null)client.markUnconfirmed(beginRequest);
        client.queryDirectory();if(selected!=null&&client.ready())client.queryDetail(selected);
        message=waiting()?"结果尚未确认；正在查询当前事实，不重发修改":"正在查询当前事实";signal();
    }
    /** 已显式查询后放下旧等待；不根据当前状态推断一次旧请求的历史结果。 */
    public void endWaiting(){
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
    public void prepare(String action){
        requireCurrent();if(waiting())throw new IllegalStateException("当前修改结果尚未确认");
        if(!action.equals("scan")&&!action.equals("cancel")&&!action.equals("admin"))throw new IllegalArgumentException("未知确认动作");
        if(action.equals("scan")&&detail().operation!=null)throw new IllegalStateException("请先提交或放弃编辑再固定阶段");
        confirmation=new Confirmation(selected,detail().facts.revision,action);signal();
    }
    public String confirmation(){
        if(confirmation==null)return "";
        String position=position(detail().facts.transform);
        return (confirmation.action.equals("scan")?scanConfirmation(detail().facts.scan):
            confirmation.action.equals("admin")?"确认以管理员权限删除该实例？当前无材料容器，不涉及物品掉落；蓝图和已建世界内容保留。":
            "确认取消该实例？当前无材料容器；蓝图和已建世界内容保留。")+" 实例："+confirmation.id+"，位置："+position;
    }
    private static String scanConfirmation(InstanceFacts.Scan scan){
        if(scan==InstanceFacts.Scan.NOT_REQUESTED)return "确认永久结束调整并固定内容及位置，然后开始需求扫描？扫描不会自动建造。";
        if(scan==InstanceFacts.Scan.RUNNING)return "确认停止本轮需求扫描？世界内容不会改变，固定内容和位置保持。";
        if(scan==InstanceFacts.Scan.AWAITING_IMPLEMENTATION)return "扫描器尚待接入，确认重新请求扫描？固定内容和位置保持。";
        return "确认手动重新扫描当前需求？扫描不会自动建造，固定内容和位置保持。";
    }
    public void dismissConfirmation(){confirmation=null;signal();}
    public void confirm(){
        requireCurrent();Confirmation c=confirmation;
        if(c==null||!c.id.equals(selected)||c.revision!=detail().facts.revision||waiting())throw new IllegalStateException("确认已失效，请查看当前详情后重新确认");
        if(c.action.equals("scan"))mutation=client.scan(c.id,c.revision);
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
