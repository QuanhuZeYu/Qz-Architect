package club.heiqi.qz_architect.client.ui;

import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;
import club.heiqi.qz_architect.core.instance.Materials;
import club.heiqi.qz_architect.core.tool.SingleplayerSession;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;

/** 实例库存与背包只按进入、翻页和手动操作读取；精确身份与数量由服务端裁决。 */
final class MaterialSupplyModel implements AutoCloseable {
    final Signal<Materials.Page> snapshot;
    final Signal<List<Materials.Row>> rows;
    final Signal<List<Materials.Source>> sources;
    final Signal<Materials.Result> result;
    final Signal<Boolean> loading,filling,moving,backpackSelected;
    final Signal<String> problem;
    final Signal<Integer> index;
    private final InstanceInteraction instance;
    private final InstancePort port;
    private final SingleplayerSession session;
    private String cursor,requestedCursor;
    private int requestedIndex;
    private long version;
    private boolean pending=true,inFlight,active,closed;

    MaterialSupplyModel(ScenePageContext page,InstanceInteraction instance,InstancePort port){
        this.instance=instance;this.port=port;session=port.session();
        snapshot=page.domain().signal(null);rows=page.domain().signal(Collections.emptyList());
        sources=page.domain().signal(Collections.emptyList());result=page.domain().signal(null);
        loading=page.domain().signal(false);filling=page.domain().signal(false);moving=page.domain().signal(false);
        problem=page.domain().signal("");index=page.domain().signal(0);backpackSelected=page.domain().signal(true);
    }
    boolean available(){return !closed&&instance.current()&&instance.ready.get()&&instance.facts.get()!=null;}
    boolean canRead(){return available()&&!loading.get()&&!instance.operating.get();}
    boolean locked(){Materials.Page page=snapshot.get();return (page!=null&&page.locked)||instance.running()||instance.constructionBusy();}
    boolean canTransfer(){return canRead()&&snapshot.get()!=null&&!locked()&&!instance.confirming();}
    boolean hasNext(){Materials.Page page=snapshot.get();return page!=null&&page.more&&page.nextCursor!=null&&!page.nextCursor.isEmpty();}
    void poll(boolean active){
        if(closed)return;
        if(active&&!this.active&&!pending){version++;pending=true;loading.set(true);requestedCursor=cursor;requestedIndex=index.get();}
        this.active=active;
        if(active&&available()&&pending&&!inFlight&&!instance.operating.get())dispatch();
    }
    void refresh(){if(canRead()){problem.set("");result.set(null);request(cursor,index.get());}}
    void first(){if(canRead())request(null,0);}
    void next(){if(canRead()&&hasNext())request(snapshot.get().nextCursor,index.get()+1);}
    private void request(String cursor,int index){
        if(closed)return;
        requestedCursor=cursor;requestedIndex=index;version++;pending=true;loading.set(true);
        // 旧事实留在原位供阅读；loading 禁用转移，回执再按稳定键替换，避免刷新造成焦点和滚动跳动。
        poll(active);
    }
    private void dispatch(){
        long requested=version;int pageIndex=requestedIndex;String pageCursor=requestedCursor;
        pending=false;inFlight=true;loading.set(true);
        try{session.materials(instance.id,pageCursor,outcome->port.post(()->{
            if(closed||!instance.current())return;
            inFlight=false;
            if(!available()){loading.set(false);return;}
            if(requested!=version){poll(active);return;}
            loading.set(false);
            if(outcome.success()){
                Materials.Page page=outcome.value;
                cursor=pageCursor;snapshot.set(page);rows.set(page.rows);sources.set(page.sources);index.set(pageIndex);
                if(page.rows.isEmpty()&&pageIndex>0)request(null,0);
            }else problem.set(outcome.error);
        }));}catch(IllegalArgumentException|IllegalStateException error){inFlight=false;loading.set(false);problem.set(error.getMessage());}
    }
    void fill(Materials.Source source){
        instance.poll();if(!canTransfer()||source.available<=0)return;
        Materials.Page page=snapshot.get();
        transfer(true,reply->session.fillMaterial(instance.id,source.slot,source.key,page.containerRevision,reply));
    }
    void withdraw(Materials.Row row){
        instance.poll();if(!canTransfer()||row.stored<=0)return;
        Materials.Page page=snapshot.get();
        transfer(false,reply->session.withdrawMaterial(instance.id,row.key,page.containerRevision,reply));
    }
    private void transfer(boolean fill,Consumer<Consumer<SingleplayerSession.Outcome<Materials.Result>>> action){
        instance.operating.set(true);moving.set(true);filling.set(fill);problem.set("");result.set(null);
        Consumer<SingleplayerSession.Outcome<Materials.Result>> reply=outcome->port.post(()->{
            if(closed||!instance.current())return;
            instance.operating.set(false);moving.set(false);instance.poll();
            if(outcome.success())result.set(outcome.value);else problem.set(outcome.error);
            // 只刷新读事实，保留当前页及槽位；部分移动和过期失败均不重放转移命令。
            request(cursor,index.get());
        });
        try{action.accept(reply);}
        catch(IllegalArgumentException|IllegalStateException error){instance.operating.set(false);moving.set(false);problem.set(error.getMessage());request(cursor,index.get());}
    }
    @Override public void close(){if(closed)return;closed=true;version++;snapshot.set(null);rows.set(Collections.emptyList());sources.set(Collections.emptyList());}
}
