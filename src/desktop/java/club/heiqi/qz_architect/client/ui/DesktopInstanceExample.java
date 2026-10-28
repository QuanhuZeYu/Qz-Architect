package club.heiqi.qz_architect.client.ui;

import java.nio.file.Path;
import java.util.Collections;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.qz_architect.core.instance.MaterialContainer;
import club.heiqi.qz_architect.core.instance.Materials;
import club.heiqi.qz_architect.core.instance.ScanResults;
import java.util.UUID;
import java.util.function.Consumer;
import club.heiqi.qz_architect.core.construction.ConstructionConfig;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.core.tool.SingleplayerSession;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;

/** 提供桌面样例事实与命令结果，页面树、确认和可用性规则复用正式实例交互模型。 */
final class DesktopInstanceExample implements InstancePort,SingleplayerSession.Backend,AutoCloseable {
    enum Scenario { CREATIVE, SURVIVAL, RUNNING, MISSING }
    final UUID id=UUID.fromString("42c82bca-606e-4f18-9213-e5ea18ea2201");
    private final SingleplayerSession session;
    private final ScenePageContext page;
    private final club.heiqi.uilib.ui.scene.image.ImageService images;
    private static final club.heiqi.uilib.ui.scene.image.ImageSource SAMPLE_ICON=club.heiqi.uilib.ui.scene.image.ImageSource.bitmap(
        new club.heiqi.uilib.ui.scene.image.ImageContent(2,2,new byte[]{(byte)160,(byte)160,(byte)160,(byte)255,
            (byte)128,(byte)128,(byte)128,(byte)255,(byte)128,(byte)128,(byte)128,(byte)255,
            (byte)96,(byte)96,(byte)96,(byte)255}));
    private final boolean creative;
    private final Scenario scenario;
    private final PanelText text;
    private InstanceFacts facts;
    private final MaterialContainer inventory=new MaterialContainer();
    private final Materials.Source[] backpack=new Materials.Source[Materials.MAX_SOURCES];

