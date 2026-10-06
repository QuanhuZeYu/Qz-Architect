package club.heiqi.qz_architect.client.ui;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.world.World;
import club.heiqi.qz_architect.client.ClientRuntime;
import club.heiqi.qz_architect.core.instance.Adjustment;
import club.heiqi.qz_architect.core.instance.InstanceDirectory.OperationKind;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.instance.ScanResults;
import club.heiqi.qz_architect.core.instance.Materials;
import club.heiqi.qz_architect.core.construction.ConstructionConfig;
import club.heiqi.qz_architect.core.instance.InstanceWireCodec.Detail;
import club.heiqi.qz_architect.core.instance.InstanceWireCodec.Row;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.uilib.ui.reactive.Computed;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneButtonVariant;
import club.heiqi.uilib.ui.scene.control.SceneSlider;
import club.heiqi.uilib.ui.scene.control.SceneInputType;
import club.heiqi.uilib.ui.scene.control.SceneTextInput;
import club.heiqi.uilib.ui.scene.host.AbstractSceneHostWidget;
import club.heiqi.uilib.ui.scene.host.lwjgl.LwjglInputSource;
import club.heiqi.uilib.ui.scene.host.lwjgl.LwjglStateReader;
import club.heiqi.uilib.ui.scene.layout.CrossAxisAlign;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.MountHandle;
import club.heiqi.uilib.ui.scene.theme.SceneTheme;
import club.heiqi.uilib.ui.screen.McScreenBridge;
import club.heiqi.uilib.ui.screen.UiScreenManager;

