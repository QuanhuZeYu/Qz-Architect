package club.heiqi.qz_architect.client.ui;

import java.nio.file.Path;
import java.util.Collections;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.control.SceneAppearance;
import club.heiqi.uilib.ui.scene.layout.SceneLayouts;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import java.util.UUID;
import java.util.function.Consumer;
import club.heiqi.qz_architect.core.construction.ConstructionConfig;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.core.tool.SingleplayerSession;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;

/** 只提供桌面样例事实与命令结果；页面树、确认和可用性规则仍使用正式实例交互模型。 */
final class DesktopInstanceExample implements InstancePort,SingleplayerSession.Backend,AutoCloseable {
    enum Scenario { CREATIVE, SURVIVAL, RUNNING, MISSING }
    final UUID id=UUID.fromString("42c82bca-606e-4f18-9213-e5ea18ea2201");
    private final SingleplayerSession session;
    private final ScenePageContext page;
    private final boolean creative;
    private final Scenario scenario;
    private final PanelText text;
    private InstanceFacts facts;

    DesktopInstanceExample(ScenePageContext page,Path directory,Scenario scenario,PanelText text){
        this.page=page;this.scenario=scenario;this.text=text;creative=scenario!=Scenario.SURVIVAL;
        session=new SingleplayerSession(directory,page.domain()::enqueue,this);
        BlueprintIdentity content=new BlueprintIdentity(UUID.fromString("25c4a152-4898-4ac8-817e-19795728ebcf"),new byte[32]);
        long sx=24,sy=16,sz=32;
        facts=new InstanceFacts(id,UUID.fromString("e606c4c9-4bf1-43ef-9468-326e925cd483"),content,0,sx,sy,sz,1,
            InstanceFacts.Type.CREATIVE,InstanceFacts.Phase.FIXED,InstanceFacts.Scan.COMPLETE,
            SpatialTransform.identity(sx,sy,sz).move(128,64,-256),InstanceFacts.Display.TERRAIN,.75f,
            scenario==Scenario.MISSING?text.text("desktop_missing_detail"):null);
        publish();session.ready(true);
        if(scenario==Scenario.RUNNING)restore(id,result->{});
    }
    @Override public SingleplayerSession session(){return session;}
    @Override public int dimension(){return 0;}
    @Override public boolean current(){return session.active();}
    @Override public boolean creative(){return creative;}
    @Override public void post(Runnable action){page.domain().enqueue(action);}
    @Override public String materialName(MaterialDemand.Row material){return material.identity;}
    @Override public SceneNode materialIcon(ScenePageContext page,
            ReadableSignal<MaterialDemand.Row> material){
        SceneAppearance style=new SceneAppearance(page,page.theme());
        return SceneLayouts.center(style.label(()->"▧",1.5f,true)).own(style.scope);
    }
    @Override public void materialDemand(UUID instance,String query,String cursor,
            Consumer<SingleplayerSession.Outcome<MaterialDemand.Page>> reply){
        require(instance);
        if(!facts.contentAvailable()){reply.accept(SingleplayerSession.Outcome.failed(facts.contentProblem));return;}
        List<MaterialDemand.Row> rows=new ArrayList<>();
        for(String identity:new String[]{"minecraft:stone","minecraft:oak_stairs","minecraft:chest","minecraft:bed"})
            if(identity.contains(query.toLowerCase(Locale.ROOT)))rows.add(new MaterialDemand.Row(identity,0,64));
        reply.accept(SingleplayerSession.Outcome.ok(new MaterialDemand.Page(rows,false,null,0)));
    }
    void refreshLanguage(){
        if(scenario!=Scenario.MISSING||facts==null)return;
        // 本地样例错误随语言重发事实；游戏服务端错误仍保留原文。
        facts=new InstanceFacts(facts.id,facts.owner,facts.content,facts.dimension,facts.sizeX,facts.sizeY,facts.sizeZ,Math.incrementExact(facts.revision),facts.type,facts.phase,facts.scan,facts.transform,facts.display,facts.opacity,text.text("desktop_missing_detail"),facts.construction,facts.buildOn,facts.buildStopping,facts.containerLocked,facts.round,facts.resultRevision,facts.discoveredRows,facts.completedRows,facts.buildProblem);publish();
    }
    private void publish(){session.publishInstances(facts==null?Collections.emptyList():Collections.singletonList(facts));}
    private void require(UUID instance){if(facts==null||!id.equals(instance))throw new IllegalArgumentException("桌面样例实例已移除");}
    @Override public void configureConstruction(UUID instance,ConstructionConfig config,Consumer<SingleplayerSession.Outcome<UUID>> reply){
        require(instance);facts=facts.construction(config,false,false,false,null,0,0,0,"");publish();reply.accept(SingleplayerSession.Outcome.ok(id));
    }
    @Override public void move(UUID instance,long expectedRevision,long[] anchor,Consumer<SingleplayerSession.Outcome<UUID>> reply){
        require(instance);
        if(facts.revision!=expectedRevision){reply.accept(SingleplayerSession.Outcome.failed(text.text("position_changed")));return;}
        if(InstanceMovementRules.locked(facts,session)){reply.accept(SingleplayerSession.Outcome.failed(text.text("position_locked")));return;}
        facts=facts.move(anchor[0],anchor[1],anchor[2]);publish();
        session.publishRestores(Collections.emptyList());reply.accept(SingleplayerSession.Outcome.ok(id));
    }
    @Override public void remove(UUID instance,Consumer<SingleplayerSession.Outcome<UUID>> reply){
        require(instance);facts=null;publish();session.publishRestores(Collections.emptyList());reply.accept(SingleplayerSession.Outcome.ok(id));
    }
    @Override public void restore(UUID instance,Consumer<SingleplayerSession.Outcome<UUID>> reply){
        require(instance);long total=Math.multiplyExact(Math.multiplyExact(facts.sizeX,facts.sizeY),facts.sizeZ);
        session.publishRestores(Collections.singletonList(new SingleplayerSession.RestoreStatus(id,"RUNNING","",0,total)));
        reply.accept(SingleplayerSession.Outcome.ok(id));
    }
    @Override public void stopRestore(UUID instance,Consumer<SingleplayerSession.Outcome<UUID>> reply){
        require(instance);SingleplayerSession.RestoreStatus status=session.restores().get(0);
        session.publishRestores(Collections.singletonList(new SingleplayerSession.RestoreStatus(id,"CANCELLED","",status.completed,status.total)));
        reply.accept(SingleplayerSession.Outcome.ok(id));
    }
    // 预览入口不暴露这些业务动作；不创建游戏、磁盘蓝图或伪造成功回执。
    private UnsupportedOperationException unavailable(){return new UnsupportedOperationException("该动作不属于实例桌面预览");}
    @Override public void capture(int dimension,long[] first,long[] second,String name,Consumer<SingleplayerSession.Outcome<UUID>> reply){throw unavailable();}
    @Override public void library(String query,UUID cursor,Consumer<SingleplayerSession.Outcome<SingleplayerSession.LibraryPage>> reply){throw unavailable();}
    @Override public void renameBlueprint(BlueprintIdentity content,String name,Consumer<SingleplayerSession.Outcome<BlueprintIdentity>> reply){throw unavailable();}
    @Override public void deleteBlueprint(BlueprintIdentity content,Consumer<SingleplayerSession.Outcome<UUID>> reply){throw unavailable();}
    @Override public void configureDiagnostics(boolean debug,boolean efficiency,Consumer<SingleplayerSession.Outcome<UUID>> reply){throw unavailable();}
    @Override public void place(BlueprintIdentity content,int dimension,long[] target,double[] look,Consumer<SingleplayerSession.Outcome<InstanceFacts>> reply){throw unavailable();}
    @Override public void close(){session.close();}
}