    DesktopInstanceExample(ScenePageContext page,Path directory,Scenario scenario,PanelText text,club.heiqi.uilib.ui.scene.image.ImageService images){
        this.page=page;this.images=images;this.scenario=scenario;this.text=text;creative=scenario!=Scenario.SURVIVAL;
        session=new SingleplayerSession(directory,page.domain()::enqueue,this);
        BlueprintIdentity content=new BlueprintIdentity(UUID.fromString("25c4a152-4898-4ac8-817e-19795728ebcf"),new byte[32]);
        long sx=24,sy=16,sz=32;
        facts=new InstanceFacts(id,UUID.fromString("e606c4c9-4bf1-43ef-9468-326e925cd483"),content,0,sx,sy,sz,1,
            InstanceFacts.Type.CREATIVE,InstanceFacts.Phase.FIXED,InstanceFacts.Scan.COMPLETE,
            SpatialTransform.identity(sx,sy,sz).move(128,64,-256),InstanceFacts.Display.TERRAIN,.75f,
            scenario==Scenario.MISSING?text.text("desktop_missing_detail"):null);
        seedMaterials();publish();session.ready(true);
        if(scenario==Scenario.RUNNING)restore(id,result->{});
    }
    @Override public SingleplayerSession session(){return session;}
    @Override public int dimension(){return 0;}
    @Override public boolean current(){return session.active();}
    @Override public boolean creative(){return creative;}
    @Override public void post(Runnable action){page.domain().enqueue(action);}
    @Override public String materialName(MaterialDemand.Row material){return material.identity;}
    @Override public club.heiqi.uilib.ui.scene.image.ImageService images(){return images;}
    @Override public club.heiqi.uilib.ui.scene.image.ImageSource materialImage(MaterialDemand.Row material){return SAMPLE_ICON;}
    @Override public void materialDemand(UUID instance,String query,String cursor,
            Consumer<SingleplayerSession.Outcome<MaterialDemand.Page>> reply){
        require(instance);
        if(!facts.contentAvailable()){reply.accept(SingleplayerSession.Outcome.failed(facts.contentProblem));return;}
        List<MaterialDemand.Row> rows=new ArrayList<>();
        for(String identity:new String[]{"minecraft:stone","minecraft:oak_stairs","minecraft:chest","minecraft:bed"})
            if(identity.contains(query.toLowerCase(Locale.ROOT)))rows.add(new MaterialDemand.Row(identity,0,256));
        reply.accept(SingleplayerSession.Outcome.ok(new MaterialDemand.Page(rows,false,null,0)));
    }
    /** 初始化样例库存与背包，供正式页面和会话呈现装填、取回与分页。 */
    private void seedMaterials(){
        String[] identities={"stone","cobblestone","dirt","sand","gravel","glass","chest","bed","oak_stairs","planks",
            "log","torch","brick","stonebrick","furnace","ladder","rail","redstone","iron_ingot","gold_ingot"};
        for(int i=0;i<identities.length;i++){
            String identity="minecraft:"+identities[i];
            inventory.add(new MaterialContainer.Key(identity,identity,0,null),128+i);
        }
        for(int slot=0;slot<backpack.length;slot++){
            String identity="minecraft:"+identities[slot%identities.length],key=identity+(slot==12?":tagged":"");
            backpack[slot]=new Materials.Source(slot,key,identity,0,slot==12,identity,slot%3==0?16:64);
        }
    }
    @Override public void materials(UUID instance,String cursor,Consumer<SingleplayerSession.Outcome<Materials.Page>> reply){
        require(instance);int offset=cursor==null||cursor.isEmpty()?0:Integer.parseInt(cursor.split(":")[1]);
        List<Materials.Row> rows=new ArrayList<>();int visited=0;boolean more=false;
        for(MaterialContainer.Entry entry:inventory.entries()){
            if(visited++<offset)continue;
            if(rows.size()==Materials.MAX_ROWS){more=true;break;}
            rows.add(new Materials.Row(entry.item.key,entry.item.identity,entry.item.damage,entry.item.hasData(),0,entry.count));
        }
        List<Materials.Source> sources=new ArrayList<>();for(Materials.Source source:backpack)if(source!=null)sources.add(source);
        reply.accept(SingleplayerSession.Outcome.ok(new Materials.Page(id,null,inventory.revision(),facts.revision,
            ScanResults.Availability.READY,false,more,!inventory.empty(),false,more?inventory.revision()+":"+(offset+rows.size()):"", "","",rows,sources)));
    }
    @Override public void fillMaterial(UUID instance,int slot,String key,long revision,Consumer<SingleplayerSession.Outcome<Materials.Result>> reply){
        require(instance);Materials.Source source=backpack[slot];
        if(revision!=inventory.revision()||source==null||!source.key.equals(key)){
            reply.accept(SingleplayerSession.Outcome.failed(text.text("supply_changed")));return;
        }
        inventory.add(new MaterialContainer.Key(source.key,source.identity,source.damage,source.hasTag?new byte[]{1}:null),source.available);
        backpack[slot]=null;reply.accept(SingleplayerSession.Outcome.ok(new Materials.Result(id,Materials.Code.OK,
            source.available,source.available,inventory.revision(),"")));
    }
    @Override public void replenishMaterials(UUID instance,long revision,Consumer<SingleplayerSession.Outcome<Materials.Result>> reply){
        require(instance);
        if(revision!=inventory.revision()){reply.accept(SingleplayerSession.Outcome.failed(text.text("supply_changed")));return;}
        materialDemand(instance,"",null,outcome->{
            if(!outcome.success()){reply.accept(SingleplayerSession.Outcome.failed(outcome.error));return;}
            long requested=0,moved=0;
            for(MaterialDemand.Row row:outcome.value.rows){
                MaterialContainer.Entry stored=inventory.entry(row.identity);
                long need=Math.max(0,row.count-(stored==null?0:stored.count));requested+=need;
                for(int slot=0;slot<backpack.length&&need>0;slot++){
                    Materials.Source source=backpack[slot];
                    if(source==null||source.hasTag||source.damage!=row.damage||!source.identity.equals(row.identity))continue;
                    int amount=(int)Math.min(need,source.available);
                    inventory.add(new MaterialContainer.Key(source.key,source.identity,source.damage,null),amount);
                    backpack[slot]=amount==source.available?null:new Materials.Source(slot,source.key,source.identity,source.damage,false,source.name,source.available-amount);
                    need-=amount;moved+=amount;
                }
            }
            reply.accept(SingleplayerSession.Outcome.ok(new Materials.Result(id,moved==requested?Materials.Code.OK:Materials.Code.PARTIAL,
                moved,requested,inventory.revision(),"")));
        });
    }
    @Override public void withdrawMaterial(UUID instance,String key,long revision,Consumer<SingleplayerSession.Outcome<Materials.Result>> reply){
        require(instance);MaterialContainer.Entry entry=inventory.entry(key);
        if(revision!=inventory.revision()||entry==null){reply.accept(SingleplayerSession.Outcome.failed(text.text("supply_changed")));return;}
        int requested=(int)Math.min(64,entry.count),remaining=requested;
        for(int phase=0;phase<2&&remaining>0;phase++)for(int slot=0;slot<backpack.length&&remaining>0;slot++){
            Materials.Source source=backpack[slot];
            if((phase==0)!=(source!=null)||source!=null&&!source.key.equals(key))continue;
            int amount=Math.min(remaining,64-(source==null?0:source.available));if(amount<=0)continue;
            backpack[slot]=new Materials.Source(slot,key,entry.item.identity,entry.item.damage,entry.item.hasData(),entry.item.identity,
                (source==null?0:source.available)+amount);remaining-=amount;
        }
        int moved=requested-remaining;if(moved>0)inventory.remove(key,moved);
        reply.accept(SingleplayerSession.Outcome.ok(new Materials.Result(id,moved==requested?Materials.Code.OK:Materials.Code.PARTIAL,
            moved,requested,inventory.revision(),"")));
    }
    @Override public void build(UUID instance,Consumer<SingleplayerSession.Outcome<UUID>> reply){restore(instance,reply);}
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
    @Override public void transform(UUID instance,long expectedRevision,SpatialTransform transform,Consumer<SingleplayerSession.Outcome<UUID>> reply){
        require(instance);
        if(facts.revision!=expectedRevision){reply.accept(SingleplayerSession.Outcome.failed(text.text("transform_changed")));return;}
        if(InstanceMovementRules.locked(facts,session)){reply.accept(SingleplayerSession.Outcome.failed(text.text("position_locked")));return;}
        facts=facts.transform(transform);publish();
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
    // 游戏与磁盘蓝图操作归正式宿主；桌面样例对这些动作抛出 UnsupportedOperationException。
    private UnsupportedOperationException unavailable(){return new UnsupportedOperationException("该动作不属于实例桌面预览");}
    @Override public void capture(int dimension,long[] first,long[] second,String name,Consumer<SingleplayerSession.Outcome<UUID>> reply){throw unavailable();}
    @Override public void library(String query,UUID cursor,Consumer<SingleplayerSession.Outcome<SingleplayerSession.LibraryPage>> reply){throw unavailable();}
    @Override public void renameBlueprint(BlueprintIdentity content,String name,Consumer<SingleplayerSession.Outcome<BlueprintIdentity>> reply){throw unavailable();}
    @Override public void deleteBlueprint(BlueprintIdentity content,Consumer<SingleplayerSession.Outcome<UUID>> reply){throw unavailable();}
    @Override public void place(BlueprintIdentity content,int dimension,long[] target,double[] look,Consumer<SingleplayerSession.Outcome<InstanceFacts>> reply){throw unavailable();}
    @Override public void close(){session.close();}
}
