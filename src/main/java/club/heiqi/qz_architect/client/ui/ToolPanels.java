package club.heiqi.qz_architect.client.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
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
import club.heiqi.uilib.ui.scene.control.SceneButton;
import club.heiqi.uilib.ui.scene.control.SceneInputType;
import club.heiqi.uilib.ui.scene.control.SceneScrollbar;
import club.heiqi.uilib.ui.scene.control.SceneTextInput;
import club.heiqi.uilib.ui.scene.host.AbstractSceneHostWidget;
import club.heiqi.uilib.ui.scene.host.lwjgl.LwjglInputSource;
import club.heiqi.uilib.ui.scene.host.lwjgl.LwjglStateReader;
import club.heiqi.uilib.ui.scene.layout.CrossAxisAlign;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.MountHandle;
import club.heiqi.uilib.ui.scene.runtime.SceneScrolls;
import club.heiqi.uilib.ui.scene.theme.SceneSurfaceBinder;
import club.heiqi.uilib.ui.scene.theme.SceneTheme;
import club.heiqi.uilib.ui.scene.theme.SceneThemes;
import club.heiqi.uilib.ui.screen.McScreenBridge;
import club.heiqi.uilib.ui.screen.UiScreenManager;

/** 工具只打开正式 scene；摘要选择和明确创建分开，关闭不会撤回服务端作业。 */
public final class ToolPanels {
    private ToolPanels() {}
    public static void openLibrary(ClientRuntime runtime,Function<ToolMessage.LibraryRow,UUID> create){open(runtime,null,"library",create);}
    public static void openSelection(ClientRuntime runtime,ToolController controller){open(runtime,controller,"selection",null);}
    public static void openProgress(ClientRuntime runtime){open(runtime,null,"progress",null);}
    public static void openModes(ClientRuntime runtime,ToolController controller){open(runtime,controller,"modes",null);}
    private static void open(ClientRuntime runtime,ToolController controller,String mode,Function<ToolMessage.LibraryRow,UUID> create){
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
        Screen(GuiScreen parent,Surface surface){super(parent,surface);}
        @Override public boolean doesGuiPauseGame(){return false;}
        @Override public void drawDefaultBackground(){if(Minecraft.getMinecraft().theWorld==null)super.drawDefaultBackground();}
    }
    private static final class Surface extends AbstractSceneHostWidget {
        private final ClientRuntime client;
        private final ToolController controller;
        private final Function<ToolMessage.LibraryRow,UUID> create;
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
        private ToolMessage.LibraryRow selected;
        private UUID cursor,createRequest,cancelRequest;
        private boolean mine=true,closed,busy,submitted;
        private long queryVersion;
        Surface(ClientRuntime client,ToolController controller,String mode,Function<ToolMessage.LibraryRow,UUID> create){
            super(new LwjglInputSource(new LwjglStateReader()));this.client=client;this.controller=controller;this.mode=mode;this.create=create;
            runtime.__runRoot(()->{
                root=SceneNode.column();root.setFillParentWidth(true);root.setFillParentHeight(true);root.setCrossAxisAlign(mode.equals("library")?CrossAxisAlign.CENTER:CrossAxisAlign.START);root.setPadding(12);
                SceneNode row=SceneNode.row(6);row.setFillParentWidth(true);row.setFillParentHeight(true);row.setMaxWidth(mode.equals("library")?880:420);
                SceneNode viewport=SceneNode.column();viewport.setFillParentHeight(true);viewport.setFlexGrow(1);viewport.setScrollable(true);viewport.setClipChildren(true);viewport.setPadding(10);surface(viewport,SceneTheme.Role.GROUP);
                runtime.bind(runtime.fontEpochSignal(),ignored->{if(content!=null)rebuild();});
                content=column();viewport.appendChild(content);row.appendChild(viewport);row.appendChild(SceneScrollbar.createDefault(runtime,viewport,SceneScrolls.attach(runtime,viewport)).column());root.appendChild(row);rebuild();
            });
            if(mode.equals("library")&&create!=null){
                client.instances().onChanged(this::rebuild);
                client.instances().onResult(reply->{
                if(closed)return;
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
            if(mode.equals("library")||mode.equals("progress"))run(()->query(null));
        }
        private SceneNode column(){SceneNode node=SceneNode.column();node.setFillParentWidth(true);node.setGap(8);return node;}
        private void surface(SceneNode node,SceneTheme.Role role){SceneSurfaceBinder.bind(runtime,node,SceneThemes.surface(runtime,role),()->true,runtime.interactionState(node));}
        private SceneNode text(SceneNode parent,String value){SceneNode node=new SceneNode();node.setFillParentWidth(true);node.setText(value);node.setHitTestable(false);runtime.bind(SceneThemes.foreground(runtime),node::setTextColor);parent.appendChild(node);return node;}
        private void button(SceneNode parent,String label,boolean enabled,Runnable action){runtime.mount(parent,SceneButton.create(runtime,new SceneButton.Props(Signal.create(label),Signal.create(enabled),()->run(action))));}
        private void input(SceneNode parent,String label,Signal<String> value,boolean number,Consumer<String> changed){
            text(parent,label);runtime.mount(parent,SceneTextInput.create(runtime,SceneTextInput.Props.builder(value).maxLength(number?20:4096).inputType(number?SceneInputType.NUMBER:SceneInputType.TEXT).onChange(next->{value.set(next);run(()->changed.accept(next));}).build()));
        }
        private void run(Runnable action){try{action.run();}catch(IllegalArgumentException|IllegalStateException|ArithmeticException e){boolean waiting=busy;busy=false;if(waiting)rebuild();status.set(e.getMessage()==null?"输入不可用":e.getMessage());}}
        private void rebuild(){if(closed)return;if(mount!=null)mount.dispose();mount=runtime.mount(content,this::page);}
        private SceneNode page(){
            SceneNode n=column();runtime.bind(status,text(n,status.get())::setText);
            if(busy)button(n,"结束本地等待（只查询，不重发捕获）",true,()->{
                for(UUID request:requests)client.tools().detach(request);requests.clear();queryVersion++;busy=false;
                if(mode.equals("selection"))submitted=true;
                status.set("结果未确认，可打开进度查看当前捕获；不会重发");rebuild();
            });
            if(mode.equals("modes"))modes(n);else if(mode.equals("selection"))selection(n);else if(mode.equals("progress"))progress(n);else library(n);
            return n;
        }
        private void modes(SceneNode n){
            text(n,"选区工具模式");button(n,"选区",true,()->{controller.setProgressMode(false);closeScreen();});button(n,"捕获进度",true,()->{controller.setProgressMode(true);closeScreen();});
            text(n,"切换保留当前选区。选区模式右键点选两个角，进度模式只读观察。");
        }
        private void selection(SceneNode n){
            text(n,"当前选区");ToolController.Selection selection=controller.selection();
            corner(n,0,selection.first);corner(n,1,selection.second);updateDimensions();runtime.bind(dimensions,text(n,dimensions.get())::setText);
            input(n,"捕获名称（留空使用服务端接管时间）",name,false,ignored->{});
            button(n,"开始捕获",client.tools().ready()&&selection.first!=null&&selection.second!=null&&!busy&&!submitted,()->{
                ToolController.Selection current=controller.selection();if(current.first==null||current.second==null)throw new IllegalStateException("先确定两个角点");
                busy=true;rebuild();
                // 控制器持有接管确认：关闭页只停止观察，不丢失工具模式的服务端事实。
                controller.captureSelection(name.get(),reply->{
                    if(closed)return;busy=false;
                    if(!reply.error.isEmpty()){status.set(reply.error);rebuild();return;}
                    submitted=true;
                    if(reply.kind!=ToolMessage.Kind.CAPTURED||reply.capture==null){status.set("捕获结果未确认；请查询进度，不自动重发");rebuild();return;}
                    status.set("服务端已接管捕获");controller.captureAccepted();
                });
            });
            button(n,"重新选区",!busy,()->{controller.restart();closeScreen();});button(n,"查看当前捕获进度",true,()->openProgress(client));text(n,"关闭保留选区；服务端接管后修改选区只影响下一次捕获。");
        }
        private void corner(SceneNode n,int index,long[] value){
            SceneNode label=text(n,index==0?"第一个角点（绿色）":"第二个角点（橙色）");label.setTextColor(index==0?0xFF55FF55:0xFFFFA040);if(value==null){text(n,"尚未选择");return;}
            List<Signal<String>> fields=new ArrayList<>();for(long coordinate:value)fields.add(Signal.create(Long.toString(coordinate)));
            for(int axis=0;axis<3;axis++){input(n,"XYZ".substring(axis,axis+1),fields.get(axis),true,ignored->{controller.setCorner(index,Long.parseLong(fields.get(0).get()),Long.parseLong(fields.get(1).get()),Long.parseLong(fields.get(2).get()));updateDimensions();});}
            button(n,"重新点选此角",!busy,()->{controller.reselect(index);closeScreen();});
        }
        private void updateDimensions(){
            ToolController.Selection selection=controller.selection();if(selection.first==null||selection.second==null){dimensions.set("等待完整选区");return;}
            long[] a=selection.first,b=selection.second;StringBuilder result=new StringBuilder("尺寸：");
            for(int axis=0;axis<3;axis++){if(axis>0)result.append(" × ");result.append(Math.addExact(Math.subtractExact(Math.max(a[axis],b[axis]),Math.min(a[axis],b[axis])),1));}dimensions.set(result.toString());
        }
        private void library(SceneNode n){
            text(n,"蓝图库");
            SceneNode tabs=SceneNode.row(5);tabs.setFillParentWidth(true);n.appendChild(tabs);
            for(String tab:new String[]{"local","server","transfers"})button(tabs,tab.equals("local")?"本地":tab.equals("server")?"服务端":"传输",!busy,()->{libraryTab=tab;cursor=null;selected=null;localSelected=null;query(null);});
            if(libraryTab.equals("transfers")){transfers(n);return;}
            input(n,"按名称搜索",search,false,ignored->{});button(n,"搜索／刷新",!busy,()->query(null));
            if(libraryTab.equals("local")){local(n);return;}
            text(n,"封面尚未提供时使用文字占位；点击卡片只选择。");
            for(ToolMessage.LibraryRow card:cards)button(n,(card==selected?"● ":"")+card.name+" · "+card.sizeX+" × "+card.sizeY+" × "+card.sizeZ,!busy&&!submitted,()->{selected=card;rebuild();});
            if(selected!=null){text(n,"名称："+selected.name);text(n,"捕获者："+selected.owner);button(n,"主动下载到本地",!busy,()->{client.downloadCard(selected.identity);status.set("已发起主动下载；关闭库页仍继续，可在传输页刷新状态");});text(n,"尺寸："+selected.sizeX+" × "+selected.sizeY+" × "+selected.sizeZ);
                if(create!=null)button(n,"在已记录目标创建",!busy&&!submitted,()->{createRequest=create.apply(selected);submitted=true;status.set("已明确请求创建；等待服务器结果");rebuild();});
            }
            if(create==null)text(n,"蓝图库工具只浏览和传输；使用放置工具选择目标后创建。");
            if(createRequest!=null){
                InstanceClient.Pending pending=client.instances().pending().get(createRequest);
                button(n,"取消当前创建",pending!=null&&pending.creationToken()!=null&&cancelRequest==null,()->{cancelRequest=client.instances().cancelCreation(createRequest);status.set("等待服务器确认取消创建");rebuild();});
                if(pending==null||pending.creationToken()==null)text(n,"尚未取得创建接管身份，先查询当前状态；不能假称已经取消。");
                button(n,"查询当前创建状态（不重发）",true,()->{client.instances().markUnconfirmed(createRequest);client.instances().queryDirectory();status.set("结果未确认，已查询当前实例目录");});
            }
            button(n,"下一页",cursor!=null&&!busy,()->query(cursor));
        }
        private void local(SceneNode n){
            input(n,"导入 PNG 文件路径",importPath,false,ignored->{});
            button(n,"明确导入 PNG",!busy,()->{
                busy=true;long version=++queryVersion;rebuild();client.localCards().importPng(Paths.get(importPath.get()),card->{if(closed||version!=queryVersion)return;busy=false;status.set("PNG 已校验并导入本地库");query(null);},error->{if(closed||version!=queryVersion)return;busy=false;status.set(error);rebuild();});
            });
            for(LocalCards.Card card:localCards)button(n,(card==localSelected?"● ":"")+card.row.name+" · "+card.row.sizeX+" × "+card.row.sizeY+" × "+card.row.sizeZ,!busy,()->{localSelected=card;rebuild();});
            if(localSelected!=null){
                text(n,"名称："+localSelected.row.name);text(n,"尺寸："+localSelected.row.sizeX+" × "+localSelected.row.sizeY+" × "+localSelected.row.sizeZ);
                button(n,"主动上传到服务端",!busy,()->{client.uploadCard(localSelected.path);status.set("已发起上传；传输页刷新到 READY 后，切服务端页选择卡片并明确创建");});
                if(create!=null)text(n,"本地卡片先上传；服务器确认 READY 后，去服务端页明确创建，不自动重发创建请求。");
            }
            button(n,"下一页",cursor!=null&&!busy,()->query(cursor));
        }
        private void transfers(SceneNode n){
            text(n,"主动传输与共享内容需求 · 当前状态");button(n,"刷新传输状态",true,()->{status.set("已刷新当前传输快照");rebuild();});
            for(ContentMessage message:client.transferStates()){
                text(n,(message.identity==null?"正在校验蓝图身份":message.identity.id.toString())+" · "+message.state+" · "+message.reason);
                if(message.token==null||!client.manualTransfer(message.token))continue;
                button(n,"手动重试此用途",message.state==TransferReceiver.State.FAILED&&message.retryable,()->{client.retryManualTransfer(message.token);status.set("已明确请求重试当前内容用途");});
                button(n,"释放此传输用途",true,()->{client.releaseManualTransfer(message.token);status.set("已释放此用途；其它需求继续");});
            }
            text(n,"关闭不取消主动传输。这里显示实际状态，不伪造总进度。");
        }
        private void progress(SceneNode n){
            text(n,"捕获进度 · 只读");button(n,mine?"我的（切换服务器全部）":"服务器全部（切换我的）",!busy,()->{mine=!mine;query(null);});button(n,"刷新当前作业",!busy,()->query(null));
            for(ToolMessage.ProgressRow row:progress)text(n,row.name+" · "+row.owner+" · 维度 "+row.world+" · "+row.state+" · "+row.status+" · "+row.sizeX+" × "+row.sizeY+" × "+row.sizeZ);
            button(n,"下一页",cursor!=null&&!busy,()->query(cursor));text(n,"这里显示当前真实阶段，不伪造百分比；关闭不会停止捕获。");
        }
        private void query(UUID next){
            if(closed||busy)return;
            if(mode.equals("library")&&libraryTab.equals("transfers")){rebuild();return;}
            busy=true;long version=++queryVersion;status.set("正在查询");rebuild();
            if(mode.equals("library")&&libraryTab.equals("local")){
                client.localCards().read(next,search.get(),page->{if(closed||version!=queryVersion)return;busy=false;localCards.clear();localCards.addAll(page.cards);cursor=page.more?page.cursor:null;localSelected=null;status.set("已取得校验后的本地卡片摘要");rebuild();},error->{if(closed||version!=queryVersion)return;busy=false;status.set(error);rebuild();});return;
            }
            Consumer<ToolMessage> response=reply->{
                requests.remove(reply.request);if(closed||version!=queryVersion)return;busy=false;if(!reply.error.isEmpty()){status.set(reply.error);rebuild();return;}
                cursor=reply.more?reply.cursor:null;cards.clear();progress.clear();cards.addAll(reply.library);progress.addAll(reply.progress);selected=null;status.set("已取得服务器当前摘要");rebuild();
            };
            requests.add(mode.equals("progress")?client.tools().progress(mine,next,response):client.tools().library(next,search.get(),response));
        }
        private void closeScreen(){Minecraft.getMinecraft().displayGuiScreen(null);}
        @Override protected SceneNode getRoot(){return root;}
        @Override public void dispose(){if(closed)return;closed=true;if(mode.equals("library")&&create!=null){client.instances().onChanged(()->{});client.instances().onResult(reply->{});}for(UUID request:requests)client.tools().detach(request);requests.clear();if(mount!=null)mount.dispose();super.dispose();}
    }
}
