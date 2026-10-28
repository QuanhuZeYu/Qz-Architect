package club.heiqi.qz_architect.client.ui;

import java.util.Collections;
import java.util.List;
import java.util.Objects;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.qz_architect.core.tool.SingleplayerSession;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.edit.SceneEditState;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;

/** 展示蓝图总需求，现场进度由实例事实提供；保留当前一页，宿主 tick 合并搜索并丢弃陈旧回执。 */
final class MaterialDemandModel implements AutoCloseable {
    final Signal<List<MaterialDemand.Row>> rows;
    final Signal<Boolean> loading,known;
    final Signal<String> problem,next;
    final Signal<Long> unresolved;
    final Signal<Integer> index;
    final SceneEditState search;
    private final InstanceInteraction instance;
    private final InstancePort port;
    private final SingleplayerSession session;
    private BlueprintIdentity content;
    private String query="",cursor;
    private int requestedIndex;
    private long version;
    private boolean pending=true,inFlight,closed,contentAvailable,active,scheduled;

    MaterialDemandModel(ScenePageContext page,InstanceInteraction instance,InstancePort port){
        this.instance=instance;this.port=port;session=port.session();
        rows=page.domain().signal(Collections.emptyList());loading=page.domain().signal(false);known=page.domain().signal(false);
        problem=page.domain().signal("");next=page.domain().signal(null);unresolved=page.domain().signal(0L);index=page.domain().signal(0);
        search=new SceneEditState(page.domain(),"");
    }
    boolean available(){InstanceFacts facts=instance.facts.get();return !closed&&instance.current()&&instance.ready.get()&&facts!=null&&facts.contentAvailable();}
    boolean canRead(){return available()&&!loading.get();}
    void poll(boolean active){
        if(closed)return;
        this.active=active;
        InstanceFacts facts=instance.facts.get();BlueprintIdentity current=facts==null?null:facts.content;
        boolean ready=facts!=null&&facts.contentAvailable();
        if(!Objects.equals(content,current)||contentAvailable!=ready){
            content=current;contentAvailable=ready;request(null,0);
        }
        if(active&&available()&&pending&&!inFlight)dispatch();
    }
    void search(String value){query=value;request(null,0);}
    void first(){request(null,0);}
    void next(){if(!loading.get()&&next.get()!=null)request(next.get(),index.get()+1);}
    private void request(String value,int page){
        if(closed)return;
        cursor=value;requestedIndex=page;version++;pending=true;
        rows.set(Collections.emptyList());next.set(null);known.set(false);problem.set("");loading.set(true);schedule();
    }
    private void schedule(){
        if(closed||scheduled)return;scheduled=true;
        port.post(()->{scheduled=false;if(!closed)poll(active);});
    }
    private void dispatch(){
        long requested=version;int page=requestedIndex;
        pending=false;inFlight=true;loading.set(true);
        try{
            session.materialDemand(instance.id,query,cursor,result->port.post(()->{
                if(closed||!instance.current())return;
                inFlight=false;
                if(requested!=version){schedule();return;}
                loading.set(false);
                if(result.success()){
                    rows.set(result.value.rows);next.set(result.value.nextCursor);unresolved.set(result.value.unresolved);index.set(page);known.set(true);
                }else problem.set(result.error);
            }));
        }catch(IllegalStateException error){inFlight=false;loading.set(false);problem.set(error.getMessage());}
    }
    @Override public void close(){if(closed)return;closed=true;version++;rows.set(Collections.emptyList());}
}
