package club.heiqi.qz_architect.client.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.BiFunction;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.instance.InstanceDirectory;
import club.heiqi.qz_architect.client.network.InstanceClient;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.world.World;
import club.heiqi.qz_architect.client.ClientRuntime;
import club.heiqi.qz_architect.client.ToolController;
import club.heiqi.qz_architect.client.LocalCards;
import club.heiqi.qz_architect.platform.forge.network.ContentMessage;
import club.heiqi.qz_architect.core.transfer.TransferReceiver;
import java.nio.file.Paths;
import club.heiqi.qz_architect.platform.forge.network.ToolMessage;

import club.heiqi.uilib.ui.reactive.ReactiveDomain;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.host.minecraft.MinecraftSceneScreen;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;

/** 工具只打开正式 scene；摘要选择和明确创建分开，关闭不会撤回服务端作业。 */
public final class ToolPanels {
    private static final org.apache.logging.log4j.Logger LOG=org.apache.logging.log4j.LogManager.getLogger("QzArchitect");
    private ToolPanels() {}
    public static void openLibrary(ClientRuntime runtime,BiFunction<ToolMessage.LibraryRow,InstanceFacts.Type,UUID> create){open(runtime,null,"library",create);}
    public static void openSelection(ClientRuntime runtime,ToolController controller){open(runtime,controller,"selection",null);}
    public static void openProgress(ClientRuntime runtime){open(runtime,null,"progress",null);}
    public static void openModes(ClientRuntime runtime,ToolController controller){open(runtime,controller,"modes",null);}
    private static void open(ClientRuntime runtime,ToolController controller,String mode,BiFunction<ToolMessage.LibraryRow,InstanceFacts.Type,UUID> create){
        Minecraft mc=Minecraft.getMinecraft();if(mc.theWorld==null||mc.thePlayer==null)return;
        final GuiScreen origin=mc.currentScreen;final World world=mc.theWorld;final EntityPlayer player=mc.thePlayer;final int dimension=player.dimension;
        runtime.enqueueUi(()->{
            // ESC、换页、断线或跨维度后，排队任务不再拥有打开界面的资格。
            if(mc.currentScreen!=origin||mc.theWorld!=world||mc.thePlayer!=player||player.dimension!=dimension)return;
            // 页面切换先完成旧页解绑，避免旧dispose覆盖新页的实例／工具回调。
            mc.displayGuiScreen(null);
            mc.displayGuiScreen(new Screen(runtime,controller,mode,create));
        });
    }
    private static final class Screen extends MinecraftSceneScreen {
        private final ClientRuntime client;
        private final Surface[] surface;
        Screen(ClientRuntime client,ToolController controller,String mode,BiFunction<ToolMessage.LibraryRow,InstanceFacts.Type,UUID> create){this(client,controller,mode,create,new Surface[1]);}
        private Screen(ClientRuntime client,ToolController controller,String mode,BiFunction<ToolMessage.LibraryRow,InstanceFacts.Type,UUID> create,Surface[] surface){
            super(client.uiDomain(),page->surface[0]=new Surface(page,client,controller,mode,create));this.client=client;this.surface=surface;
        }
        @Override public void updateScreen(){super.updateScreen();client.uiDomain().execute(()->{if(surface[0]!=null)surface[0].refreshCreationAuthority();});}
        @Override public boolean doesGuiPauseGame(){return false;}
        @Override public void drawDefaultBackground(){if(Minecraft.getMinecraft().theWorld==null)super.drawDefaultBackground();}
    }
    private static final class Surface implements AutoCloseable {
        private final ScenePageContext runtime;
        private final PanelStyle.Inputs inputs=new PanelStyle.Inputs();
        private final Signal<Integer> revision=ReactiveDomain.current().signal(0);
        private final ClientRuntime client;
        private final ToolController controller;
        private final BiFunction<ToolMessage.LibraryRow,InstanceFacts.Type,UUID> create;
        private final String mode;
        private final Signal<String> search=ReactiveDomain.current().signal(""),status=ReactiveDomain.current().signal("");
        private final List<UUID> requests=new ArrayList<>();
        private final List<ToolMessage.LibraryRow> cards=new ArrayList<>();
        private final List<ToolMessage.ProgressRow> progress=new ArrayList<>();
        private final List<LocalCards.Card> localCards=new ArrayList<>();
        private LocalCards.Card localSelected;
        private final Signal<String> importPath=ReactiveDomain.current().signal("");
        private String libraryTab="server";
        private SceneNode root,content;
        private ToolMessage.LibraryRow selected,submittedCard;
        private final Signal<InstanceFacts.Type> creationType=ReactiveDomain.current().signal(InstanceFacts.Type.SURVIVAL);
        private InstanceFacts.Type submittedType;
        private final World placementWorld=Minecraft.getMinecraft().theWorld;
        private final EntityPlayer placementPlayer=Minecraft.getMinecraft().thePlayer;
        private final int placementDimension=placementPlayer.dimension;
        private boolean creativeAllowed=placementPlayer.capabilities.isCreativeMode;
        private UUID cursor,createRequest,cancelRequest;
        private boolean mine=true,closed,busy,submitted,importExpanded;
        private long queryVersion,detailVersion,renameGeneration,renameEvidenceVersion;
        private String renameSource,renameEvidenceName;
        private boolean renameEvidence;
        private final Signal<String> renameName=ReactiveDomain.current().signal("");
        private BlueprintIdentity nameIdentity,renameTarget;
        private String nameSource;
        private UUID renameRequest,authorityRequest;
        private boolean renamePending,authorityKnown,filePending;
        private long fileGeneration,deleteVersion;
        private BlueprintIdentity deleteTarget;
        private String deleteName;
        private BlueprintIdentity serverDeleteConfirm,serverDeleteTarget;
        private String serverDeleteName,serverDeleteStatus;
        private long serverDeleteVersion,serverDeleteGeneration,serverStatusVersion,serverStatusQueryVersion;
        private UUID serverDeleteRequest,serverStatusRequest;
        private boolean serverDeletePending,serverStatusKnown;
        private final Signal<String> exportPath=ReactiveDomain.current().signal("");
        private CaptureDraftEditor captureEditor;
        Surface(ScenePageContext runtime,ClientRuntime client,ToolController controller,String mode,BiFunction<ToolMessage.LibraryRow,InstanceFacts.Type,UUID> create){
            this.runtime=runtime;this.client=client;this.controller=controller;this.mode=mode;this.create=create;LOG.info("ui.open panel={} placement={}",mode,create!=null);
            content=PanelStyle.full(column());
            root=PanelStyle.frame(runtime,content,mode.equals("library")||mode.equals("modes"),mode.equals("library")?88:100,mode.equals("library")?84:30);
            content.add(page());
            runtime.own(this);
            if(mode.equals("selection"))runtime.own(controller.observeCapture(()->client.uiDomain().enqueue(()->{if(!closed){busy=controller.captureState()==ToolController.CaptureState.WAITING;rebuild();}})));
            runtime.mountOwned(root);
            if(mode.equals("library")&&create!=null){
                client.instances().onChanged(this::rebuild);
                client.instances().onResult(reply->{
                if(!creationScope()){LOG.info("ui.create_reply_discard request={} reason=placement_scope_changed",reply.request);return;}
                LOG.info("ui.create_reply request={} instance={} code={} matchedCreate={} matchedCancel={}",reply.request,reply.detail==null?null:reply.detail.facts.id,reply.code,reply.request.equals(createRequest),reply.request.equals(cancelRequest));
                if(cancelRequest!=null&&cancelRequest.equals(reply.request)){
                    cancelRequest=null;
                    if(reply.code==InstanceDirectory.Code.OK){createRequest=null;submitted=false;status.set("服务器已确认取消当前创建");}
                    else status.set(reply.message);rebuild();return;
                }
                if(closed||createRequest==null||!createRequest.equals(reply.request))return;
                createRequest=null;
                if(reply.code==null){status.set("创建结果未确认；只查询当前事实，不自动重发创建");client.instances().queryDirectory();return;}
                if(reply.code==InstanceDirectory.Code.OK&&reply.detail!=null){
                    status.set("实例已创建");ArchitectPanel.openSelected(client,reply.detail.facts.id);
                }else{status.set(reply.message==null?"创建结果未确认，请查询当前事实":reply.message);submitted=false;rebuild();}
                });
            }
            if(mode.equals("library"))run(this::queryAuthority);
            if(mode.equals("library")||mode.equals("progress"))run(()->query(null));
        }
        private boolean creationScope(){Minecraft mc=Minecraft.getMinecraft();return !closed&&mc.theWorld==placementWorld&&mc.thePlayer==placementPlayer&&placementPlayer.dimension==placementDimension;}
        private void refreshCreationAuthority(){
            if(create==null||!mode.equals("library")||!creationScope())return;boolean next=placementPlayer.capabilities.isCreativeMode;
            if(next==creativeAllowed)return;creativeAllowed=next;if(!submitted&&!next)creationType.set(InstanceFacts.Type.SURVIVAL);rebuild();
        }
        private void creationChoices(SceneNode parent){
            if(create==null)return;SceneNode card=PanelStyle.card(runtime,parent);text(card,"创建类型");
            if(submitted){text(card,submittedType==InstanceFacts.Type.CREATIVE?"创造 · 已提交":"生存 · 已提交");PanelStyle.text(runtime,card,"已提交的蓝图与类型固定；查询状态不会重发创建。",true);return;}
            SceneNode choices=PanelStyle.row(card);button(PanelStyle.cell(choices),"生存",!busy,creationType.get()==InstanceFacts.Type.SURVIVAL?PanelStyle.ActionStyle.PRIMARY:PanelStyle.ActionStyle.STANDARD,()->{creationType.set(InstanceFacts.Type.SURVIVAL);rebuild();});
            if(creativeAllowed)button(PanelStyle.cell(choices),"创造",!busy,creationType.get()==InstanceFacts.Type.CREATIVE?PanelStyle.ActionStyle.PRIMARY:PanelStyle.ActionStyle.STANDARD,()->{if(!creationScope()||!placementPlayer.capabilities.isCreativeMode)throw new IllegalStateException("当前玩家不能选择创造实例");creationType.set(InstanceFacts.Type.CREATIVE);rebuild();});
            PanelStyle.text(runtime,card,creationType.get()==InstanceFacts.Type.CREATIVE?"创造实例不消耗材料；实例类型在创建时固定。":"生存实例按材料需求建造；实例类型在创建时固定。",true);
        }
        private void submitCreation(ToolMessage.LibraryRow card){
            if(!creationScope())throw new IllegalStateException("放置场景已改变，请重新使用放置工具");
            final InstanceFacts.Type type=creationType.get();if(type==InstanceFacts.Type.CREATIVE&&!placementPlayer.capabilities.isCreativeMode){refreshCreationAuthority();throw new IllegalStateException("当前玩家不能创建创造实例，请选择生存");}
            submittedCard=card;submittedType=type;createRequest=create.apply(card,type);submitted=true;
            LOG.info("ui.create_type request={} card={} type={}",createRequest,card.identity.id,type);status.set("已请求创建"+(type==InstanceFacts.Type.CREATIVE?"创造":"生存")+"实例，等待服务器确认");rebuild();
        }
        private SceneNode column(){return PanelStyle.column();}
        private SceneNode text(SceneNode parent,String value){return PanelStyle.text(runtime,parent,value,false);}
        private void button(SceneNode parent,String label,boolean enabled,Runnable action){button(parent,label,enabled,PanelStyle.ActionStyle.STANDARD,action);}
        private void button(SceneNode parent,String label,boolean enabled,PanelStyle.ActionStyle variant,Runnable action){PanelStyle.button(runtime,parent,label,enabled,variant,()->{LOG.info("ui.action panel={} tab={} action={} instanceRequest={}",mode,libraryTab,label,createRequest);run(action);});}
        private void input(SceneNode parent,String label,Signal<String> value,boolean number,Consumer<String> changed){
            text(parent,label);inputs.input(runtime,parent,value,number,number?20:4096,next->run(()->changed.accept(next)));
        }
        private void run(Runnable action){try{inputs.requireReady();action.run();}catch(IllegalArgumentException|IllegalStateException|ArithmeticException e){LOG.warn("ui.action_failed panel={} tab={} errorType={}",mode,libraryTab,e.getClass().getSimpleName());boolean waiting=busy;busy=false;if(waiting)rebuild();status.set(e.getMessage()==null?"输入不可用":e.getMessage());}}
        private void rebuild(){if(!closed)revision.set(revision.get()+1);}
        private boolean narrow(){return !mode.equals("library")||PanelStyle.panelWidth(runtime,88,84)<PanelStyle.em(runtime)*52;}
        private <T> T read(java.util.function.Supplier<T> value){revision.get();return value.get();}
        private SceneNode liveButton(SceneNode parent,java.util.function.Supplier<String> label,java.util.function.BooleanSupplier enabled,PanelStyle.ActionStyle style,Runnable action){
            SceneNode node=club.heiqi.uilib.ui.scene.control.SceneButton.create(runtime,()->read(label),()->PanelStyle.theme(runtime,style,false),()->run(action));
            node.bind(NodeBinding.value(()->read(enabled::getAsBoolean),SceneNode::enabled));parent.add(node);return node;
        }
        private SceneNode page(){
            SceneNode header=column(),body=PanelStyle.full(column()),footer=column();PanelStyle.surface(runtime,header,PanelStyle.Surface.GROUP);PanelStyle.surface(runtime,footer,PanelStyle.Surface.GROUP);
            String title=mode.equals("selection")?"捕获选区":mode.equals("progress")?"捕获进度":mode.equals("modes")?"工具模式":"蓝图库";
            PanelStyle.header(runtime,header,mode.equals("library")?"BLUEPRINT LIBRARY":"REGION CAPTURE",title,mode.equals("library")?(create==null?"浏览服务端与本地蓝图":"已记录放置目标 · 选择后明确创建"):"维度 "+placementDimension,this::closeScreen);
            if(mode.equals("library")){
                libraryToolbar(header);
                library(body);
            }else if(mode.equals("selection")){
                SceneNode scroll=PanelStyle.scroll(runtime,body);
                captureEditor=new CaptureDraftEditor(runtime,controller,()->read(()->!busy),this::closeScreen);scroll.add(captureEditor.node);
                liveButton(scroll,()->"查看当前捕获进度",()->true,PanelStyle.ActionStyle.STANDARD,()->openProgress(client));
            }else if(mode.equals("modes"))modes(PanelStyle.scroll(runtime,body));
            else{
                SceneNode tabs=PanelStyle.row(header);
                liveButton(PanelStyle.cell(tabs),()->"我的",()->!busy,PanelStyle.ActionStyle.STANDARD,()->{mine=true;query(null);});
                liveButton(PanelStyle.cell(tabs),()->"服务器全部",()->!busy,PanelStyle.ActionStyle.STANDARD,()->{mine=false;query(null);});
                SceneNode scroll=PanelStyle.scroll(runtime,body);scroll.bind(NodeBinding.repeat(()->java.util.Collections.singletonList(revision.get()),key->key,ignored->{SceneNode node=column();progress(node);return node;}));
            }
            text(footer,"").bind(NodeBinding.value(status,SceneNode::text));
            if(mode.equals("selection")){
                SceneNode actions=PanelStyle.row(footer);
                liveButton(PanelStyle.cell(actions),()->"重新选区",()->!busy,PanelStyle.ActionStyle.STANDARD,()->{controller.restart();controller.setProgressMode(false);closeScreen();});
                liveButton(PanelStyle.cell(actions),()->"丢弃草稿",()->!busy,PanelStyle.ActionStyle.DANGER,()->{controller.restart();controller.setProgressMode(false);closeScreen();});
                liveButton(PanelStyle.cell(actions),()->"开始捕获",()->client.tools().ready()&&!busy&&captureEditor.ready(),PanelStyle.ActionStyle.PRIMARY,this::capture);
                text(footer,"").bind(NodeBinding.value(()->read(controller::captureStatus),SceneNode::text));
                PanelStyle.text(runtime,footer,"关闭保留草稿 · 服务端接管后继续捕获",true);
            }else if(mode.equals("progress"))liveButton(footer,()->"刷新当前作业",()->!busy,PanelStyle.ActionStyle.STANDARD,()->query(null));
            else if(mode.equals("library")){
                SceneNode actions=PanelStyle.row(footer);
                liveButton(PanelStyle.cell(actions),()->"首页",()->!busy,PanelStyle.ActionStyle.STANDARD,()->query(null));
                liveButton(PanelStyle.cell(actions),()->"下一页",()->cursor!=null&&!busy&&!libraryTab.equals("transfers"),PanelStyle.ActionStyle.STANDARD,()->query(cursor));
                PanelStyle.text(runtime,footer,"单击只选择 · 操作需明确确认",true);
            }
            if(!mode.equals("selection"))liveButton(footer,()->"结束等待 · 只查询",()->busy,PanelStyle.ActionStyle.STANDARD,()->{for(UUID request:requests)client.tools().detach(request);requests.clear();queryVersion++;busy=false;status.set("结果未确认，只查询当前事实，不重发修改");query(null);rebuild();});
            SceneNode panel=club.heiqi.uilib.ui.scene.layout.SceneLayouts.frame(header,body,footer);PanelStyle.surface(runtime,panel,PanelStyle.Surface.PANEL);return panel;
        }
        private void capture(){
            captureEditor.requireReady();if(!client.tools().ready()||busy)throw new IllegalStateException("连接未就绪或已提交捕获");
            busy=true;rebuild();
            // 控制器固定草稿与接管状态；关闭页面仅结束观察，不允许重开后重发同一草稿。
            controller.captureSelection(controller.captureName(),reply->{
                LOG.info("ui.capture_result request={} capture={} kind={} closed={} failed={}",reply.request,reply.capture,reply.kind,closed,!reply.error.isEmpty());
                if(closed)return;busy=false;status.set(controller.captureStatus());rebuild();
                if(controller.captureState()==ToolController.CaptureState.ACCEPTED)controller.captureAccepted();
            });
        }
        private void modes(SceneNode n){
            SceneNode select=PanelStyle.card(runtime,n);PanelStyle.heading(runtime,select,"选区");PanelStyle.text(runtime,select,"选择角点、编辑范围与开始捕获",true);button(select,"使用选区模式",true,()->{controller.setProgressMode(false);closeScreen();});
            SceneNode progress=PanelStyle.card(runtime,n);PanelStyle.heading(runtime,progress,"捕获进度");PanelStyle.text(runtime,progress,"观察本人和服务器全部捕获作业",true);button(progress,"使用捕获进度模式",true,()->{controller.setProgressMode(true);closeScreen();});
            text(n,"切换保留当前选区。选区模式右键点选两个角，进度模式只读观察。");
        }
        private void libraryToolbar(SceneNode panel){
            SceneNode toolbar=column().padding(10);panel.add(toolbar);SceneNode tabs=club.heiqi.uilib.ui.scene.layout.SceneLayouts.wrap(()->runtime.theme().get().gap);toolbar.add(tabs);
            for(String tab:new String[]{"local","server","transfers"}){
                SceneNode button=club.heiqi.uilib.ui.scene.control.SceneButton.create(runtime,()->tab.equals("local")?"本地":tab.equals("server")?"服务端":"传输",()->read(()->PanelStyle.theme(runtime,libraryTab.equals(tab)?PanelStyle.ActionStyle.PRIMARY:PanelStyle.ActionStyle.STANDARD,false)),()->run(()->{deleteTarget=null;serverDeleteConfirm=null;detailVersion++;libraryTab=tab;cursor=null;selected=null;localSelected=null;rebuild();query(null);}));
                button.bind(NodeBinding.value(()->read(()->!busy),SceneNode::enabled));tabs.add(button);
            }
            SceneNode searchRow=PanelStyle.row(toolbar);input(PanelStyle.cell(searchRow,4),"搜索蓝图名称",search,false,ignored->{});
            liveButton(PanelStyle.cell(searchRow),()->"搜索",()->!busy&&!libraryTab.equals("transfers"),PanelStyle.ActionStyle.STANDARD,()->query(null));
            SceneNode importer=column();toolbar.add(importer);importer.bind(NodeBinding.value(()->read(()->libraryTab.equals("local")),SceneNode::visible));
            liveButton(importer,()->importExpanded?"收起导入 PNG":"导入 PNG…",()->!busy&&!renamePending&&!filePending&&!serverDeletePending,PanelStyle.ActionStyle.STANDARD,()->{importExpanded=!importExpanded;rebuild();});
            SceneNode fields=column();importer.add(fields);fields.bind(NodeBinding.value(()->read(()->importExpanded),SceneNode::visible));importControls(fields);
        }
        private void importControls(SceneNode parent){
            SceneNode importer=PanelStyle.card(runtime,parent);input(importer,"导入 PNG 文件路径",importPath,false,ignored->{});
            button(importer,"导入 PNG",!busy&&!renamePending&&!filePending&&!serverDeletePending,()->{busy=true;long version=++queryVersion;rebuild();client.localCards().importPng(Paths.get(importPath.get()),card->{if(closed||version!=queryVersion){LOG.info("ui.reply_discard panel={} version={} current={} closed={}",mode,version,queryVersion,closed);return;}busy=false;status.set("PNG 已校验并导入");query(null);},error->{if(closed||version!=queryVersion){LOG.info("ui.reply_discard panel={} version={} current={} closed={}",mode,version,queryVersion,closed);return;}busy=false;status.set(error);rebuild();});});
        }
        private SceneNode snapshot(java.util.function.Consumer<SceneNode> render){
            SceneNode region=column();region.bind(NodeBinding.repeat(()->java.util.Collections.singletonList(revision.get()),key->key,ignored->{SceneNode node=column();render.accept(node);return node;}));return region;
        }
        private ToolMessage.LibraryRow detailRow(){return libraryTab.equals("local")?(localSelected==null?null:localSelected.row):submitted?submittedCard:selected;}
        private void library(SceneNode parent){
            SceneNode layout=PanelStyle.full(PanelStyle.row(0));parent.add(layout);
            layout.bind(NodeBinding.value(this::narrow,(node,compact)->node.axis(compact?SceneNode.Axis.COLUMN:SceneNode.Axis.ROW)));
            layout.bind(NodeBinding.value(()->read(()->!libraryTab.equals("transfers")),SceneNode::visible));
            SceneNode gridHost=PanelStyle.full(column()),detailHost=PanelStyle.full(column());layout.add(gridHost);layout.add(detailHost);PanelStyle.surface(runtime,detailHost,PanelStyle.Surface.PANEL);
            gridHost.bind(NodeBinding.value(this::narrow,(node,compact)->PanelStyle.weighted(node,compact?56:66,!compact)));
            detailHost.bind(NodeBinding.value(this::narrow,(node,compact)->PanelStyle.weighted(node,compact?44:34,!compact)));
            SceneNode cardsPane=PanelStyle.scroll(runtime,gridHost),detail=PanelStyle.scroll(runtime,detailHost);
            cardsPane.add(snapshot(node->{
                if(libraryTab.equals("local")?localCards.isEmpty():cards.isEmpty())text(PanelStyle.card(runtime,node),busy?"正在读取蓝图库…":"没有匹配的蓝图");
                SceneNode grid=club.heiqi.uilib.ui.scene.layout.SceneLayouts.wrap(()->runtime.theme().get().gap);node.add(grid);
                if(libraryTab.equals("local"))for(LocalCards.Card card:localCards){SceneNode host=cardHost(grid);blueprintCard(host,card.row,localSelected==card,()->{deleteTarget=null;serverDeleteConfirm=null;detailVersion++;localSelected=card;rebuild();});}
                else for(ToolMessage.LibraryRow card:cards){SceneNode host=cardHost(grid);blueprintCard(host,card,selected==card,()->{deleteTarget=null;serverDeleteConfirm=null;detailVersion++;selected=card;rebuild();});}
            }));
            SceneNode detailContent=column();detail.add(detailContent);
            detailContent.bind(NodeBinding.repeat(()->{revision.get();ToolMessage.LibraryRow row=detailRow();return java.util.Collections.singletonList(java.util.Arrays.asList(libraryTab,row==null?null:row.identity,row==null?null:row.name));},key->key,ignored->{
                SceneNode node=column();ToolMessage.LibraryRow card=detailRow();if(card==null){text(PanelStyle.card(runtime,node),"选择蓝图查看详情");return node;}
                String source=libraryTab;blueprintDetails(node,card,source.equals("local")?"本地":"服务端");SceneNode management=PanelStyle.card(runtime,node);
                PanelStyle.heading(runtime,management,source.equals("local")?"本地蓝图管理":"服务端蓝图管理");renameControls(management,card,source);
                if(source.equals("local")){
                    localFileControls(management,card);
                    liveButton(management,()->"上传到服务端",()->!busy&&!renamePending&&!filePending&&!serverDeletePending,PanelStyle.ActionStyle.PRIMARY,()->{if(localSelected==null||!localSelected.row.identity.equals(card.identity))throw new IllegalStateException("本地选择已变化");client.uploadCard(localSelected.path);status.set("已发起上传，请在传输页查看状态");});
                    if(create!=null)PanelStyle.text(runtime,node,"上传就绪后，在服务端页选择蓝图并明确创建。",true);
                }else{
                    management.add(snapshot(section->{serverDeleteWaiting(section);serverDeleteControls(section,card);}));
                    liveButton(management,()->"下载到本地",()->!busy&&!serverDeletePending,PanelStyle.ActionStyle.STANDARD,()->{client.downloadCard(card.identity);status.set("已发起下载；关闭蓝图库仍继续");});
                    PanelStyle.heading(runtime,node,"世界实例");node.add(snapshot(this::creationChoices));
                    if(create!=null)liveButton(node,()->"在目标位置创建",()->!busy&&!submitted&&!renamePending&&!filePending&&!serverDeletePending,PanelStyle.ActionStyle.PRIMARY,()->submitCreation(card));
                    else PanelStyle.text(runtime,node,"使用放置工具选择目标后创建。",true);
                    node.add(snapshot(section->{if(createRequest!=null){InstanceClient.Pending pending=client.instances().pending().get(createRequest);button(section,"取消当前创建",pending!=null&&pending.creationToken()!=null&&cancelRequest==null,()->{cancelRequest=client.instances().cancelCreation(createRequest);status.set("等待服务器确认取消");rebuild();});if(pending==null||pending.creationToken()==null)PanelStyle.text(runtime,section,"创建身份尚未确认，可查询当前状态。",true);button(section,"查询创建状态",true,()->{client.instances().markUnconfirmed(createRequest);client.instances().queryDirectory();status.set("结果未确认，已查询当前实例");});}}));
                }
                return node;
            }));
            SceneNode transferHost=PanelStyle.full(column());parent.add(transferHost);transferHost.bind(NodeBinding.value(()->read(()->libraryTab.equals("transfers")),SceneNode::visible));PanelStyle.scroll(runtime,transferHost).add(snapshot(this::transfers));
        }
        private SceneNode cardHost(SceneNode grid){
            SceneNode host=column();grid.add(host);host.bind(NodeBinding.value(()->Math.max(1,Math.min(PanelStyle.em(runtime)*18,PanelStyle.panelWidth(runtime,88,84)*(narrow()?100:66)/100-runtime.theme().get().gap)),(node,width)->node.size(Size.fixed(width),Size.natural())));return host;
        }
        private void blueprintCard(SceneNode parent,ToolMessage.LibraryRow card,boolean active,Runnable select){
            SceneNode tile=PanelStyle.selectedCard(runtime,parent,active,!busy&&!submitted,()->run(select));PanelStyle.cover(runtime,tile);
            SceneNode metadata=column().padding(10);tile.add(metadata);PanelStyle.heading(runtime,metadata,card.name);PanelStyle.text(runtime,metadata,card.sizeX+" × "+card.sizeY+" × "+card.sizeZ+" 格",true);PanelStyle.text(runtime,metadata,PanelStyle.shortId(card.owner)+" · "+card.bodyLength+" 字节",true);
        }
        private void queryAuthority(){
            if(authorityRequest!=null)return;authorityKnown=false;authorityRequest=client.tools().authority(reply->{requests.remove(reply.request);authorityRequest=null;if(!creationScope())return;authorityKnown=reply.kind==ToolMessage.Kind.AUTHORITY_REPLY;rebuild();});requests.add(authorityRequest);
        }
        private void renameControls(SceneNode parent,ToolMessage.LibraryRow row,String source){
            if(!row.identity.equals(nameIdentity)||!source.equals(nameSource)){nameIdentity=row.identity;nameSource=source;renameName.set(row.name);}
            SceneNode card=PanelStyle.card(runtime,parent);input(card,"蓝图名称",renameName,false,ignored->{});
            liveButton(card,()->"保存名称",()->!busy&&!submitted&&!renamePending&&!filePending&&!serverDeletePending&&(source.equals("local")||authorityKnown&&(client.tools().administrator()||placementPlayer.getUniqueID().equals(row.owner))),PanelStyle.ActionStyle.STANDARD,()->renameCard(row,source));
            if(source.equals("server")){
                liveButton(card,()->"查询改名权限",()->authorityRequest==null,PanelStyle.ActionStyle.STANDARD,this::queryAuthority);
                PanelStyle.text(runtime,card,"服务端仅蓝图所有者或管理员/OP可改名；权限由服务器最终核验。",true);
            }
            PanelStyle.text(runtime,card,"名称不能仅为空白，UTF-8最多 "+ToolMessage.MAX_NAME+" 字节。改名保留封面、蓝图身份与本体，不重新传输本体。",true);
            text(card,"").bind(NodeBinding.value(()->read(()->renamePending?"改名已提交，等待结果；查询当前名称后可人工结束本地等待。已受理操作可能继续，不会自动重发。":""),SceneNode::text));
            liveButton(card,()->"结束本地等待",this::renameEvidenceCurrent,PanelStyle.ActionStyle.STANDARD,this::endRenameWaiting).bind(NodeBinding.value(()->read(()->renamePending),SceneNode::visible));
            text(card,"").bind(NodeBinding.value(()->read(()->renameEvidenceCurrent()?"查询到的当前名称："+renameEvidenceName:""),SceneNode::text));
        }
        private void recordRenameEvidence(String source,ToolMessage.LibraryRow row,long generation,long version){
            if(renamePending&&creationScope()&&generation==renameGeneration&&version==detailVersion&&source.equals(libraryTab)&&source.equals(renameSource)&&row.identity.equals(renameTarget)){renameEvidence=true;renameEvidenceVersion=version;renameEvidenceName=row.name;}
        }
        private boolean renameEvidenceCurrent(){return renamePending&&renameEvidence&&renameViewCurrent(renameSource,renameTarget,renameEvidenceVersion);}
        private void endRenameWaiting(){
            if(!renameEvidenceCurrent())throw new IllegalStateException("请先明确查询成功并选中原改名蓝图的当前名称");
            UUID old=renameRequest;++renameGeneration;renameRequest=null;renameEvidence=false;renamePending=false;
            if(old!=null){requests.remove(old);client.tools().detach(old);}status.set("已结束本地等待；历史改名结果未确认，已受理操作可能仍继续，不会重发");rebuild();
        }
        private boolean renameViewCurrent(String source,BlueprintIdentity identity,long version){
            if(!creationScope()||version!=detailVersion||!source.equals(libraryTab))return false;
            return source.equals("local")?localSelected!=null&&identity.equals(localSelected.row.identity):selected!=null&&identity.equals(selected.identity);
        }
        private void renameCard(ToolMessage.LibraryRow row,String source){
            if(!creationScope()||renamePending||filePending||serverDeletePending||submitted)throw new IllegalStateException("场景已变化或已有修改等待");final String name=renameName.get();ToolMessage.validateRenameName(name);
            final BlueprintIdentity identity=row.identity;final long version=detailVersion,started=System.nanoTime();renameTarget=identity;renameSource=source;renameEvidence=false;final long generation=++renameGeneration;renamePending=true;
            status.set("改名已提交，等待文件更新结果");rebuild();
            if(source.equals("local"))client.localCards().rename(identity,name,card->{
                if(generation!=renameGeneration)return;renamePending=false;if(!renameViewCurrent(source,identity,version)){if(creationScope())rebuild();return;}renameName.set(card.row.name);localSelected=card;status.set("本地名称已保存");query(null);
            },error->{if(generation!=renameGeneration)return;renamePending=false;if(!renameViewCurrent(source,identity,version)){if(creationScope())rebuild();return;}status.set(error);rebuild();});
            else{
                try{renameRequest=client.tools().rename(identity,name,reply->{
                    if(generation!=renameGeneration)return;requests.remove(reply.request);renameRequest=null;renamePending=!(reply.kind==ToolMessage.Kind.RENAMED&&identity.equals(reply.identity)||reply.kind==ToolMessage.Kind.FAILURE&&!reply.error.isEmpty());
                    LOG.info("ui.rename_result request={} card={} outcome={} elapsedMs={}",reply.request,identity.id,reply.kind,java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-started));
                    if(!renameViewCurrent(source,identity,version)){if(creationScope())rebuild();return;}
                    if(reply.kind==ToolMessage.Kind.RENAMED&&identity.equals(reply.identity)){renameName.set(reply.name);status.set("服务端名称已保存");query(null);}else{status.set(reply.error.isEmpty()?"改名结果未确认，只查询当前名称，不重发":reply.error);if(reply.error.isEmpty())renamePending=true;rebuild();}
                });requests.add(renameRequest);LOG.info("ui.rename_submit request={} card={} source={}",renameRequest,identity.id,source);}
                catch(RuntimeException error){status.set("改名未确认，请查询当前名称；不会重发");throw error;}
            }
        }
        private void serverDeleteControls(SceneNode parent,ToolMessage.LibraryRow row){
            boolean allowed=authorityKnown&&(client.tools().administrator()||placementPlayer.getUniqueID().equals(row.owner));
            button(parent,"删除服务端蓝图…",allowed&&!busy&&!submitted&&!renamePending&&!filePending&&!serverDeletePending,()->{if(!renameViewCurrent("server",row.identity,detailVersion))throw new IllegalStateException("蓝图详情已变化");serverDeleteConfirm=row.identity;serverDeleteName=row.name;serverDeleteVersion=detailVersion;rebuild();});
            if(serverDeleteConfirm!=null&&serverDeleteConfirm.equals(row.identity)&&renameViewCurrent("server",row.identity,serverDeleteVersion)){
                SceneNode confirm=PanelStyle.card(runtime,parent);text(confirm,"确认删除“"+serverDeleteName+"”？");PanelStyle.text(runtime,confirm,"删除服务端本体及封面；本地副本与已建世界保留。引用此蓝图的实例可能因内容不可用而停止。",true);
                button(confirm,"确认删除服务端蓝图",!busy&&!submitted&&!renamePending&&!filePending&&!serverDeletePending,PanelStyle.ActionStyle.DANGER,()->submitServerDelete(row));button(confirm,"取消",!serverDeletePending,()->{serverDeleteConfirm=null;rebuild();});
            }
        }
        private void serverDeleteWaiting(SceneNode parent){
            if(!serverDeletePending)return;SceneNode waiting=PanelStyle.card(runtime,parent);text(waiting,"服务端删除等待："+serverDeleteName);
            PanelStyle.text(runtime,waiting,"已受理的删除可能继续。查询精确蓝图状态后可人工结束本地等待，不会自动重发。",true);
            button(waiting,serverStatusRequest==null?"查询此蓝图当前状态":"重新查询此蓝图当前状态",!busy,this::queryServerDeleteStatus);
            boolean current=serverStatusKnown&&creationScope()&&libraryTab.equals("server")&&serverStatusVersion==detailVersion;
            if(current)text(waiting,serverDeleteStatus);button(waiting,"结束本地等待",current,this::endServerDeleteWaiting);
        }
        private void submitServerDelete(ToolMessage.LibraryRow row){
            if(serverDeleteConfirm==null||!serverDeleteConfirm.equals(row.identity)||!serverDeleteName.equals(row.name)||!renameViewCurrent("server",row.identity,serverDeleteVersion)||serverDeletePending||renamePending||filePending||busy||submitted)throw new IllegalStateException("删除确认已失效，请重新确认");
            final BlueprintIdentity identity=serverDeleteConfirm;final String name=serverDeleteName;final long version=serverDeleteVersion,generation=++serverDeleteGeneration;
            ToolMessage.validateRenameName(name);serverDeleteTarget=identity;serverDeleteConfirm=null;serverDeletePending=true;serverStatusKnown=false;status.set("服务端删除已提交，等待结果");rebuild();
            try{serverDeleteRequest=client.tools().delete(identity,name,reply->{
                if(generation!=serverDeleteGeneration)return;requests.remove(reply.request);serverDeleteRequest=null;
                boolean deleted=reply.kind==ToolMessage.Kind.DELETED&&identity.equals(reply.identity)&&name.equals(reply.name);boolean denied=reply.kind==ToolMessage.Kind.FAILURE&&!reply.error.isEmpty();serverDeletePending=!(deleted||denied);serverStatusKnown=false;
                LOG.info("ui.server_delete_result request={} card={} outcome={}",reply.request,identity.id,reply.kind);
                if(!renameViewCurrent("server",identity,version)){if(creationScope())rebuild();return;}
                if(deleted){selected=null;cards.removeIf(current->identity.equals(current.identity));status.set(reply.error.isEmpty()?"服务端蓝图已删除；本地副本与已建世界保留":reply.error);if(reply.error.isEmpty())query(null);else rebuild();}else{status.set(denied?reply.error:"删除结果未确认，请查询精确蓝图状态；不会重发");rebuild();}
            });requests.add(serverDeleteRequest);LOG.info("ui.server_delete_submit request={} card={}",serverDeleteRequest,identity.id);}
            catch(RuntimeException failure){status.set("删除未确认，请查询精确蓝图状态；不会重发");throw failure;}
        }
        private void queryServerDeleteStatus(){
            if(!serverDeletePending||!creationScope()||!libraryTab.equals("server")||busy)throw new IllegalStateException("当前不能查询删除用途");
            final BlueprintIdentity identity=serverDeleteTarget;final long generation=serverDeleteGeneration,version=detailVersion,queryVersion=++serverStatusQueryVersion;serverStatusKnown=false;
            // 仅重查只读事实；旧查询失效不改变已受理删除的用途或代际。
            UUID previous=serverStatusRequest;serverStatusRequest=null;if(previous!=null){requests.remove(previous);client.tools().detach(previous);}
            serverStatusRequest=client.tools().libraryStatus(identity,reply->{requests.remove(reply.request);if(generation!=serverDeleteGeneration||queryVersion!=serverStatusQueryVersion)return;serverStatusRequest=null;
                if(!creationScope()||!libraryTab.equals("server")||version!=detailVersion){if(creationScope())rebuild();return;}
                serverStatusKnown=reply.kind==ToolMessage.Kind.STATUS_REPLY&&identity.equals(reply.identity);serverStatusVersion=version;
                serverDeleteStatus=serverStatusKnown?(reply.present?"当前服务端仍有此UUID蓝图："+reply.name+(identity.equals(reply.currentIdentity)?"":"（本体身份已变化）"):"当前服务端此UUID蓝图不存在；这不确认历史删除结果"):"精确状态查询未成功，请再次查询";rebuild();
            });requests.add(serverStatusRequest);rebuild();
        }
        private void endServerDeleteWaiting(){
            if(!serverDeletePending||!serverStatusKnown||!creationScope()||!libraryTab.equals("server")||serverStatusVersion!=detailVersion)throw new IllegalStateException("请先成功查询原蓝图的精确状态");
            ++serverDeleteGeneration;UUID old=serverDeleteRequest,query=serverStatusRequest;serverDeleteRequest=null;serverStatusRequest=null;serverDeletePending=false;serverStatusKnown=false;
            if(old!=null){requests.remove(old);client.tools().detach(old);}if(query!=null){requests.remove(query);client.tools().detach(query);}status.set("已结束本地等待；历史结果未确认，已受理删除可能继续，不会重发");rebuild();
        }
        private void blueprintDetails(SceneNode parent,ToolMessage.LibraryRow row,String source){
            SceneNode card=column();parent.add(card);PanelStyle.cover(runtime,card);PanelStyle.heading(runtime,card,row.name);PanelStyle.pair(runtime,card,"范围",row.sizeX+" × "+row.sizeY+" × "+row.sizeZ+" 格");PanelStyle.pair(runtime,card,"蓝图库",source);PanelStyle.pair(runtime,card,"捕获者",PanelStyle.shortId(row.owner));PanelStyle.pair(runtime,card,"蓝图身份",PanelStyle.shortId(row.identity.id));PanelStyle.badge(runtime,card,"摘要信息 · 使用时完整校验");PanelStyle.text(runtime,card,row.bodyLength+" 字节",true);
        }
        private boolean localActionCurrent(BlueprintIdentity identity,long version){return renameViewCurrent("local",identity,version);}
        private void localFileControls(SceneNode parent,ToolMessage.LibraryRow row){
            SceneNode card=PanelStyle.card(runtime,parent);input(card,"导出PNG目标完整路径",exportPath,false,ignored->{});
            liveButton(card,()->"导出原PNG",()->!busy&&!submitted&&!renamePending&&!filePending&&!serverDeletePending,PanelStyle.ActionStyle.STANDARD,()->startLocalFile(row,false));
            PanelStyle.text(runtime,card,"保留原封面和蓝图信息；目标已存在会拒绝，请选择新路径。",true);
            liveButton(card,()->"删除本地副本…",()->!busy&&!submitted&&!renamePending&&!filePending&&!serverDeletePending,PanelStyle.ActionStyle.STANDARD,()->{if(!localActionCurrent(row.identity,detailVersion))throw new IllegalStateException("当前蓝图已变化");deleteTarget=row.identity;deleteName=row.name;deleteVersion=detailVersion;rebuild();});
            card.add(snapshot(section->{if(deleteTarget!=null&&deleteTarget.equals(row.identity)&&localActionCurrent(deleteTarget,deleteVersion)){
                SceneNode confirm=PanelStyle.card(runtime,section);text(confirm,"确认删除“"+deleteName+"”？");PanelStyle.text(runtime,confirm,"仅删除本地库副本；保留原导入文件、服务端蓝图和已建世界。每次删除都需确认。",true);
                button(confirm,"确认删除本地副本",!busy&&!renamePending&&!filePending&&!serverDeletePending,PanelStyle.ActionStyle.DANGER,()->{if(deleteTarget==null||!deleteTarget.equals(row.identity)||!localActionCurrent(deleteTarget,deleteVersion))throw new IllegalStateException("删除确认已失效，请重新选择蓝图");startLocalFile(row,true);});button(confirm,"取消",!filePending,()->{deleteTarget=null;rebuild();});
            }}));
            text(card,"").bind(NodeBinding.value(()->read(()->filePending?"本地文件操作已受理，等待结果；关闭页面不会撤回文件操作。":""),SceneNode::text));
        }
        private void startLocalFile(ToolMessage.LibraryRow row,boolean deleting){
            if(busy||renamePending||filePending||serverDeletePending||submitted||!localActionCurrent(row.identity,detailVersion))throw new IllegalStateException("当前蓝图不可操作或已有文件操作等待");
            final java.nio.file.Path destination=deleting?null:Paths.get(exportPath.get()).toAbsolutePath().normalize();
            if(!deleting&&exportPath.get().trim().isEmpty())throw new IllegalArgumentException("请填写导出PNG目标完整路径");
            final BlueprintIdentity identity=row.identity;final long version=detailVersion,generation=++fileGeneration;deleteTarget=null;filePending=true;status.set(deleting?"正在删除本地库副本":"正在导出原PNG");rebuild();
            Consumer<String> fail=error->{if(generation!=fileGeneration)return;filePending=false;if(!localActionCurrent(identity,version)){if(creationScope())rebuild();return;}status.set(error);rebuild();};
            if(deleting)client.localCards().delete(identity,result->{if(generation!=fileGeneration)return;filePending=false;if(!localActionCurrent(identity,version)){if(creationScope())rebuild();return;}localSelected=null;status.set("已删除本地库副本，原导入文件及服务端蓝图保留");query(null);},fail);
            else client.localCards().export(identity,destination,result->{if(generation!=fileGeneration)return;filePending=false;if(!localActionCurrent(identity,version)){if(creationScope())rebuild();return;}status.set("原PNG已导出至 "+result);rebuild();},fail);
        }
        private void transfers(SceneNode n){
            text(n,"传输任务");button(n,"刷新传输状态",true,()->{status.set("已刷新当前传输快照");rebuild();});
            for(ContentMessage message:client.transferStates()){
                SceneNode card=PanelStyle.card(runtime,n);text(card,message.identity==null?"正在校验蓝图":PanelStyle.shortId(message.identity.id));PanelStyle.pair(runtime,card,"状态",message.state.toString());text(card,message.reason);PanelStyle.text(runtime,card,client.manualTransfer(message.token)?"手动传输":"预览内容需求",true);
                if(message.token==null||!client.manualTransfer(message.token))continue;
                button(card,"重试",message.state==TransferReceiver.State.FAILED&&message.retryable,()->{client.retryManualTransfer(message.token);status.set("已明确请求重试当前内容用途");});
                button(card,"取消此传输需求",true,()->{client.releaseManualTransfer(message.token);status.set("已释放此用途；其它需求继续");});
            }
            PanelStyle.text(runtime,n,"关闭蓝图库后传输继续。",true);
        }
        private void progress(SceneNode n){
            if(progress.isEmpty())text(PanelStyle.card(runtime,n),busy?"正在查询作业…":"暂无活动捕获作业");
            for(ToolMessage.ProgressRow row:progress){SceneNode card=PanelStyle.card(runtime,n);PanelStyle.heading(runtime,card,row.name);PanelStyle.badge(runtime,card,row.state.toString());text(card,row.status);PanelStyle.pair(runtime,card,"维度",row.world);PanelStyle.pair(runtime,card,"范围",row.sizeX+" × "+row.sizeY+" × "+row.sizeZ);PanelStyle.text(runtime,card,"捕获者 "+PanelStyle.shortId(row.owner),true);}
            if(cursor!=null)button(n,"下一页",!busy,()->query(cursor));
        }
        private void query(UUID next){
            if(closed||busy)return;deleteTarget=null;serverDeleteConfirm=null;if(filePending){rebuild();return;}
            if(mode.equals("library")&&libraryTab.equals("transfers")){rebuild();return;}
            renameEvidence=false;final long evidenceGeneration=renameGeneration,evidenceDetail=detailVersion;final String evidenceSource=libraryTab;
            final BlueprintIdentity restore=libraryTab.equals("local")?(localSelected==null?null:localSelected.row.identity):(selected==null?null:selected.identity);
            busy=true;long version=++queryVersion;status.set(renamePending?"正在查询当前名称；旧改名结果仍未确认，不会重发":"正在查询");rebuild();
            if(mode.equals("library")&&libraryTab.equals("local")){
                client.localCards().read(next,search.get(),page->{if(closed||version!=queryVersion)return;busy=false;localCards.clear();localCards.addAll(page.cards);for(LocalCards.Card card:localCards)recordRenameEvidence(evidenceSource,card.row,evidenceGeneration,evidenceDetail);cursor=page.more?page.cursor:null;localSelected=null;if(restore!=null)for(LocalCards.Card card:localCards)if(restore.equals(card.row.identity)){localSelected=card;break;}status.set(renamePending?"已查询本地名称；旧操作仍在等待，不会重发":"已取得本地卡片摘要；使用时完整校验");rebuild();},error->{if(closed||version!=queryVersion)return;busy=false;status.set(error);rebuild();});return;
            }
            Consumer<ToolMessage> response=reply->{
                requests.remove(reply.request);if(closed||version!=queryVersion)return;busy=false;if(!reply.error.isEmpty()){status.set(reply.error);rebuild();return;}
                cursor=reply.more?reply.cursor:null;cards.clear();progress.clear();cards.addAll(reply.library);progress.addAll(reply.progress);if(reply.kind==ToolMessage.Kind.LIBRARY_PAGE)for(ToolMessage.LibraryRow card:cards)recordRenameEvidence(evidenceSource,card,evidenceGeneration,evidenceDetail);selected=null;if(restore!=null)for(ToolMessage.LibraryRow card:cards)if(restore.equals(card.identity)){selected=card;break;}status.set(renamePending?"已查询当前名称；旧操作仍在等待，不会重发":"已取得服务器当前摘要");rebuild();
            };
            requests.add(mode.equals("progress")?client.tools().progress(mine,next,response):client.tools().library(next,search.get(),response));
        }
        private void closeScreen(){Minecraft.getMinecraft().displayGuiScreen(null);}
        @Override public void close(){if(closed)return;closed=true;LOG.info("ui.close panel={} tab={} createRequest={} queryVersion={}",mode,libraryTab,createRequest,queryVersion);if(mode.equals("library")&&create!=null){client.instances().onChanged(()->{});client.instances().onResult(reply->{});}for(UUID request:requests)client.tools().detach(request);requests.clear();}
    }
}
