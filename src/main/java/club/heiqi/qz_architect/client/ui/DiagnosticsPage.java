package club.heiqi.qz_architect.client.ui;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.client.ClientRuntime;
import club.heiqi.qz_architect.platform.forge.ArchitectDiagnostics;
import club.heiqi.qz_architect.proxy.ClientProxy;
import club.heiqi.uilib.ui.host.minecraft.MinecraftSceneScreen;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneSwitch;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;

/** 配置草稿归页面；保存独立于世界与页面，回执只能更新仍在前台的同一页。 */
public final class DiagnosticsPage {
    private DiagnosticsPage() {}
    static void open(ClientRuntime client) {
        Minecraft mc=Minecraft.getMinecraft();GuiScreen parent=mc.currentScreen;
        client.enqueueUi(() -> {
            if(mc.currentScreen==parent)mc.displayGuiScreen(new Screen(client,parent));
        });
    }
    /** Forge 通过公开的 GuiScreen 父页构造器反射进入，与浏览器入口共用整个页面。 */
    public static final class Screen extends MinecraftSceneScreen {
        private final Surface[] surface;
        public Screen(GuiScreen parent){this(((ClientProxy)QzArchitect.proxy).clientRuntime(),parent);}
        private Screen(ClientRuntime client,GuiScreen parent){this(client,parent,new Surface[1]);}
        private Screen(ClientRuntime client,GuiScreen parent,Surface[] surface){
            super(client.uiDomain(),page -> new Surface(page,client,parent,surface));this.surface=surface;
        }
        @Override public boolean doesGuiPauseGame(){return false;}
        @Override public void drawDefaultBackground(){if(Minecraft.getMinecraft().theWorld==null)super.drawDefaultBackground();}
    }
    private static final class Surface implements AutoCloseable {
        private final ClientRuntime client;
        private final GuiScreen parent;
        private final Signal<Boolean> debug,efficiency;
        private final Signal<String> message;
        private String problem="";
        private boolean closed,leaving,edited;
        Surface(ScenePageContext page,ClientRuntime client,GuiScreen parent,Surface[] surface) {
            // 挂载时 enabled 绑定立即核验页身份，必须先登记本次 Surface。
            this.client=client;this.parent=parent;surface[0]=this;page.own(this);
            debug=page.domain().signal(ArchitectDiagnostics.debugEnabled());efficiency=page.domain().signal(ArchitectDiagnostics.efficiencyEnabled());
            message=page.domain().signal("");
            // 保存中的页面可关闭并重开；新页未编辑时，在共享保存完成后接收最新事实。
            page.domain().effect(page.scope(),() -> {
                if(!client.diagnosticsSaving().get()&&!edited){
                    debug.set(ArchitectDiagnostics.debugEnabled());efficiency.set(ArchitectDiagnostics.efficiencyEnabled());
                }
            });
            PanelStyle ui=new PanelStyle(page);SceneNode panel=PanelStyle.full(PanelStyle.column());ui.surface(panel);
            ui.header(panel,"settings","settings_hint",this::leave);
            SceneNode body=ui.scroll(panel),diagnostics=ui.card(body);ui.heading(diagnostics,"settings_diagnostics");
            toggle(page,ui,diagnostics,debug,"settings_debug","settings_debug_hint");
            toggle(page,ui,diagnostics,efficiency,"settings_efficiency","settings_efficiency_hint");
            ui.label(body,"settings_persistence",true);ui.label(body,"settings_draft_hint",true);
            SceneNode footer=ui.footer(panel);
            ui.text(footer,() -> client.diagnosticsSaving().get()?ToolText.trackedText("settings_saving"):
                message.get().isEmpty()?"":ToolText.trackedText(message.get(),problem),false);
            SceneNode actions=ui.actions(footer);
            ui.button(actions,() -> ToolText.trackedText("settings_defaults"),PanelStyle.ActionStyle.STANDARD,this::defaults)
                .bind(NodeBinding.value(this::editable,SceneNode::enabled));
            ui.button(actions,() -> ToolText.trackedText("cancel"),PanelStyle.ActionStyle.STANDARD,this::leave);
            ui.button(actions,() -> ToolText.trackedText(client.diagnosticsSaving().get()?"settings_saving":"settings_save"),PanelStyle.ActionStyle.PRIMARY,this::save)
                .bind(NodeBinding.value(this::editable,SceneNode::enabled));
            page.mountOwned(PanelStyle.frame(page,panel,true,94,48).onEscape(() -> {leave();return true;}));
        }
        private void toggle(ScenePageContext page,PanelStyle ui,SceneNode parent,Signal<Boolean> value,String key,String hint) {
            SceneNode row=PanelStyle.row(10).padding(6);parent.add(row);
            SceneNode description=PanelStyle.cell(row);ui.label(description,key,false);ui.label(description,hint,true);
            row.add(SceneSwitch.create(page,value,() -> ToolText.trackedText(key),page.theme(),next -> {
                if(editable()){edited=true;value.set(next);message.set("");}
            },false).size(Size.natural(),Size.natural()).bind(NodeBinding.value(this::editable,SceneNode::enabled)));
        }
        private boolean current(){
            GuiScreen active=Minecraft.getMinecraft().currentScreen;
            return !closed&&!leaving&&active instanceof Screen&&((Screen)active).surface[0]==this;
        }
        private boolean editable(){return current()&&!client.diagnosticsSaving().get();}
        private void defaults(){
            if(!editable())return;edited=true;debug.set(false);efficiency.set(false);message.set("settings_defaults_pending");
        }
        private void save() {
            if(!editable())return;message.set("");
            try {client.configureDiagnostics(debug.get(),efficiency.get(),result -> {
                if(!current())return;
                if(result.success()){edited=false;message.set("settings_saved");}
                else{problem=result.error;message.set("settings_save_failed");}
            });}catch(IllegalStateException error){problem=error.getMessage();message.set("settings_save_failed");}
        }
        private void leave(){if(!current())return;leaving=true;client.enqueueUi(() -> {
            GuiScreen active=Minecraft.getMinecraft().currentScreen;
            if(active instanceof Screen&&((Screen)active).surface[0]==this)Minecraft.getMinecraft().displayGuiScreen(parent);
        });}
        @Override public void close(){closed=true;}
    }
}
