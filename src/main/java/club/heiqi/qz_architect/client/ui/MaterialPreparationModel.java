package club.heiqi.qz_architect.client.ui;

import java.util.Collections;
import java.util.List;
import java.util.Objects;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.instance.Materials;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.material.MaterialPreparation;
import club.heiqi.qz_architect.core.tool.SingleplayerSession;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.edit.SceneEditState;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;

/** 查询与选择归备料页；库存回读触发按页更新，临时忙碌保留旧卡片与数量草稿。 */
final class MaterialPreparationModel implements AutoCloseable {
    final Signal<List<MaterialPreparation.Item>> rows;
    final Signal<MaterialPreparation.Page> snapshot;
    final Signal<MaterialPreparation.Item> selected;
    final Signal<MaterialPreparation.Filter> filter;
    final Signal<Boolean> loading,known;
    final Signal<String> problem,next;
    final Signal<Long> unresolved;
    final Signal<Integer> index;
    final SceneEditState search,amount;
    private final InstanceInteraction instance;
    private final MaterialSupplyModel supply;
    private final InstancePort port;
    private final SingleplayerSession session;
    private BlueprintIdentity content;
    private String query="",cursor,requestedCursor;
    private int requestedIndex;
    private long version;
    private Materials.Page stockSnapshot;
    private boolean pending=true,inFlight,closed,contentAvailable,active,scheduled;
    MaterialPreparationModel(ScenePageContext page,InstanceInteraction instance,MaterialSupplyModel supply,InstancePort port){
        this.instance=instance;this.supply=supply;this.port=port;session=port.session();
        rows=page.domain().signal(Collections.emptyList());snapshot=page.domain().signal(null);selected=page.domain().signal(null);
        filter=page.domain().signal(MaterialPreparation.Filter.ALL);loading=page.domain().signal(false);known=page.domain().signal(false);
        problem=page.domain().signal("");next=page.domain().signal(null);unresolved=page.domain().signal(0L);index=page.domain().signal(0);
        search=new SceneEditState(page.domain(),"");amount=new SceneEditState(page.domain(),"1");
    }
    boolean available(){InstanceFacts facts=instance.facts.get();return !closed&&instance.current()&&instance.ready.get()&&facts!=null&&facts.contentAvailable();}
    boolean canRead(){return available()&&!loading.get();}
    boolean canTransfer(){MaterialPreparation.Page page=snapshot.get();return canRead()&&page!=null&&!page.locked&&supply.canTransfer();}
    boolean canCreate(){return canTransfer()&&supply.creative();}
    void poll(boolean active){
        if(closed)return;this.active=active;
        InstanceFacts facts=instance.facts.get();BlueprintIdentity current=facts==null?null:facts.content;
        boolean ready=facts!=null&&facts.contentAvailable();
        Materials.Page stock=supply.snapshot.get();
        if(!Objects.equals(content,current)||contentAvailable!=ready){
            content=current;contentAvailable=ready;stockSnapshot=stock;request(null,0,true);
        }else if(stock!=stockSnapshot){stockSnapshot=stock;refresh();}
        if(active&&available()&&pending&&!inFlight&&!instance.operating.get())dispatch();
    }
    void search(String value){query=value;request(null,0,true);}
    void filter(MaterialPreparation.Filter value){if(filter.get()!=value){filter.set(value);request(null,0,true);}}
    void first(){request(null,0,true);}
    // 库存回读可能晚于新查询输入；沿用最新请求意图，避免旧页游标覆盖新查询。
    void refresh(){request(requestedCursor,requestedIndex,false);}
    void next(){if(canRead()&&next.get()!=null)request(next.get(),index.get()+1,true);}
    void select(MaterialPreparation.Item item){
        MaterialPreparation.Item old=selected.get();selected.set(item);
        if(old==null||!old.key.equals(item.key))amount.reset(Long.toString(Math.max(1,supply.creative()?item.missing:item.loadable())));
    }
    long quantity(){
        String value=amount.text().get();if(value.isEmpty()||value.length()>19)return 0;
        for(int i=0;i<value.length();i++)if(value.charAt(i)<'0'||value.charAt(i)>'9')return 0;
        try{return Long.parseLong(value);}catch(NumberFormatException failure){return 0;}
    }
    void replenish(MaterialPreparation.Item item,long quantity){if(canTransfer()&&quantity>0&&item.loadable()>0)supply.replenish(item,snapshot.get().containerRevision,quantity);}
    void create(MaterialPreparation.Item item,long quantity){if(canCreate()&&quantity>0&&item.missing>0)supply.create(item,snapshot.get().containerRevision,quantity);}
    void withdraw(MaterialPreparation.Item item,long quantity){if(canTransfer()&&quantity>0&&item.stored>0)supply.withdraw(item,snapshot.get().containerRevision,quantity);}
    private void request(String value,int page,boolean clear){
        if(closed)return;requestedCursor=value;requestedIndex=page;version++;pending=true;loading.set(true);problem.set("");
        if(clear){rows.set(Collections.emptyList());snapshot.set(null);selected.set(null);next.set(null);known.set(false);}
        schedule();
    }
    private void schedule(){
        if(closed||scheduled)return;scheduled=true;
        port.post(()->{scheduled=false;if(!closed)poll(active);});
    }
    private void dispatch(){
        long requested=version;int pageIndex=requestedIndex;String pageCursor=requestedCursor;
        pending=false;inFlight=true;loading.set(true);
        try{session.materialPreparation(instance.id,query,filter.get(),pageCursor,outcome->port.post(()->{
            if(closed||!instance.current())return;inFlight=false;
            if(requested!=version){schedule();return;}
            loading.set(false);
            if(!outcome.success()){problem.set(outcome.error);return;}
            MaterialPreparation.Page page=outcome.value;cursor=pageCursor;rows.set(page.rows);snapshot.set(page);
            next.set(page.nextCursor);unresolved.set(page.unresolved);index.set(pageIndex);known.set(true);
            MaterialPreparation.Item selection=selected.get();
            if(selection!=null){
                MaterialPreparation.Item replacement=null;
                for(MaterialPreparation.Item item:page.rows)if(item.key.equals(selection.key)){replacement=item;break;}
                selected.set(replacement);
            }
            if(page.rows.isEmpty()&&pageIndex>0)request(null,0,true);
        }));}catch(IllegalArgumentException|IllegalStateException failure){inFlight=false;loading.set(false);problem.set(failure.getMessage());}
    }
    @Override public void close(){if(closed)return;closed=true;version++;rows.set(Collections.emptyList());snapshot.set(null);selected.set(null);}
}