/** 正式 UILib scene 面板。世界继续运行；观察只取得事实，本地试调不广播。 */
public final class ArchitectPanel {
    private static final org.apache.logging.log4j.Logger LOG=org.apache.logging.log4j.LogManager.getLogger("QzArchitect");
    private ArchitectPanel() {}
    public static void open(ClientRuntime client) { openAdmin(client); }
    public static void openSelected(ClientRuntime client,UUID id){open(client,id,false);}
    public static void openAdmin(ClientRuntime client){open(client,null,true);}
    private static void open(ClientRuntime client,UUID id,boolean admin) {
        Minecraft mc=Minecraft.getMinecraft();
        if(mc.theWorld==null||mc.thePlayer==null||client.instances()==null)return;
        if(admin&&(client.tools()==null||!client.tools().ready()||!client.tools().administrator()))return;
        final GuiScreen origin=mc.currentScreen;final World world=mc.theWorld;final EntityPlayer player=mc.thePlayer;final int dimension=player.dimension;
        UiScreenManager.getInstance().enqueue(()->{
            // ESC、换页、断线或跨维度后，排队任务不再拥有打开界面的资格。
            if(mc.currentScreen!=origin||mc.theWorld!=world||mc.thePlayer!=player||player.dimension!=dimension)return;
            if(mc.currentScreen instanceof Screen)return;
            // 先关闭旧页解绑单consumer，不能新页挂载后再被旧页dispose清空回调。
            mc.displayGuiScreen(null);
            Surface surface=new Surface(client,mc.thePlayer.getUniqueID(),id,admin);
            mc.displayGuiScreen(new Screen(null,surface));
        });
    }
    private static final class Screen extends McScreenBridge {
        Screen(GuiScreen parent,Surface surface){super(parent,surface);}
        @Override public boolean doesGuiPauseGame(){return false;}
        @Override public void drawDefaultBackground(){if(Minecraft.getMinecraft().theWorld==null)super.drawDefaultBackground();}
    }
    private static final class Surface extends AbstractSceneHostWidget {
        private final Signal<Integer> pulse=Signal.create(0);
        private final Signal<String> previewError=Signal.create("");
        private final Signal<Integer> page=Signal.create(0);
        private final Signal<String> tab=Signal.create("overview"),search=Signal.create("");
        private final boolean admin;
        private final Signal<String> dx=Signal.create("0"),dy=Signal.create("0"),dz=Signal.create("0");
        private final Signal<String> anchorX=Signal.create("0"),anchorY=Signal.create("0"),anchorZ=Signal.create("0");
        private UUID anchorOperation;
        private final Signal<String> opacity=Signal.create("0.5");
        private final Signal<InstanceFacts.Display> display=Signal.create(InstanceFacts.Display.TERRAIN);
        private final Signal<SpatialTransform.Frame> frame=Signal.create(SpatialTransform.Frame.WORLD);
        private final InstancePanelController model;
        private final ClientRuntime client;
        private UUID preview;
        private SceneNode root,content;
        private MountHandle mount;
        private boolean disposed;
        private UUID materialsRequest,materialsInstance;
        private ScanResults.Page materials;
        private int materialFilter=-1;
        private long materialsVersion,materialsRevision;
        private boolean materialsBusy;
        private String materialsMessage="打开材料页以查询扫描结果";
        private InstanceFacts.Scan materialsScan;
        private boolean problemPage,showSources,summaryBusy;
        private Materials.Page summary;
        private Materials.Source source;
        private Materials.Row stock;
        private UUID summaryRequest,summaryInstance;
        private long summaryVersion,summaryFactsRevision,observedMaterialVersion;
        private String summaryMessage="刷新以查询材料需求与库存";
        private final Signal<String> materialSearch=Signal.create(""),materialAmount=Signal.create("1");
        private final World scopeWorld=Minecraft.getMinecraft().theWorld;
        private final EntityPlayer scopePlayer=Minecraft.getMinecraft().thePlayer;
        private final int scopeDimension=scopePlayer.dimension;
        Surface(ClientRuntime client,UUID player,UUID selected,boolean admin){
            super(new LwjglInputSource(new LwjglStateReader()));
            this.client=client;this.admin=admin;LOG.info("ui.open panel=instance admin={} instance={}",admin,selected);
            model=new InstancePanelController(client.instances(),player,this::changed,this::inMaterialScope);
            runtime.__runRoot(()->{
                root=column().setFillParentHeight(true).setPadding(8).setCrossAxisAlign(admin?CrossAxisAlign.CENTER:CrossAxisAlign.END);root.setFontSizeMetric((node,px)->node.setPadding(Math.max(8,px*12/7)));
                content=column().setFillParentHeight(true).setPercentWidth(admin?92:100);if(admin)content.setFontSizeMetric((node,px)->node.setMaxWidth(px*100));else PanelStyle.sidePane(runtime,content);root.appendChild(content);
                runtime.bind(Computed.create(()->pulse.get()+":"+page.get()+":"+tab.get()+":"+runtime.fontEpochSignal().get()+":"+runtime.logicalBox().get()),ignored->rebuild());
            });
            model.run(()->{model.query();if(selected!=null)model.select(selected);});
        }
        private void changed(){
            if(disposed)return;
            syncAnchorInputs();invalidateMaterials();syncPreview();pulse.set(pulse.get()+1);
        }
        private void syncAnchorInputs(){
            if(model.editing()!=OperationKind.ADJUSTMENT){anchorOperation=null;return;}
            if(!model.qualified()||model.trial()==null)return;
            UUID operation=model.detail().operation.id;
            // 只有本面板匹配 BEGIN 后的资格可初始化；同一 token 的查询、切页与刷新保留输入。
            if(!operation.equals(anchorOperation)){anchorOperation=operation;fillAnchorInputs(model.trial());}
        }
        private void fillAnchorInputs(SpatialTransform transform){
            anchorX.set(Long.toString(transform.anchor(SpatialTransform.Axis.X)));
            anchorY.set(Long.toString(transform.anchor(SpatialTransform.Axis.Y)));
            anchorZ.set(Long.toString(transform.anchor(SpatialTransform.Axis.Z)));
        }
        private void hidePreview(){
            if(preview!=null){UUID old=preview;preview=null;client.hideInstancePreview(old);}
        }
        /** 仅变化时投影这个面板的当前用途；不从目录生成全世界实例，不每帧重开内容。 */
        private void syncPreview(){
            if(disposed||admin)return;
            try{projectPreview();}
            catch(IllegalArgumentException|IllegalStateException e){
                previewError.set("预览未就绪："+e.getMessage());
            }
        }
        private void projectPreview(){
            previewError.set("");
            Detail d=model.detail();Minecraft mc=Minecraft.getMinecraft();
            if(!model.current()||d==null||!d.facts.contentAvailable()||mc.theWorld==null||mc.thePlayer==null||mc.thePlayer.dimension!=d.facts.dimension){hidePreview();return;}
            InstanceFacts f=d.facts;
            if(preview!=null&&!preview.equals(f.id))hidePreview();
            SpatialTransform transform=f.transform;
            InstanceFacts.Display mode=f.display;float alpha=f.opacity;
            if(model.qualified()&&model.editing()==OperationKind.ADJUSTMENT&&model.trial()!=null)transform=model.trial();
            else if(model.qualified()&&model.editing()==OperationKind.DISPLAY){
                try{
                    float candidate=Float.parseFloat(opacity.get());
                    if(Float.isFinite(candidate)&&candidate>=0&&candidate<=1){mode=display.get();alpha=candidate;}
                }catch(NumberFormatException ignored){/* 未完成数字输入只回到确认展示，不触发世界或实例修改。 */}
            }
            preview=f.id;client.showInstancePreview(f,transform,mode,alpha);
        }
        private SceneNode column(){return PanelStyle.column();}
        private void rebuild(){if(disposed)return;if(mount!=null)mount.dispose();mount=runtime.mount(content,this::buildPage);}
        private SceneNode text(SceneNode parent,String value){return PanelStyle.text(runtime,parent,value,false);}
        private void button(SceneNode parent,String label,boolean enabled,Runnable action){button(parent,label,enabled,SceneButtonVariant.STANDARD,action);}
        private void button(SceneNode parent,String label,boolean enabled,SceneButtonVariant variant,Runnable action){PanelStyle.button(runtime,parent,label,enabled,variant,()->{LOG.info("ui.action panel=instance instance={} tab={} action={}",model.selected(),tab.get(),label);model.run(action);});}
        private void input(SceneNode parent,String label,Signal<String> value,boolean number,int length){
            text(parent,label);
            PanelStyle.inputTheme(runtime,()->runtime.mount(parent,SceneTextInput.create(runtime,SceneTextInput.Props.builder(value).maxLength(length)
                .inputType(number?SceneInputType.NUMBER:SceneInputType.TEXT).onChange(next->{value.set(next);if(value==opacity)syncPreview();}).build())));
        }
        private SceneNode buildPage(){
            SceneNode panel=column().setFillParentHeight(true);PanelStyle.surface(runtime,panel,SceneTheme.Role.PANEL);Detail detail=model.detail();
            String identity=detail==null?"蓝图实例":detail.facts.type==InstanceFacts.Type.CREATIVE?"创造实例":"生存实例";
            PanelStyle.header(runtime,panel,admin?"SERVER INSTANCE MANAGER":"BLUEPRINT INSTANCE",admin?"实例管理器":identity,detail==null?(admin?"查找、查看与清理服务端实例":"正在读取实例详情"):"维度 "+detail.facts.dimension+" · 实例 "+PanelStyle.shortId(detail.facts.id),()->Minecraft.getMinecraft().displayGuiScreen(null));
            if(!admin&&detail!=null){SceneNode stage=PanelStyle.row(panel).setPadding(10);PanelStyle.badge(runtime,stage,phase(detail.facts)+" · "+scanLabel(detail.facts.scan));PanelStyle.fixedChromeHeight(runtime,stage);}
            boolean confirming=!model.confirmation().isEmpty();
            if(!admin&&!confirming){SceneNode tabs=null;int tabIndex=0;for(String name:new String[]{"overview","adjust","materials","display"}){if(tabIndex++%(narrow()?2:4)==0){tabs=PanelStyle.row(panel);PanelStyle.fixedChromeHeight(runtime,tabs);}PanelStyle.tab(runtime,PanelStyle.cell(tabs),name.equals("overview")?"概览与操作":name.equals("adjust")?"调整":name.equals("materials")?"材料":"显示",tab.get().equals(name),true,()->{LOG.info("ui.action panel=instance instance={} tab={} action=切换页签",model.selected(),name);model.run(()->selectTab(name));});}}
            if(confirming){confirmationText(PanelStyle.scroll(runtime,panel));}
            else if(admin){SceneNode layout=(narrow()?column():SceneNode.row(10).setFillParentWidth(true)).setFlexGrow(1);panel.appendChild(layout);SceneNode left=column().setFillParentHeight(true).setFlexGrow(3).setMinWidth(1),right=column().setFillParentHeight(true).setFlexGrow(2).setMinWidth(1);layout.appendChild(left);layout.appendChild(right);directory(PanelStyle.scroll(runtime,left));SceneNode detailBody=PanelStyle.scroll(runtime,right);facts(detailBody,detail);if(detail!=null){SceneNode deletion=PanelStyle.card(runtime,detailBody);button(deletion,"删除所选实例…",model.current()&&!model.waiting(),SceneButtonVariant.DANGER,()->model.prepare("admin"));PanelStyle.text(runtime,deletion,"每次删除均需确认目标；容器物品按服务端确认结果处理。",true);}}
            else {SceneNode body=PanelStyle.scroll(runtime,panel);if(detail==null)text(PanelStyle.card(runtime,body),"正在读取所选实例…");else if(tab.get().equals("overview")){facts(body,detail);overview(body,detail);}else if(tab.get().equals("adjust"))adjustPage(body,detail);else if(tab.get().equals("display"))displayPage(body,detail);else {SceneNode sections=PanelStyle.row(body);button(PanelStyle.cell(sections),"材料与库存",true,!problemPage?SceneButtonVariant.PRIMARY:SceneButtonVariant.STANDARD,()->switchMaterials(false));button(PanelStyle.cell(sections),"扫描问题明细",true,problemPage?SceneButtonVariant.PRIMARY:SceneButtonVariant.STANDARD,()->switchMaterials(true));if(problemPage)materialsPage(body,detail);else summaryPage(body,detail);}}
            SceneNode footer=PanelStyle.footer(runtime,panel);PanelStyle.text(runtime,footer,model.waiting()?"结果等待中 · 可查询确认":model.editing()==null?"查看中":model.qualified()?"编辑中 · 仅提交后共享":"编辑资格待确认",true);text(footer,model.message());runtime.bind(previewError,text(footer,previewError.get())::setText);if(model.client.refreshError()!=null)text(footer,model.client.refreshError());
            if(!model.confirmation().isEmpty())confirmation(footer);
            else if(admin){PanelStyle.text(runtime,footer,"管理操作位于所选实例详情底部。",true);}
            else if(model.editing()!=null){boolean enabled=model.qualified()&&!model.waiting();SceneNode actions=PanelStyle.row(footer);button(PanelStyle.cell(actions),"取消编辑",enabled,model::abandon);button(PanelStyle.cell(actions),"提交修改",enabled,SceneButtonVariant.PRIMARY,()->{if(model.editing()==OperationKind.ADJUSTMENT)model.commit();else model.display(display.get(),Float.parseFloat(opacity.get()));});}
            if(!confirming&&!admin&&tab.get().equals("materials")&&problemPage)button(footer,materialsBusy?"重新查询 · 结束当前等待":"刷新扫描结果",true,()->queryMaterials(null,0));
            if(!confirming&&!admin&&tab.get().equals("materials")&&problemPage&&materials!=null&&materials.availability==ScanResults.Availability.READY&&!materialsBusy){final ScanResults.Page snapshot=materials;SceneNode nav=PanelStyle.row(footer);button(PanelStyle.cell(nav),"第一页",snapshot.cursor>0,()->queryMaterials(snapshot.artifact,0));button(PanelStyle.cell(nav),"下一页",snapshot.more,()->queryMaterials(snapshot.artifact,snapshot.nextCursor));}
            if(!confirming&&!admin&&tab.get().equals("materials")&&!problemPage){
                button(footer,summaryBusy?"重新查询材料与背包":"刷新材料与背包",true,()->querySummary(null,""));
                if(summary!=null&&!summaryBusy){final Materials.Page snapshot=summary;SceneNode nav=PanelStyle.row(footer);button(PanelStyle.cell(nav),"第一页",true,()->querySummary(snapshot.artifact,""));button(PanelStyle.cell(nav),"下一页",snapshot.more,()->querySummary(snapshot.artifact,snapshot.nextCursor));
                    boolean enabled=model.current()&&!model.waiting()&&!snapshot.locked&&!model.detail().facts.containerLocked&&model.detail().operation==null;button(footer,"按缺额投入背包材料",enabled&&snapshot.needKnown,SceneButtonVariant.PRIMARY,()->model.autoDeposit(snapshot));SceneNode actions=PanelStyle.row(footer);button(PanelStyle.cell(actions),"投入所选背包物品",enabled&&source!=null,SceneButtonVariant.PRIMARY,()->model.deposit(snapshot,source,Long.parseLong(materialAmount.get())));button(PanelStyle.cell(actions),"取出所选库存",enabled&&stock!=null&&stock.stored>0,()->model.withdraw(snapshot,stock,Long.parseLong(materialAmount.get())));
                }
            }
            SceneNode query=PanelStyle.row(footer);button(PanelStyle.cell(query),"查询当前状态",true,model::query);if(model.waiting())button(PanelStyle.cell(query),"结束等待",true,model::endWaiting);return panel;
        }
        private void selectTab(String next){LOG.info("ui.tab panel=instance instance={} from={} to={}",model.selected(),tab.get(),next);tab.set(next);if(next.equals("materials")){if(problemPage)queryMaterials(null,0);else querySummary(null,"");}else{stopMaterialsRequest();stopSummaryRequest();}}
        private boolean inMaterialScope(){Minecraft mc=Minecraft.getMinecraft();return !disposed&&mc.theWorld==scopeWorld&&mc.thePlayer==scopePlayer&&scopePlayer.dimension==scopeDimension;}
        private void stopMaterialsRequest(){materialsVersion++;if(materialsRequest!=null){model.client.detachScanResults(materialsRequest);materialsRequest=null;}materialsBusy=false;}
        private void invalidateMaterials(){
            Detail detail=model.detail();UUID selected=model.selected();
            if(observedMaterialVersion!=model.materialVersion()){observedMaterialVersion=model.materialVersion();stopSummaryRequest();summary=null;source=null;stock=null;summaryMessage="存取结果已更新，请刷新材料与背包事实";}
            if(!inMaterialScope()||summaryInstance!=null&&(!summaryInstance.equals(selected)||detail==null||detail.facts.revision!=summaryFactsRevision||!model.current())){stopSummaryRequest();summary=null;source=null;stock=null;summaryInstance=null;summaryMessage="材料事实已变化，请刷新材料与背包";}
            if(!inMaterialScope()||materialsInstance!=null&&(!materialsInstance.equals(selected)||detail==null||detail.facts.scan!=materialsScan||detail.facts.revision!=materialsRevision||!model.current())){
                stopMaterialsRequest();materials=null;materialsInstance=null;materialsMessage="扫描结果已变化，请刷新当前结果";
            }
        }
        private void queryMaterials(UUID artifact,long cursor){
            if(!inMaterialScope()||!tab.get().equals("materials"))return;
            stopMaterialsRequest();materials=null;materialsInstance=model.selected();Detail detail=model.detail();
            if(materialsInstance==null||detail==null||!model.current()){materialsMessage="实例详情未确认，请先查询当前状态，再刷新材料页";pulse.set(pulse.get()+1);return;}
            final UUID instance=materialsInstance;final InstanceFacts.Scan scan=detail.facts.scan;materialsScan=scan;final long revision=detail.facts.revision;materialsRevision=revision;final long version=materialsVersion;final int filter=materialFilter;final long started=System.nanoTime();
            materialsBusy=true;materialsMessage="正在查询扫描结果";pulse.set(pulse.get()+1);
            LOG.info("ui.scan_results_submit instance={} artifact={} cursor={} filter={} version={}",instance,artifact,cursor,filter,version);
            try{materialsRequest=model.client.scanResults(instance,artifact,cursor,filter,result->{
                if(!inMaterialScope()||version!=materialsVersion||!tab.get().equals("materials")||!instance.equals(model.selected())||!instance.equals(result.instance)||model.detail()==null||model.detail().facts.scan!=scan||model.detail().facts.revision!=revision||!model.current()){
                    LOG.info("ui.scan_results_discard instance={} artifact={} version={} current={}",instance,result.artifact,version,materialsVersion);return;
                }
                materialsRequest=null;materialsBusy=false;
                if(artifact!=null&&result.availability==ScanResults.Availability.READY&&!artifact.equals(result.artifact)){materials=null;materialsMessage="扫描结果身份已变化，请刷新";}
                else{materials=result;materialsMessage=result.message;}
                LOG.info("ui.scan_results_reply instance={} artifact={} availability={} rows={} elapsedMs={}",instance,result.artifact,result.availability,result.rows.size(),java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-started));pulse.set(pulse.get()+1);
            });}catch(RuntimeException error){materialsBusy=false;materialsRequest=null;materialsMessage="扫描结果查询失败，请刷新";LOG.error("ui.scan_results_failed instance="+instance+" artifact="+artifact,error);pulse.set(pulse.get()+1);}
        }
        private void materialsPage(SceneNode n,Detail detail){
            SceneNode overview=PanelStyle.card(runtime,n);text(overview,"扫描结果 · 只读");PanelStyle.text(runtime,overview,"下列数量是扫描结果行数。需求数量不代表库存；材料存取请切换材料与库存页。",true);
            text(overview,"扫描状态："+scanLabel(detail.facts.scan));text(overview,materialsMessage);
            if(materialsBusy){text(n,"正在读取… 可重新查询，关闭或切页结束本页结果用途，不停止扫描。");return;}if(materials==null)return;
            if(materials.availability!=ScanResults.Availability.READY){
                String state=materials.availability==ScanResults.Availability.RUNNING?"扫描尚未完成，暂不提供完成清单":materials.availability==ScanResults.Availability.STALE?"当前扫描结果已替换，请刷新":materials.availability==ScanResults.Availability.FAILED?"扫描结果读取失败，可刷新重试":"当前没有可读取的扫描结果";text(PanelStyle.card(runtime,n),state);return;
            }
            final ScanResults.Page snapshot=materials;String[] labels={"已满足","待恢复","冲突","不支持"};
            for(int i=0;i<labels.length;i++)PanelStyle.pair(runtime,overview,labels[i],Long.toString(snapshot.counts[i])+" 行");
            PanelStyle.pair(runtime,overview,"全部结果",snapshot.totalRows+" 行");SceneNode filters=PanelStyle.card(runtime,n);text(filters,"按扫描状态筛选");
            for(int i=-1;i<labels.length;i++){final int filter=i;button(filters,i<0?"全部":labels[i],true,materialFilter==filter?SceneButtonVariant.PRIMARY:SceneButtonVariant.STANDARD,()->{materialFilter=filter;queryMaterials(snapshot.artifact,0);});}
            for(ScanResults.Row row:snapshot.rows){SceneNode card=PanelStyle.card(runtime,n);text(card,labels[row.status.ordinal()]+" · 蓝图坐标 "+row.x+", "+row.y+", "+row.z);PanelStyle.pair(runtime,card,"部分",row.part);if(row.reason!=null&&!row.reason.isEmpty())text(card,row.reason);if(row.status.ordinal()==1&&row.material!=null){PanelStyle.pair(runtime,card,"物品需求",row.material.identity+" · damage "+row.material.damage);PanelStyle.pair(runtime,card,"需求数量",Long.toString(row.material.count));}else if(row.status.ordinal()==1)PanelStyle.text(runtime,card,"该结果没有物品需求标识（创造实例可不需要物品）",true);}
            if(snapshot.rows.isEmpty())text(PanelStyle.card(runtime,n),"本次筛选没有结果行");
        }
        private void switchMaterials(boolean problems){problemPage=problems;stopMaterialsRequest();stopSummaryRequest();if(problems)queryMaterials(null,0);else querySummary(null,"");}
        private void stopSummaryRequest(){summaryVersion++;if(summaryRequest!=null){model.client.detachMaterials(summaryRequest);summaryRequest=null;}summaryBusy=false;}
        private void querySummary(UUID artifact,String cursor){
            if(!inMaterialScope()||!tab.get().equals("materials")||problemPage)return;model.markMaterialUnconfirmed();stopSummaryRequest();summary=null;source=null;stock=null;summaryInstance=model.selected();Detail detail=model.detail();
            if(summaryInstance==null||detail==null||!model.current()){summaryMessage="详情尚未确认，请查询当前状态后刷新";pulse.set(pulse.get()+1);return;}
            final UUID instance=summaryInstance;final long revision=detail.facts.revision;summaryFactsRevision=revision;final long version=summaryVersion;final long started=System.nanoTime();summaryBusy=true;summaryMessage="正在查询材料与背包";pulse.set(pulse.get()+1);
            try{summaryRequest=model.client.materials(instance,artifact,cursor,materialSearch.get(),result->{
                if(!inMaterialScope()||version!=summaryVersion||problemPage||!tab.get().equals("materials")||!instance.equals(model.selected())||!instance.equals(result.instance)||!model.current()||model.detail().facts.revision!=revision){LOG.info("ui.materials_discard instance={} version={} current={}",instance,version,summaryVersion);return;}
                summaryRequest=null;summaryBusy=false;
                if(result.factsRevision!=revision||artifact!=null&&result.needKnown&&!artifact.equals(result.artifact)){summaryMessage="需求或实例版本已变化，请刷新";}
                else if(result.availability==ScanResults.Availability.STALE||result.availability==ScanResults.Availability.FAILED||result.availability==ScanResults.Availability.NOT_FOUND){summaryMessage=result.message+" · 请查询当前状态并刷新";}else{summary=result;summaryMessage=result.message;model.materialFactsQueried();}
                LOG.info("ui.materials_reply instance={} artifact={} containerRevision={} needKnown={} locked={} rows={} sources={} elapsedMs={}",instance,result.artifact,result.containerRevision,result.needKnown,result.locked,result.rows.size(),result.sources.size(),java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-started));pulse.set(pulse.get()+1);
            });LOG.info("ui.materials_submit request={} instance={} artifact={} version={}",summaryRequest,instance,artifact,version);}catch(RuntimeException error){summaryRequest=null;summaryBusy=false;summaryMessage="材料查询失败，请刷新";LOG.error("ui.materials_failed instance="+instance,error);pulse.set(pulse.get()+1);}
        }
        private void summaryPage(SceneNode n,Detail detail){
            SceneNode information=PanelStyle.card(runtime,n);text(information,"材料与库存");text(information,summaryMessage);
            input(n,"搜索物品标识",materialSearch,false,256);button(n,"搜索材料",true,()->querySummary(null,""));
            if(summaryBusy){text(n,"正在读取材料与背包事实…");return;}if(summary==null)return;final Materials.Page snapshot=summary;
            if(!snapshot.needKnown)PanelStyle.text(runtime,information,"材料需求尚未确认。需求与缺料显示未知，库存为本次查询实际值。",true);
            if(snapshot.locked)text(information,"容器只读：建造已开启或正在收尾，禁止投入与取出");
            if(detail.operation!=null)text(information,"当前实例有编辑占用；请先结束编辑再存取");
            if(!snapshot.persistenceProblem.isEmpty())text(information,"持久化问题："+snapshot.persistenceProblem);
            SceneNode table=PanelStyle.card(runtime,n);materialColumns(table,"物品","需求","库存","缺料");
            for(Materials.Row row:snapshot.rows){SceneNode card=PanelStyle.card(runtime,table);text(card,row.identity+" · damage "+row.damage+(row.hasTag?" · 含附加数据":""));PanelStyle.text(runtime,card,"标识 "+row.key.substring(0,Math.min(12,row.key.length())),true);materialColumns(card,"数量",snapshot.needKnown?Long.toString(row.need):"未确认",Long.toString(row.stored),snapshot.needKnown?Long.toString(row.missing):"未确认");button(card,row==stock?"已选择库存":"选择库存",row.stored>0,row==stock?SceneButtonVariant.PRIMARY:SceneButtonVariant.STANDARD,()->{stock=row;pulse.set(pulse.get()+1);});}
            if(snapshot.rows.isEmpty())text(n,snapshot.needKnown?"本页没有匹配的材料或库存":"没有匹配的库存；材料需求尚未确认");
            input(n,"存取数量（正整数）",materialAmount,true,19);
            button(n,showSources?"收起背包来源":"选择背包物品投入",true,()->{showSources=!showSources;pulse.set(pulse.get()+1);});
            if(source!=null)text(n,"投入来源："+source.name+" · 槽位 "+source.slot+" · 可用 "+source.available);
            if(showSources){PanelStyle.text(runtime,n,"手动投入允许超出需求，或存放非需求物品；服务端核对当前背包并返回实际移动量。",true);for(Materials.Source item:snapshot.sources){SceneNode card=PanelStyle.card(runtime,n);text(card,item.name);PanelStyle.text(runtime,card,item.identity+" · damage "+item.damage+(item.hasTag?" · 含附加数据":""),true);text(card,"槽位 "+item.slot+" · 可用 "+item.available+" · 标识 "+item.key.substring(0,Math.min(12,item.key.length())));button(card,item==source?"已选择":"选择投入来源",true,item==source?SceneButtonVariant.PRIMARY:SceneButtonVariant.STANDARD,()->{source=item;pulse.set(pulse.get()+1);});}if(snapshot.sources.isEmpty())text(n,"本次查询没有可选择的背包物品");}
        }
        private void materialColumns(SceneNode parent,String item,String need,String stored,String missing){SceneNode row=PanelStyle.row(parent);text(PanelStyle.cell(row).setFlexGrow(43),item);text(PanelStyle.cell(row).setFlexGrow(17),need);text(PanelStyle.cell(row).setFlexGrow(17),stored);text(PanelStyle.cell(row).setFlexGrow(17),missing);}
        private boolean narrow(){return runtime.logicalBox().get().widthPx()<root.getFontSize()*35;}
        private String phase(InstanceFacts f){return f.phase==InstanceFacts.Phase.ADJUSTING?"调整阶段":"已固定";}
        private void directory(SceneNode n){
            input(n,"搜索 UUID 或维度",search,false,128);button(n,"搜索",true,()->{page.set(0);pulse.set(pulse.get()+1);});
            List<Row> rows=new ArrayList<>();String needle=search.get().toLowerCase(java.util.Locale.ROOT);for(Row row:model.client.directory().values())if((row.id+" "+row.dimension).toLowerCase(java.util.Locale.ROOT).contains(needle))rows.add(row);
            int pages=Math.max(1,(rows.size()+11)/12),index=Math.min(page.get(),pages-1);PanelStyle.pair(runtime,n,"服务器实例",rows.size()+" 个 · 第 "+(index+1)+" / "+pages+" 页");
            for(int at=index*12;at<Math.min(rows.size(),index*12+12);at++){Row row=rows.get(at);SceneNode card=PanelStyle.selectedCard(runtime,n,row.id.equals(model.selected()),!model.waiting()&&model.editing()==null,()->{LOG.info("ui.action panel=instance instance={} tab=admin action=查看详情",row.id);model.run(()->model.select(row.id));});text(card,row.type==InstanceFacts.Type.CREATIVE?"创造实例":"生存实例");PanelStyle.text(runtime,card,"实例 "+PanelStyle.shortId(row.id),true);PanelStyle.text(runtime,card,"维度 "+row.dimension+" · "+(row.phase==InstanceFacts.Phase.ADJUSTING?"调整阶段":"已固定"),true);PanelStyle.text(runtime,card,row.type==InstanceFacts.Type.CREATIVE?"创造实例":"生存实例",true);PanelStyle.text(runtime,card,row.id.equals(model.selected())?"已选择 · 右侧查看详情":"选择查看详情",true);}
            if(rows.isEmpty())text(PanelStyle.card(runtime,n),"没有匹配的实例");SceneNode nav=PanelStyle.row(n);button(PanelStyle.cell(nav),"上一页",index>0,()->page.set(index-1));button(PanelStyle.cell(nav),"下一页",index+1<pages,()->page.set(index+1));
        }
        private void facts(SceneNode n,Detail d){
            if(d==null){text(PanelStyle.card(runtime,n),"选择实例后显示详情");return;}InstanceFacts f=d.facts;
            PanelStyle.heading(runtime,n,"实例状态");SceneNode state=PanelStyle.card(runtime,n);PanelStyle.pair(runtime,state,"当前阶段",phase(f));PanelStyle.pair(runtime,state,"蓝图本体",f.contentAvailable()?"已就绪":"未就绪");PanelStyle.pair(runtime,state,"扫描",scanLabel(f.scan));PanelStyle.pair(runtime,state,"修改权",d.operation==null?"空闲":d.operation.kind==OperationKind.ADJUSTMENT?"调整中":"显示编辑中");
            PanelStyle.pair(runtime,state,"建造",f.buildStopping?"关闭中 · 在途动作收尾":f.buildOn?"已开启":"已关闭");PanelStyle.pair(runtime,state,"容器",f.containerLocked?"已锁定 · 禁止玩家存取":"未锁定");
            SceneNode progress=PanelStyle.card(runtime,n);text(progress,"恢复进度");PanelStyle.pair(runtime,progress,"已发现恢复部分",Long.toString(f.discoveredRows));PanelStyle.pair(runtime,progress,"已完成恢复部分",Long.toString(f.completedRows));PanelStyle.text(runtime,progress,"数量按恢复部分计，不是方块数或物品数。"+(f.scan==InstanceFacts.Scan.COMPLETE?"本轮扫描已结束。":"扫描尚未完成，当前统计仅覆盖已发现内容，不代表全蓝图最终进度。"),true);if(!f.buildProblem.isEmpty())text(progress,f.buildProblem);if(f.buildOn)PanelStyle.text(runtime,progress,"缺料时容器仍锁定。请关闭建造，等待收尾后补料，再重新开启。关闭面板不会停止扫描或建造。",true);
            PanelStyle.heading(runtime,n,"已提交属性");SceneNode properties=PanelStyle.card(runtime,n);PanelStyle.pair(runtime,properties,"锚点",InstancePanelController.position(f.transform));PanelStyle.pair(runtime,properties,"尺寸",f.sizeX+" × "+f.sizeY+" × "+f.sizeZ);PanelStyle.pair(runtime,properties,"渲染模式",f.display==InstanceFacts.Display.TERRAIN?"地形":"逐方块");PanelStyle.pair(runtime,properties,"透明度",Math.round(f.opacity*100)+"%");
            if(admin){SceneNode identity=PanelStyle.card(runtime,n);text(identity,"实例身份");PanelStyle.pair(runtime,identity,"类型",f.type==InstanceFacts.Type.CREATIVE?"创造实例":"生存实例");PanelStyle.pair(runtime,identity,"维度",Integer.toString(f.dimension));text(identity,"实例 "+f.id);text(identity,"创建者 "+f.owner);text(identity,"方向 "+Arrays.toString(f.transform.basis()));}
            if(f.contentProblem!=null){SceneNode reason=PanelStyle.card(runtime,n);text(reason,"内容不可用原因");text(reason,f.contentProblem);}if(!model.current())PanelStyle.text(runtime,n,"详情等待确认，请查询后再修改。",true);
        }
        private void overview(SceneNode n,Detail d){
            InstanceFacts f=d.facts;boolean idle=model.current()&&!model.waiting()&&d.operation==null;
            button(n,"进入调整",idle&&f.phase==InstanceFacts.Phase.ADJUSTING,SceneButtonVariant.PRIMARY,()->{selectTab("adjust");model.begin(OperationKind.ADJUSTMENT);});
            button(n,f.scan==InstanceFacts.Scan.RUNNING?"停止扫描…":f.scan==InstanceFacts.Scan.NOT_REQUESTED?"开始扫描…":"重新扫描…",idle&&f.scan!=InstanceFacts.Scan.STOPPING&&!f.buildStopping&&(f.scan==InstanceFacts.Scan.RUNNING||!f.buildOn&&!f.containerLocked),()->model.prepare("scan"));
            button(n,f.buildStopping?"建造关闭收尾中":f.buildOn?"关闭建造…":"开启建造…",idle&&!f.buildStopping&&(f.buildOn||f.contentAvailable()&&(f.scan==InstanceFacts.Scan.RUNNING||f.scan==InstanceFacts.Scan.COMPLETE)),f.buildOn?SceneButtonVariant.STANDARD:SceneButtonVariant.PRIMARY,model::prepareBuild);
            PanelStyle.text(runtime,n,"首次扫描会固定内容与变换，此后无法再调整。关闭面板不会停止扫描或建造。",true);
            constructionControls(n,d);
            if(d.operation!=null&&model.editing()==null)button(n,"结束当前查询到的本人编辑",model.current()&&!model.waiting(),model::abandonObserved);button(n,"取消实例…",model.current()&&!model.waiting(),SceneButtonVariant.DANGER,()->model.prepare("cancel"));if(d.hasItems||model.needsForce())button(n,"强制取消并处理容器物品…",model.current()&&!model.waiting(),SceneButtonVariant.DANGER,()->model.prepare("force"));
        }
        private void constructionControls(SceneNode n,Detail d){
            InstanceFacts f=d.facts;ConstructionConfig config=f.construction;SceneNode card=PanelStyle.card(runtime,n);text(card,"建造配置");
            boolean enabled=model.current()&&!model.waiting()&&d.operation==null&&!f.buildOn&&!f.buildStopping&&!f.containerLocked&&f.scan!=InstanceFacts.Scan.RUNNING&&f.scan!=InstanceFacts.Scan.STOPPING;
            PanelStyle.pair(runtime,card,"推进方向",config.axis+(config.reverse?" 负向":" 正向"));SceneNode axes=PanelStyle.row(card);
            for(SpatialTransform.Axis axis:SpatialTransform.Axis.values())button(PanelStyle.cell(axes),axis.toString(),enabled,axis==config.axis?SceneButtonVariant.PRIMARY:SceneButtonVariant.STANDARD,()->model.prepareConfig(new ConstructionConfig(axis,config.reverse,config.chunkSlices,config.force,config.retainConnections)));
            button(card,config.reverse?"改为正向推进…":"改为负向推进…",enabled,()->model.prepareConfig(new ConstructionConfig(config.axis,!config.reverse,config.chunkSlices,config.force,config.retainConnections)));
            button(card,config.chunkSlices?"关闭区块切片…":"开启区块切片…",enabled,()->model.prepareConfig(new ConstructionConfig(config.axis,config.reverse,!config.chunkSlices,config.force,config.retainConnections)));
            if(f.type==InstanceFacts.Type.CREATIVE)button(card,config.force?"关闭创造强制覆盖…":"开启创造强制覆盖…",enabled,config.force?SceneButtonVariant.DANGER:SceneButtonVariant.STANDARD,()->model.prepareConfig(new ConstructionConfig(config.axis,config.reverse,config.chunkSlices,!config.force,config.retainConnections)));
            button(card,config.retainConnections?"关闭保留连接信息…":"开启保留连接信息…",enabled,()->model.prepareConfig(new ConstructionConfig(config.axis,config.reverse,config.chunkSlices,config.force,!config.retainConnections)));
            PanelStyle.text(runtime,card,"仅在扫描与建造均停止、收尾完成后修改。权限由服务端核验。保留连接信息改变后须手动重新扫描；强制覆盖可按已有剩余内容继续建造。",true);
        }
        private void adjustPage(SceneNode n,Detail d){
            if(model.editing()==OperationKind.ADJUSTMENT&&model.trial()!=null){adjust(n);return;}
            text(PanelStyle.card(runtime,n),d.facts.phase==InstanceFacts.Phase.ADJUSTING?"进入编辑后可试调锚点与方向。":"内容与变换已固定，无法继续调整。");button(n,"开始调整",model.current()&&!model.waiting()&&d.operation==null&&d.facts.phase==InstanceFacts.Phase.ADJUSTING,SceneButtonVariant.PRIMARY,()->model.begin(OperationKind.ADJUSTMENT));
        }
        private void displayPage(SceneNode n,Detail d){
            if(model.editing()==OperationKind.DISPLAY){showDisplay(n);return;}text(PanelStyle.card(runtime,n),"显示设置只影响本实例的展示。");button(n,"编辑显示",model.current()&&!model.waiting()&&d.operation==null,SceneButtonVariant.PRIMARY,()->{opacity.set(Float.toString(d.facts.opacity));display.set(d.facts.display);model.begin(OperationKind.DISPLAY);});
        }
        private void confirmationText(SceneNode n){if(!model.confirmation().isEmpty()){SceneNode warning=column().setPadding(10);n.appendChild(warning);PanelStyle.surface(runtime,warning,SceneTheme.Role.OVERLAY);text(warning,admin?"确认删除实例？":"确认当前操作？");text(warning,model.confirmation());}}
        private void confirmation(SceneNode n){
            String confirmation=model.confirmation();if(!confirmation.isEmpty()){SceneNode actions=PanelStyle.row(n);button(PanelStyle.cell(actions),"返回",true,model::dismissConfirmation);button(PanelStyle.cell(actions),model.confirmationLabel(),true,model.dangerousConfirmation()?SceneButtonVariant.DANGER:SceneButtonVariant.PRIMARY,model::confirm);}
        }
        private void adjust(SceneNode n){
            boolean enabled=model.qualified()&&!model.waiting();SceneNode trial=PanelStyle.card(runtime,n);text(trial,"本次试调 · "+model.intentCount()+" 步");PanelStyle.pair(runtime,trial,"锚点",InstancePanelController.position(model.trial()));text(trial,"方向 "+Arrays.toString(model.trial().basis()));
            SceneNode position=PanelStyle.card(runtime,n);text(position,"移动到 · 世界锚点");
            SceneNode anchor=PanelStyle.row(position);input(PanelStyle.cell(anchor),"X",anchorX,true,20);input(PanelStyle.cell(anchor),"Y",anchorY,true,20);input(PanelStyle.cell(anchor),"Z",anchorZ,true,20);
            button(position,"移动到",enabled,()->model.append(Adjustment.move(Long.parseLong(anchorX.get()),Long.parseLong(anchorY.get()),Long.parseLong(anchorZ.get()))));
            PanelStyle.text(runtime,position,"指定锚点的世界位置，独立于下方位移参照系；提交前仅本人预览。",true);
            SceneNode move=PanelStyle.card(runtime,n);text(move,"位移 · 平移参照系");SceneNode frames=PanelStyle.row(move);for(SpatialTransform.Frame value:SpatialTransform.Frame.values())button(PanelStyle.cell(frames),value==SpatialTransform.Frame.WORLD?"世界":"蓝图局部",enabled,frame.get()==value?SceneButtonVariant.PRIMARY:SceneButtonVariant.STANDARD,()->{frame.set(value);pulse.set(pulse.get()+1);});
            SceneNode xyz=PanelStyle.row(move);input(PanelStyle.cell(xyz),"X",dx,true,20);input(PanelStyle.cell(xyz),"Y",dy,true,20);input(PanelStyle.cell(xyz),"Z",dz,true,20);
            button(move,"加入平移",enabled,()->model.append(Adjustment.translate(Long.parseLong(dx.get()),Long.parseLong(dy.get()),Long.parseLong(dz.get()),frame.get())));
            SceneNode rotation=PanelStyle.card(runtime,n);text(rotation,"旋转 · 绕选定轴每次 90°");for(SpatialTransform.Axis axis:SpatialTransform.Axis.values()){SceneNode row=PanelStyle.row(rotation);text(PanelStyle.cell(row).setFlexGrow(20),axis.toString());button(PanelStyle.cell(row).setFlexGrow(38),"↻ +90°",enabled,()->model.append(Adjustment.rotate(axis,1,frame.get())));button(PanelStyle.cell(row).setFlexGrow(38),"↺ −90°",enabled,()->model.append(Adjustment.rotate(axis,-1,frame.get())));}
            SceneNode mirror=PanelStyle.card(runtime,n);text(mirror,"镜像 · 参照平面");SceneNode axes=PanelStyle.row(mirror);for(SpatialTransform.Axis axis:SpatialTransform.Axis.values())button(PanelStyle.cell(axes),axis==SpatialTransform.Axis.X?"YZ":axis==SpatialTransform.Axis.Y?"XZ":"XY",enabled,()->model.append(Adjustment.mirror(axis,frame.get())));button(n,"重置本次试调",enabled,()->{model.resetTrial();fillAnchorInputs(model.trial());});
        }
        private void showDisplay(SceneNode n){
            boolean enabled=model.qualified()&&!model.waiting();SceneNode modes=PanelStyle.card(runtime,n);text(modes,"渲染模式");for(InstanceFacts.Display mode:InstanceFacts.Display.values()){SceneNode option=PanelStyle.card(runtime,modes);button(option,mode==InstanceFacts.Display.TERRAIN?"地形":"逐方块",enabled,display.get()==mode?SceneButtonVariant.PRIMARY:SceneButtonVariant.STANDARD,()->{display.set(mode);changed();});PanelStyle.text(runtime,option,mode==InstanceFacts.Display.TERRAIN?"剔除内部不可见面，显示完整目标。":"取消相邻面剔除，扫描后隐藏已完成内容。",true);}
            SceneNode alpha=PanelStyle.card(runtime,n);SceneNode percent=text(alpha,"透明度");runtime.bind(opacity,value->{try{percent.setText("透明度 · "+Math.round(Float.parseFloat(value)*100)+"%");}catch(NumberFormatException ignored){percent.setText("透明度 · 等待有效数值");}});
            // 既有滑块轨道宽 200；可用宽不足时用真实数值输入，保证窄窗口仍可操作。
            int width=PanelStyle.availableWidth(content);if(width==0)width=Math.min(runtime.logicalBox().get().widthPx()-16,content.getFontSize()*205/7);width-=64;
            if(width>=200)runtime.mount(alpha,SceneSlider.create(runtime,new SceneSlider.Props(Computed.create(()->{try{return Double.valueOf(opacity.get());}catch(NumberFormatException ignored){return Double.valueOf(model.detail().facts.opacity);}}),Signal.create(enabled),0,1,0.01,(value,committing)->{opacity.set(Double.toString(value));syncPreview();})));
            else input(alpha,"透明度（0 到 1）",opacity,true,16);PanelStyle.text(runtime,n,"仅调整本实例显示，不改变世界内容。",true);
        }
        @Override protected SceneNode getRoot(){return root;}
        @Override public void dispose(){
            if(disposed)return;disposed=true;LOG.info("ui.close panel=instance admin={} instance={} tab={}",admin,model.selected(),tab.get());
            try{stopMaterialsRequest();stopSummaryRequest();model.close();}finally{
                try{hidePreview();}finally{if(mount!=null)mount.dispose();super.dispose();}
            }
        }
    }
    private static String scanLabel(InstanceFacts.Scan state){
        switch(state){
            case NOT_REQUESTED:return "未请求";
            case RUNNING:return "扫描中";
            case STOPPING:return "停止收尾中";
            case COMPLETE:return "需求扫描完成";
            case FAILED:return "失败，可重新扫描";
            case STOPPED:return "已停止，待手动重新扫描";
            default:return "扫描器未装配";
        }
    }
}
