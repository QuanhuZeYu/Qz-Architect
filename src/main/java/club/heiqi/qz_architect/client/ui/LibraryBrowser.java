package club.heiqi.qz_architect.client.ui;

import java.util.Collections;
import java.util.List;
import java.util.UUID;
import club.heiqi.qz_architect.client.ClientRuntime;
import club.heiqi.qz_architect.client.ToolController;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.tool.SingleplayerSession;
import club.heiqi.qz_architect.storage.png.PngCardReader;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.world.World;

/** 页面会话拥有异步查询与动作；回执不能复活已关闭页面或进入另一世界。 */
final class LibraryBrowser implements AutoCloseable {
    final Signal<List<PngCardReader.Summary>> cards;
    final Signal<List<InstanceFacts>> instances;
    final Signal<PngCardReader.Summary> selected;
    final Signal<UUID> selectedInstance, removeConfirm;
    final Signal<Boolean> ready, loading, operating;
    final Signal<String> queryProblem, actionProblem, notice;
    final Signal<Integer> cardPage, instancePage;
    final Signal<UUID> next;
    final long[] target;
    private final double[] look;
    private final ClientRuntime client;
    private final SingleplayerSession session;
    private final World world;
    private final EntityPlayer player;
    private final int dimension;
    private final Signal<String> sessionProblem;
    private List<InstanceFacts> instanceSnapshot;
    private String requestedSearch="";
    private UUID requestedCursor;
    private int requestedPage;
    private boolean pending=true, inFlight, closed;
    private long queryVersion;
    private UUID placedId;

    LibraryBrowser(ScenePageContext page, ClientRuntime client, long[] target, double[] look) {
        this.client=client; this.target=target.clone(); this.look=look.clone();
        Minecraft mc=Minecraft.getMinecraft(); world=mc.theWorld; player=mc.thePlayer; dimension=player.dimension; session=client.session();
        cards=page.domain().signal(Collections.emptyList()); instances=page.domain().signal(Collections.emptyList());
        selected=page.domain().signal(null); selectedInstance=page.domain().signal(null); removeConfirm=page.domain().signal(null);
        ready=page.domain().signal(false); loading=page.domain().signal(false); operating=page.domain().signal(false);
        queryProblem=page.domain().signal(""); actionProblem=page.domain().signal(""); notice=page.domain().signal(""); sessionProblem=page.domain().signal("");
        cardPage=page.domain().signal(0); instancePage=page.domain().signal(0); next=page.domain().signal(null); page.own(this);
    }

    boolean current() {
        Minecraft mc=Minecraft.getMinecraft();
        return !closed && mc.theWorld==world && mc.thePlayer==player && player.dimension==dimension && client.session()==session && (session==null || session.active());
    }

    String availability() { ready.get(); sessionProblem.get(); ToolText.track(); return ready.get()?"":ToolController.sessionProblem(session); }
    boolean actionable() { return current() && ready.get() && !operating.get(); }

    void poll() {
        if(!current())return;
        boolean wasReady=ready.get(); ready.set(session!=null && session.ready()); sessionProblem.set(session==null?"":session.problem());
        if(session!=null && instanceSnapshot!=session.instances()) {
            instanceSnapshot=session.instances(); instances.set(instanceSnapshot);
            if(instancePage.get()*32>=instanceSnapshot.size())instancePage.set(0);
            if(instance()==null) { selectedInstance.set(null); removeConfirm.set(null); }
        }
        if(!wasReady && ready.get())pending=true;
        // 输入在宿主 tick 合并；最多一个查询在途，过期结果不覆盖新搜索。
        if(pending && !inFlight && actionable())dispatchQuery();
    }

    void search(String text) { requestedSearch=text; request(null,0); }
    void refresh() { request(null,0); }
    void nextPage() { if(!loading.get() && next.get()!=null)request(next.get(),cardPage.get()+1); }
    private void request(UUID cursor,int index) {
        if(closed)return;
        requestedCursor=cursor; requestedPage=index; pending=true; queryVersion++;
        loading.set(true); queryProblem.set(""); selected.set(null); next.set(null); cards.set(Collections.emptyList());
    }
    private void dispatchQuery() {
        long version=queryVersion; UUID cursor=requestedCursor; int index=requestedPage; String search=requestedSearch;
        pending=false; inFlight=true; loading.set(true);
        try {
            session.library(search,cursor,result->client.post(()->{
                if(!current())return;
                inFlight=false;
                if(version!=queryVersion)return;
                loading.set(false);
                if(result.success()) { cards.set(result.value.cards); next.set(result.value.next); cardPage.set(index); }
                else queryProblem.set(result.error);
            }));
        } catch(IllegalStateException error) { inFlight=false; loading.set(false); queryProblem.set(error.getMessage()); }
    }

    void select(PngCardReader.Summary card) { if(actionable() && !loading.get())selected.set(card); }
    void selectInstance(UUID id) { if(actionable()){selectedInstance.set(id); removeConfirm.set(null);} }
    InstanceFacts instance() {
        UUID id=selectedInstance.get();
        if(id!=null)for(InstanceFacts facts:instances.get())if(id.equals(facts.id))return facts;
        return null;
    }
    List<InstanceFacts> visibleInstances() {
        List<InstanceFacts> values=instances.get(); int start=Math.min(instancePage.get()*32,values.size());
        return values.subList(start,Math.min(start+32,values.size()));
    }
    void turnInstances(int direction) {
        if(!actionable())return;
        int page=instancePage.get()+direction;
        if(page>=0 && (page==0 || page*32<instances.get().size())) { instancePage.set(page); selectedInstance.set(null); removeConfirm.set(null); }
    }
    void place() {
        PngCardReader.Summary card=selected.get();
        if(!actionable() || loading.get() || card==null)return;
        operating.set(true); actionProblem.set(""); notice.set("placing");
        try {
            session.place(card.identity,dimension,target,look,result->client.post(()->{
                if(!current())return;
                operating.set(false);
                if(result.success()){placedId=result.value.id; notice.set("placed"); selectedInstance.set(placedId);}
                else {notice.set(""); actionProblem.set(result.error);}
            }));
        } catch(IllegalStateException error) { operating.set(false); notice.set(""); actionProblem.set(error.getMessage()); }
    }
    void remove() {
        UUID id=selectedInstance.get();
        if(!actionable() || id==null || !id.equals(removeConfirm.get()) || instance()==null)return;
        operating.set(true); actionProblem.set(""); notice.set("removing");
        try {
            session.remove(id,result->client.post(()->{
                if(!current())return;
                operating.set(false); removeConfirm.set(null);
                if(result.success()){selectedInstance.set(null); notice.set("removed");}
                else {notice.set(""); actionProblem.set(result.error);}
            }));
        } catch(IllegalStateException error) { operating.set(false); notice.set(""); actionProblem.set(error.getMessage()); }
    }
    String message() {
        String unavailable=availability(); if(!unavailable.isEmpty())return unavailable;
        if(!actionProblem.get().isEmpty())return actionProblem.get();
        String key=notice.get();
        if(key.isEmpty())return "";
        return key.equals("placed")?ToolText.trackedText(key,PanelStyle.shortId(placedId)):ToolText.trackedText(key);
    }
    @Override public void close(){closed=true;queryVersion++;}
}
