package club.heiqi.qz_architect.client.ui;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.client.ClientRuntime;
import club.heiqi.qz_architect.platform.forge.ArchitectDiagnostics;
import club.heiqi.qz_architect.proxy.ClientProxy;
import club.heiqi.uilib.ui.host.minecraft.MinecraftSceneScreen;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneCommand;
import club.heiqi.uilib.ui.scene.control.SceneIconButton;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;
import club.heiqi.uilib.ui.settings.SettingsFields;
import club.heiqi.uilib.ui.settings.SettingsTemplate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;

/** 配置草稿归页面；保存独立于世界与页面，回执只能更新仍在前台的同一页。
 * 页面外壳采用 UILib 文档式设置模板，正文与操作沿宿主视口排布，不套固定尺寸模态卡。 */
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
            SettingsTemplate template=new SettingsTemplate(() -> ToolText.trackedText("settings"))
                .description(() -> ToolText.trackedText("settings_hint"))
                .labels(() -> ToolText.trackedText("close"),() -> ToolText.trackedText("settings_sections"))
                .section("diagnostics",() -> ToolText.trackedText("settings_diagnostics"),
                    () -> ToolText.trackedText("settings_debug_hint"),SceneIconButton.Symbol.SLIDERS,this::diagnostics)
                .section("efficiency",() -> ToolText.trackedText("settings_efficiency_section"),
                    () -> ToolText.trackedText("settings_efficiency_hint"),SceneIconButton.Symbol.SLIDERS,this::efficiency)
                .feedback(this::feedback)
                .action(() -> ToolText.trackedText("settings_defaults"),SceneCommand.of(this::editable,this::defaults),false)
                .action(() -> ToolText.trackedText("cancel"),SceneCommand.of(this::current,this::leave),false)
                .action(saveLabel(),SceneCommand.of(this::editable,this::save),true)
                .onClose(this::leave);
            page.mountOwned(template.create(page));
        }
        /** 字段与说明进入模板正文；间距随主题字号更新。 */
        private SceneNode diagnostics(ScenePageContext page) {
            SettingsFields fields=new SettingsFields(page);
            SceneNode content=PanelStyle.column().bind(NodeBinding.value(() -> PanelStyle.em(page),SceneNode::gap));
            content.add(fields.toggle(() -> ToolText.trackedText("settings_debug"),() -> ToolText.trackedText("settings_debug_hint"),
                debug,next -> edit(debug,next),this::editable,() -> ""));
            PanelStyle ui=new PanelStyle(page,ToolText::trackedText);
            ui.label(content,"settings_draft_hint",true);
            return ui.own(content);
        }
        private SceneNode efficiency(ScenePageContext page){
            SettingsFields fields=new SettingsFields(page);
            SceneNode content=PanelStyle.column();
            content.add(fields.toggle(() -> ToolText.trackedText("settings_efficiency"),() -> ToolText.trackedText("settings_efficiency_hint"),
                efficiency,next -> edit(efficiency,next),this::editable,() -> ""));
            PanelStyle ui=new PanelStyle(page,ToolText::trackedText);
            ui.label(content,"settings_persistence",true);return ui.own(content);
        }
        private SceneNode feedback(ScenePageContext page) {
            SceneNode status=PanelStyle.column();
            PanelStyle ui=new PanelStyle(page,ToolText::trackedText);ui.text(status,status(),true);
            return ui.own(status);
        }
        private ReadableSignal<String> saveLabel(){
            return () -> ToolText.trackedText(client.diagnosticsSaving().get()?"settings_saving":"settings_save");
        }
        private ReadableSignal<String> status(){
            return () -> {
                if(client.diagnosticsSaving().get())return ToolText.trackedText("settings_saving");
                String current=message.get();
                return current.isEmpty()?"":ToolText.trackedText(current,problem);
            };
        }
        private void edit(Signal<Boolean> value,boolean next){
            if(editable()){edited=true;value.set(next);message.set("");}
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
