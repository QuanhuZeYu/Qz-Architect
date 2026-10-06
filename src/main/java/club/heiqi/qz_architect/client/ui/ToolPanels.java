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
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneButtonVariant;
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
        UiScreenManager.getInstance().enqueue(()->{
            // ESC、换页、断线或跨维度后，排队任务不再拥有打开界面的资格。
            if(mc.currentScreen!=origin||mc.theWorld!=world||mc.thePlayer!=player||player.dimension!=dimension)return;
            // 页面切换先完成旧页解绑，避免旧dispose覆盖新页的实例／工具回调。
            mc.displayGuiScreen(null);
            Surface surface=new Surface(runtime,controller,mode,create);
            mc.displayGuiScreen(new Screen(null,surface));
        });
    }
    private static final class Screen extends McScreenBridge {
        private final Surface surface;
        Screen(GuiScreen parent,Surface surface){super(parent,surface);this.surface=surface;}
        @Override public void updateScreen(){super.updateScreen();surface.refreshLayout();surface.refreshCreationAuthority();}
        @Override public boolean doesGuiPauseGame(){return false;}
        @Override public void drawDefaultBackground(){if(Minecraft.getMinecraft().theWorld==null)super.drawDefaultBackground();}
    }
    private static final class Surface extends AbstractSceneHostWidget {
        private final ClientRuntime client;
        private final ToolController controller;
        private final BiFunction<ToolMessage.LibraryRow,InstanceFacts.Type,UUID> create;
        private final String mode;
        private final Signal<String> search=Signal.create(""),name=Signal.create(""),status=Signal.create(""),dimensions=Signal.create("");
        private final List<UUID> requests=new ArrayList<>();
        private final List<ToolMessage.LibraryRow> cards=new ArrayList<>();
        private final List<ToolMessage.ProgressRow> progress=new ArrayList<>();
        private final List<LocalCards.Card> localCards=new ArrayList<>();
        private LocalCards.Card localSelected;
        private final Signal<String> importPath=Signal.create("");
        private String libraryTab="server";
        private SceneNode root,content;
        private MountHandle mount;
        private boolean compactLibrary=true,layoutRebuildNeeded;
        private int libraryColumns=1;
        private ToolMessage.LibraryRow selected,submittedCard;
        private final Signal<InstanceFacts.Type> creationType=Signal.create(InstanceFacts.Type.SURVIVAL);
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
        private final Signal<String> renameName=Signal.create("");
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
        private final Signal<String> exportPath=Signal.create("");
        private final List<List<Signal<String>>> coordinateFields=new ArrayList<>();
        Surface(ClientRuntime client,ToolController controller,String mode,BiFunction<ToolMessage.LibraryRow,InstanceFacts.Type,UUID> create){
            super(new LwjglInputSource(new LwjglStateReader()));this.client=client;this.controller=controller;this.mode=mode;this.create=create;LOG.info("ui.open panel={} placement={}",mode,create!=null);
            runtime.__runRoot(()->{
                root=column().setFillParentHeight(true).setFontSizeMetric((node,px)->node.setPadding(Math.max(8,px*12/7))).setCrossAxisAlign(mode.equals("library")||mode.equals("modes")?CrossAxisAlign.CENTER:CrossAxisAlign.END);
                content=column().setFillParentHeight(true).setPercentWidth(mode.equals("library")?88:100);
                if(mode.equals("library"))content.setFontSizeMetric((node,px)->node.setMaxWidth(px*84));root.appendChild(content);
                if(!mode.equals("library"))PanelStyle.sidePane(runtime,content);
                runtime.bind(runtime.layoutDoneSignal(),ignored->{
                    if(!mode.equals("library"))return;int width=PanelStyle.availableWidth(content);if(width<=0)return;int font=content.getFontSize();
                    boolean compact=width<font*52;int gridWidth=compact?width:width*66/100;int columns=gridWidth>=font*54?3:gridWidth>=font*34?2:1;
                    if(compactLibrary!=compact||libraryColumns!=columns){compactLibrary=compact;libraryColumns=columns;layoutRebuildNeeded=true;}
                });
                runtime.bind(runtime.fontEpochSignal(),ignored->{if(content!=null)rebuild();});
                runtime.bind(runtime.logicalBox(),ignored->{if(content!=null)rebuild();});rebuild();
            });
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
            SceneNode choices=PanelStyle.row(card);button(PanelStyle.cell(choices),"生存",!busy,creationType.get()==InstanceFacts.Type.SURVIVAL?SceneButtonVariant.PRIMARY:SceneButtonVariant.STANDARD,()->{creationType.set(InstanceFacts.Type.SURVIVAL);rebuild();});
            if(creativeAllowed)button(PanelStyle.cell(choices),"创造",!busy,creationType.get()==InstanceFacts.Type.CREATIVE?SceneButtonVariant.PRIMARY:SceneButtonVariant.STANDARD,()->{if(!creationScope()||!placementPlayer.capabilities.isCreativeMode)throw new IllegalStateException("当前玩家不能选择创造实例");creationType.set(InstanceFacts.Type.CREATIVE);rebuild();});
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
        private void button(SceneNode parent,String label,boolean enabled,Runnable action){button(parent,label,enabled,SceneButtonVariant.STANDARD,action);}
        private void button(SceneNode parent,String label,boolean enabled,SceneButtonVariant variant,Runnable action){PanelStyle.button(runtime,parent,label,enabled,variant,()->{LOG.info("ui.action panel={} tab={} action={} instanceRequest={}",mode,libraryTab,label,createRequest);run(action);});}
        private void input(SceneNode parent,String label,Signal<String> value,boolean number,Consumer<String> changed){
            text(parent,label);PanelStyle.inputTheme(runtime,()->runtime.mount(parent,SceneTextInput.create(runtime,SceneTextInput.Props.builder(value).maxLength(number?20:4096).inputType(number?SceneInputType.NUMBER:SceneInputType.TEXT).onChange(next->{value.set(next);run(()->changed.accept(next));}).build())));
        }
        private void run(Runnable action){try{action.run();}catch(IllegalArgumentException|IllegalStateException|ArithmeticException e){LOG.warn("ui.action_failed panel={} tab={} errorType={}",mode,libraryTab,e.getClass().getSimpleName());boolean waiting=busy;busy=false;if(waiting)rebuild();status.set(e.getMessage()==null?"输入不可用":e.getMessage());}}
        private void rebuild(){if(closed)return;if(mount!=null)mount.dispose();mount=runtime.mount(content,this::page);}
        private boolean narrow(){return compactLibrary;}
        private void refreshLayout(){if(layoutRebuildNeeded&&!closed){layoutRebuildNeeded=false;rebuild();}}
        private SceneNode page(){
            SceneNode panel=column().setFillParentHeight(true);PanelStyle.surface(runtime,panel,SceneTheme.Role.PANEL);
            String title=mode.equals("selection")?"捕获选区":mode.equals("progress")?"捕获进度":mode.equals("modes")?"工具模式":"蓝图库";
            PanelStyle.header(runtime,panel,mode.equals("library")?"BLUEPRINT LIBRARY":"REGION CAPTURE",title,mode.equals("library")?(create==null?"浏览服务端与本地蓝图":"已记录放置目标 · 选择后明确创建"):"维度 "+Minecraft.getMinecraft().thePlayer.dimension,this::closeScreen);
            if(mode.equals("library"))libraryToolbar(panel);
            if(mode.equals("progress")){SceneNode tabs=PanelStyle.row(panel);PanelStyle.fixedChromeHeight(runtime,tabs);PanelStyle.tab(runtime,PanelStyle.cell(tabs),"我的",mine,!busy,()->{mine=true;query(null);});PanelStyle.tab(runtime,PanelStyle.cell(tabs),"服务器全部",!mine,!busy,()->{mine=false;query(null);});}
            if(mode.equals("library"))library(panel);
            else{SceneNode body=PanelStyle.scroll(runtime,panel);if(mode.equals("modes"))modes(body);else if(mode.equals("selection"))selection(body);else progress(body);}
            SceneNode footer=PanelStyle.footer(runtime,panel);runtime.bind(status,text(footer,status.get())::setText);
            if(busy)button(footer,"结束等待 · 只查询",true,()->{for(UUID request:requests)client.tools().detach(request);requests.clear();queryVersion++;busy=false;if(mode.equals("selection"))submitted=true;status.set("结果未确认，请查询进度；不会重发捕获");rebuild();});
            if(mode.equals("selection")){ToolController.Selection selected=controller.selection();SceneNode actions=PanelStyle.row(footer);button(PanelStyle.cell(actions),"重新选区",!busy,()->{controller.restart();closeScreen();});button(PanelStyle.cell(actions),"开始捕获",client.tools().ready()&&selected.first!=null&&selected.second!=null&&!busy&&!submitted,SceneButtonVariant.PRIMARY,this::capture);PanelStyle.text(runtime,footer,"关闭保留选区 · 服务端接管后继续捕获",true);}
            else if(mode.equals("progress")){button(footer,"刷新当前作业",!busy,()->query(null));PanelStyle.text(runtime,footer,"只读观察 · 关闭不会停止捕获",true);}
            else if(mode.equals("library")){SceneNode actions=PanelStyle.row(footer);button(PanelStyle.cell(actions),"首页",!busy,()->query(null));button(PanelStyle.cell(actions),"下一页",cursor!=null&&!busy&&!libraryTab.equals("transfers"),()->query(cursor));PanelStyle.text(runtime,footer,selected==null&&localSelected==null?"选择蓝图查看详情":"单击只选择 · 操作需明确确认",true);}
            return panel;
        }
        private void capture(){
            ToolController.Selection current=controller.selection();if(current.first==null||current.second==null)throw new IllegalStateException("先确定两个角点");busy=true;rebuild();
            // 控制器持有接管确认；关闭页面只停止观察，不丢失工具模式的服务端事实。
            controller.captureSelection(name.get(),reply->{LOG.info("ui.capture_result request={} capture={} kind={} closed={} failed={}",reply.request,reply.capture,reply.kind,closed,!reply.error.isEmpty());if(closed)return;busy=false;if(!reply.error.isEmpty()){status.set(reply.error);rebuild();return;}submitted=true;if(reply.kind!=ToolMessage.Kind.CAPTURED||reply.capture==null){status.set("捕获结果未确认；请查询进度，不自动重发");rebuild();return;}status.set("服务端已接管捕获");controller.captureAccepted();});
        }
        private void modes(SceneNode n){
            SceneNode select=PanelStyle.card(runtime,n);PanelStyle.heading(runtime,select,"选区");PanelStyle.text(runtime,select,"选择角点、编辑范围与开始捕获",true);button(select,"使用选区模式",true,()->{controller.setProgressMode(false);closeScreen();});
            SceneNode progress=PanelStyle.card(runtime,n);PanelStyle.heading(runtime,progress,"捕获进度");PanelStyle.text(runtime,progress,"观察本人和服务器全部捕获作业",true);button(progress,"使用捕获进度模式",true,()->{controller.setProgressMode(true);closeScreen();});
            text(n,"切换保留当前选区。选区模式右键点选两个角，进度模式只读观察。");
        }
        private void selection(SceneNode n){
            ToolController.Selection selection=controller.selection();corner(n,0,selection.first);corner(n,1,selection.second);
            updateDimensions();SceneNode dimensionCard=PanelStyle.card(runtime,n);PanelStyle.text(runtime,dimensionCard,"范围 · X / Y / Z",true);runtime.bind(dimensions,PanelStyle.heading(runtime,dimensionCard,dimensions.get())::setText);
            PanelStyle.text(runtime,n,"范围包含两个角点所在的方块。坐标修改立即更新选区。",true);
            SceneNode field=PanelStyle.card(runtime,n);input(field,"捕获名称（可选）",name,false,ignored->{});PanelStyle.text(runtime,field,"留空使用服务端接管时间；完成后保存到服务端蓝图库。",true);button(n,"查看当前捕获进度",true,()->openProgress(client));
        }
        private void corner(SceneNode parent,int index,long[] value){
            SceneNode n=PanelStyle.card(runtime,parent),title=PanelStyle.row(n);PanelStyle.accent(runtime,PanelStyle.cell(title),index==0?"● 角点 A":"● 角点 B",index==0?PanelStyle.CORNER_A:PanelStyle.CORNER_B);
            button(PanelStyle.cell(title),"重新点选",!busy,()->{controller.reselect(index);closeScreen();});if(value==null){text(n,"尚未选择");return;}
            while(coordinateFields.size()<=index)coordinateFields.add(new ArrayList<>());List<Signal<String>> fields=coordinateFields.get(index);if(fields.isEmpty())for(long coordinate:value)fields.add(Signal.create(Long.toString(coordinate)));
            SceneNode coords=PanelStyle.row(n);for(int axis=0;axis<3;axis++){SceneNode cell=PanelStyle.cell(coords);input(cell,"XYZ".substring(axis,axis+1),fields.get(axis),true,ignored->{controller.setCorner(index,Long.parseLong(fields.get(0).get()),Long.parseLong(fields.get(1).get()),Long.parseLong(fields.get(2).get()));updateDimensions();});}
        }
        private void updateDimensions(){
            ToolController.Selection selection=controller.selection();if(selection.first==null||selection.second==null){dimensions.set("等待完整选区");return;}
            long[] a=selection.first,b=selection.second;StringBuilder result=new StringBuilder("尺寸：");
            for(int axis=0;axis<3;axis++){if(axis>0)result.append(" × ");result.append(Math.addExact(Math.subtractExact(Math.max(a[axis],b[axis]),Math.min(a[axis],b[axis])),1));}dimensions.set(result.toString());
        }
        private void libraryToolbar(SceneNode panel){
            SceneNode toolbar=column().setPadding(10);panel.appendChild(toolbar);PanelStyle.fixedChromeHeight(runtime,toolbar);SceneNode top=(narrow()?column():SceneNode.row(12).setFillParentWidth(true));toolbar.appendChild(top);SceneNode tabs=SceneNode.row(12).setFillParentWidth(narrow()).setMinWidth(1);top.appendChild(tabs);
            for(String tab:new String[]{"local","server","transfers"})PanelStyle.tab(runtime,PanelStyle.cell(tabs),tab.equals("local")?"本地":tab.equals("server")?"服务端":"传输",libraryTab.equals(tab),!busy,()->{LOG.info("ui.tab panel=library from={} to={}",libraryTab,tab);deleteTarget=null;serverDeleteConfirm=null;detailVersion++;libraryTab=tab;cursor=null;selected=null;localSelected=null;query(null);});
            if(!libraryTab.equals("transfers")){SceneNode searchRow=SceneNode.row(8).setMinWidth(1).setFlexGrow(1).setFillParentWidth(narrow());top.appendChild(searchRow);input(PanelStyle.cell(searchRow),"搜索蓝图名称",search,false,ignored->{});SceneNode controls=column().setFillParentWidth(false);searchRow.appendChild(controls);button(controls,"搜索",!busy,()->query(null));}
            if(libraryTab.equals("local")){SceneNode entry=column().setFillParentWidth(narrow());top.appendChild(entry);button(entry,importExpanded?"收起导入 PNG":"导入 PNG…",!busy&&!renamePending&&!filePending&&!serverDeletePending,()->{importExpanded=!importExpanded;rebuild();});if(importExpanded)importControls(toolbar);}
        }
        private void importControls(SceneNode parent){
            SceneNode importer=PanelStyle.card(runtime,parent);input(importer,"导入 PNG 文件路径",importPath,false,ignored->{});
            button(importer,"导入 PNG",!busy&&!renamePending&&!filePending&&!serverDeletePending,()->{busy=true;long version=++queryVersion;rebuild();client.localCards().importPng(Paths.get(importPath.get()),card->{if(closed||version!=queryVersion){LOG.info("ui.reply_discard panel={} version={} current={} closed={}",mode,version,queryVersion,closed);return;}busy=false;status.set("PNG 已校验并导入");query(null);},error->{if(closed||version!=queryVersion){LOG.info("ui.reply_discard panel={} version={} current={} closed={}",mode,version,queryVersion,closed);return;}busy=false;status.set(error);rebuild();});});
        }
        private void library(SceneNode parent){
            if(libraryTab.equals("transfers")){transfers(PanelStyle.scroll(runtime,parent));return;}
            // 主网格和详情各自滚动，工具栏及页脚保持固定；窄面板改上下两块独立视口。
            SceneNode layout=(narrow()?column():SceneNode.row(0).setFillParentWidth(true)).setFlexGrow(1);parent.appendChild(layout);
            SceneNode gridHost=column().setMinWidth(1).setFlexGrow(1),detailHost=column().setMinWidth(1).setFlexGrow(1);
            if(!narrow()){gridHost.setFlexGrow(66).setFillParentHeight(true);detailHost.setFlexGrow(34).setFillParentHeight(true);}else{gridHost.setFlexGrow(56);detailHost.setFlexGrow(44);}
            layout.appendChild(gridHost);layout.appendChild(detailHost);PanelStyle.surface(runtime,detailHost,SceneTheme.Role.PANEL);
            SceneNode cardsPane=PanelStyle.scroll(runtime,gridHost),detail=PanelStyle.scroll(runtime,detailHost);
            if(libraryTab.equals("local")){local(cardsPane,detail);return;}
            if(cards.isEmpty())text(PanelStyle.card(runtime,cardsPane),busy?"正在读取蓝图库…":"没有匹配的蓝图");
            for(int i=0;i<cards.size();i+=libraryColumns){SceneNode row=PanelStyle.row(cardsPane);for(int j=i;j<Math.min(cards.size(),i+libraryColumns);j++){ToolMessage.LibraryRow card=cards.get(j);blueprintCard(PanelStyle.cell(row),card,selected==card,()->{deleteTarget=null;serverDeleteConfirm=null;detailVersion++;selected=card;rebuild();});}}
            serverDeleteWaiting(detail);
            final ToolMessage.LibraryRow card=submitted?submittedCard:selected;if(card==null){text(PanelStyle.card(runtime,detail),"选择蓝图查看详情");return;}
            blueprintDetails(detail,card,"服务端");SceneNode management=PanelStyle.card(runtime,detail);PanelStyle.heading(runtime,management,"服务端蓝图管理");renameControls(management,card,"server");serverDeleteControls(management,card);button(management,"下载到本地",!busy&&!serverDeletePending,()->{client.downloadCard(card.identity);status.set("已发起下载；关闭蓝图库仍继续");});PanelStyle.heading(runtime,detail,"世界实例");creationChoices(detail);
            if(create!=null)button(detail,"在目标位置创建",!busy&&!submitted&&!renamePending&&!filePending&&!serverDeletePending,SceneButtonVariant.PRIMARY,()->submitCreation(card));else PanelStyle.text(runtime,detail,"使用放置工具选择目标后创建。",true);
            if(createRequest!=null){InstanceClient.Pending pending=client.instances().pending().get(createRequest);button(detail,"取消当前创建",pending!=null&&pending.creationToken()!=null&&cancelRequest==null,()->{cancelRequest=client.instances().cancelCreation(createRequest);status.set("等待服务器确认取消");rebuild();});if(pending==null||pending.creationToken()==null)PanelStyle.text(runtime,detail,"创建身份尚未确认，可查询当前状态。",true);button(detail,"查询创建状态",true,()->{client.instances().markUnconfirmed(createRequest);client.instances().queryDirectory();status.set("结果未确认，已查询当前实例");});}
        }
        private void blueprintCard(SceneNode parent,ToolMessage.LibraryRow card,boolean active,Runnable select){
            SceneNode tile=PanelStyle.selectedCard(runtime,parent,active,!busy&&!submitted,()->run(select));PanelStyle.cover(runtime,tile);
            SceneNode metadata=column().setPadding(10);tile.appendChild(metadata);PanelStyle.heading(runtime,metadata,card.name);PanelStyle.text(runtime,metadata,card.sizeX+" × "+card.sizeY+" × "+card.sizeZ+" 格",true);PanelStyle.text(runtime,metadata,PanelStyle.shortId(card.owner)+" · "+card.bodyLength+" 字节",true);
        }
        private void queryAuthority(){
            if(authorityRequest!=null)return;authorityKnown=false;authorityRequest=client.tools().authority(reply->{requests.remove(reply.request);authorityRequest=null;if(!creationScope())return;authorityKnown=reply.kind==ToolMessage.Kind.AUTHORITY_REPLY;rebuild();});requests.add(authorityRequest);
        }
        private void renameControls(SceneNode parent,ToolMessage.LibraryRow row,String source){
            if(!row.identity.equals(nameIdentity)||!source.equals(nameSource)){nameIdentity=row.identity;nameSource=source;renameName.set(row.name);}
            SceneNode card=PanelStyle.card(runtime,parent);input(card,"蓝图名称",renameName,false,ignored->{});
            boolean allowed=source.equals("local")||authorityKnown&&(client.tools().administrator()||placementPlayer.getUniqueID().equals(row.owner));
            button(card,"保存名称",!busy&&!submitted&&!renamePending&&!filePending&&!serverDeletePending&&allowed,()->renameCard(row,source));
            if(source.equals("server")){button(card,"查询改名权限",authorityRequest==null,this::queryAuthority);if(!allowed)PanelStyle.text(runtime,card,"服务端仅蓝图所有者或管理员/OP可改名；权限由服务器最终核验。",true);}
            PanelStyle.text(runtime,card,"名称不能仅为空白，UTF-8最多 "+ToolMessage.MAX_NAME+" 字节。改名保留封面、蓝图身份与本体，不重新传输本体。",true);
            if(renamePending){PanelStyle.text(runtime,card,"改名已提交，等待结果；刷新命中原蓝图后可人工结束本地等待。已受理操作可能仍继续，之后保存是新的明确操作。",true);button(card,"结束本地等待",renameEvidenceCurrent(),this::endRenameWaiting);if(renameEvidenceCurrent())PanelStyle.text(runtime,card,"查询到的当前名称："+renameEvidenceName,true);}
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
                button(confirm,"确认删除服务端蓝图",!busy&&!submitted&&!renamePending&&!filePending&&!serverDeletePending,SceneButtonVariant.DANGER,()->submitServerDelete(row));button(confirm,"取消",!serverDeletePending,()->{serverDeleteConfirm=null;rebuild();});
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
            SceneNode card=column();parent.appendChild(card);PanelStyle.cover(runtime,card);PanelStyle.heading(runtime,card,row.name);PanelStyle.pair(runtime,card,"范围",row.sizeX+" × "+row.sizeY+" × "+row.sizeZ+" 格");PanelStyle.pair(runtime,card,"蓝图库",source);PanelStyle.pair(runtime,card,"捕获者",PanelStyle.shortId(row.owner));PanelStyle.pair(runtime,card,"蓝图身份",PanelStyle.shortId(row.identity.id));PanelStyle.badge(runtime,card,"摘要信息 · 使用时完整校验");PanelStyle.text(runtime,card,row.bodyLength+" 字节",true);
        }
        private boolean localActionCurrent(BlueprintIdentity identity,long version){return renameViewCurrent("local",identity,version);}
        private void localFileControls(SceneNode parent,ToolMessage.LibraryRow row){
            SceneNode card=PanelStyle.card(runtime,parent);input(card,"导出PNG目标完整路径",exportPath,false,ignored->{});
            button(card,"导出原PNG",!busy&&!submitted&&!renamePending&&!filePending&&!serverDeletePending,()->startLocalFile(row,false));
            PanelStyle.text(runtime,card,"保留原封面和蓝图信息；目标已存在会拒绝，请选择新路径。",true);
            button(card,"删除本地副本…",!busy&&!submitted&&!renamePending&&!filePending&&!serverDeletePending,()->{if(!localActionCurrent(row.identity,detailVersion))throw new IllegalStateException("当前蓝图已变化");deleteTarget=row.identity;deleteName=row.name;deleteVersion=detailVersion;rebuild();});
            if(deleteTarget!=null&&deleteTarget.equals(row.identity)&&localActionCurrent(deleteTarget,deleteVersion)){
                SceneNode confirm=PanelStyle.card(runtime,parent);text(confirm,"确认删除“"+deleteName+"”？");PanelStyle.text(runtime,confirm,"仅删除本地库副本；保留原导入文件、服务端蓝图和已建世界。每次删除都需确认。",true);
                button(confirm,"确认删除本地副本",!busy&&!renamePending&&!filePending&&!serverDeletePending,SceneButtonVariant.DANGER,()->{if(deleteTarget==null||!deleteTarget.equals(row.identity)||!localActionCurrent(deleteTarget,deleteVersion))throw new IllegalStateException("删除确认已失效，请重新选择蓝图");startLocalFile(row,true);});button(confirm,"取消",!filePending,()->{deleteTarget=null;rebuild();});
            }
            if(filePending)PanelStyle.text(runtime,card,"本地文件操作已受理，等待结果；关闭页面不会撤回文件操作。",true);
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
        private void local(SceneNode cardsPane,SceneNode detail){
            if(localCards.isEmpty())text(PanelStyle.card(runtime,cardsPane),busy?"正在读取本地库…":"本地暂无匹配蓝图");
            for(int i=0;i<localCards.size();i+=libraryColumns){SceneNode row=PanelStyle.row(cardsPane);for(int j=i;j<Math.min(localCards.size(),i+libraryColumns);j++){LocalCards.Card card=localCards.get(j);blueprintCard(PanelStyle.cell(row),card.row,localSelected==card,()->{deleteTarget=null;serverDeleteConfirm=null;detailVersion++;localSelected=card;rebuild();});}}
            if(localSelected==null){text(PanelStyle.card(runtime,detail),"选择蓝图查看详情");return;}blueprintDetails(detail,localSelected.row,"本地");SceneNode management=PanelStyle.card(runtime,detail);PanelStyle.heading(runtime,management,"本地蓝图管理");renameControls(management,localSelected.row,"local");localFileControls(management,localSelected.row);button(management,"上传到服务端",!busy&&!renamePending&&!filePending&&!serverDeletePending,SceneButtonVariant.PRIMARY,()->{client.uploadCard(localSelected.path);status.set("已发起上传，请在传输页查看状态");});if(create!=null)PanelStyle.text(runtime,detail,"上传就绪后，在服务端页选择蓝图并明确创建。",true);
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
        @Override protected SceneNode getRoot(){return root;}
        @Override public void dispose(){if(closed)return;closed=true;LOG.info("ui.close panel={} tab={} createRequest={} queryVersion={}",mode,libraryTab,createRequest,queryVersion);if(mode.equals("library")&&create!=null){client.instances().onChanged(()->{});client.instances().onResult(reply->{});}for(UUID request:requests)client.tools().detach(request);requests.clear();if(mount!=null)mount.dispose();super.dispose();}
    }
}
