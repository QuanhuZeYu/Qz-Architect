package club.heiqi.qz_architect.client.ui;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import club.heiqi.qz_architect.client.ClientRuntime;
import club.heiqi.qz_architect.core.instance.Adjustment;
import club.heiqi.qz_architect.core.instance.InstanceDirectory.OperationKind;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.instance.InstanceWireCodec.Detail;
import club.heiqi.qz_architect.core.instance.InstanceWireCodec.Row;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.uilib.ui.reactive.Computed;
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

/** 正式 UILib scene 面板。世界继续运行；观察只取得事实，本地试调不广播。 */
public final class ArchitectPanel {
    private ArchitectPanel() {}
    public static void open(ClientRuntime client) {
        Minecraft mc=Minecraft.getMinecraft();
        if(mc.theWorld==null||mc.thePlayer==null||client.instances()==null)return;
        UiScreenManager.getInstance().enqueue(()->{
            if(mc.theWorld==null||mc.thePlayer==null||mc.currentScreen instanceof Screen)return;
            Surface surface=new Surface(client,mc.thePlayer.getUniqueID());
            mc.displayGuiScreen(new Screen(mc.currentScreen,surface));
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
        private final Signal<String> blueprint=Signal.create("");
        private final Signal<String> hash=Signal.create("");
        private final Signal<String> x=Signal.create("0"),y=Signal.create("0"),z=Signal.create("0");
        private final Signal<String> dx=Signal.create("0"),dy=Signal.create("0"),dz=Signal.create("0");
        private final Signal<String> opacity=Signal.create("0.5");
        private final Signal<InstanceFacts.Type> type=Signal.create(InstanceFacts.Type.SURVIVAL);
        private final Signal<InstanceFacts.Display> display=Signal.create(InstanceFacts.Display.TERRAIN);
        private final Signal<SpatialTransform.Frame> frame=Signal.create(SpatialTransform.Frame.WORLD);
        private final InstancePanelController model;
        private final ClientRuntime client;
        private UUID preview;
        private SceneNode root,content;
        private MountHandle mount;
        private boolean disposed;
        Surface(ClientRuntime client,UUID player){
            super(new LwjglInputSource(new LwjglStateReader()));
            this.client=client;
            model=new InstancePanelController(client.instances(),player,this::changed);
            runtime.__runRoot(()->{
                root=SceneNode.column();root.setFillParentWidth(true);root.setFillParentHeight(true);root.setPadding(12);root.setGap(8);
                root.setCrossAxisAlign(CrossAxisAlign.CENTER);surface(root,SceneTheme.Role.PANEL);
                SceneNode scroll=SceneNode.row(6);scroll.setFillParentWidth(true);scroll.setFillParentHeight(true);scroll.setMaxWidth(760);
                SceneNode viewport=SceneNode.column();viewport.setFillParentHeight(true);viewport.setFlexGrow(1);viewport.setScrollable(true);viewport.setClipChildren(true);viewport.setPadding(10);
                surface(viewport,SceneTheme.Role.GROUP);scroll.appendChild(viewport);
                content=column();viewport.appendChild(content);
                scroll.appendChild(SceneScrollbar.createDefault(runtime,viewport,SceneScrolls.attach(runtime,viewport)).column());root.appendChild(scroll);
                runtime.bind(Computed.create(()->pulse.get()+":"+page.get()+":"+runtime.fontEpochSignal().get()),ignored->rebuild());
            });
            model.run(model::query);
        }
        private void changed(){
            if(disposed)return;
            syncPreview();pulse.set(pulse.get()+1);
        }
        private void hidePreview(){
            if(preview!=null){UUID old=preview;preview=null;client.hideInstancePreview(old);}
        }
        /** 仅变化时投影这个面板的当前用途；不从目录生成全世界实例，不每帧重开内容。 */
        private void syncPreview(){
            if(disposed)return;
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
        private SceneNode column(){SceneNode n=SceneNode.column();n.setFillParentWidth(true);n.setGap(8);return n;}
        private void surface(SceneNode n,SceneTheme.Role role){
            SceneSurfaceBinder.bind(runtime,n,SceneThemes.surface(runtime,role),()->true,runtime.interactionState(n));
        }
        private void rebuild(){if(disposed)return;if(mount!=null)mount.dispose();mount=runtime.mount(content,this::buildPage);}
        private SceneNode text(SceneNode parent,String value){
            SceneNode n=new SceneNode();n.setText(value);n.setHitTestable(false);n.setFillParentWidth(true);
            runtime.bind(SceneThemes.foreground(runtime),n::setTextColor);parent.appendChild(n);return n;
        }
        private void button(SceneNode parent,String label,boolean enabled,Runnable action){
            runtime.mount(parent,SceneButton.create(runtime,new SceneButton.Props(Signal.create(label),Signal.create(enabled),()->model.run(action))));
        }
        private void input(SceneNode parent,String label,Signal<String> value,boolean number,int length){
            text(parent,label);
            runtime.mount(parent,SceneTextInput.create(runtime,SceneTextInput.Props.builder(value).maxLength(length)
                .inputType(number?SceneInputType.NUMBER:SceneInputType.TEXT).onChange(next->{value.set(next);if(value==opacity)syncPreview();}).build()));
        }
        private SceneNode buildPage(){
            SceneNode n=column();text(n,"Qz Architect · 实例控制");
            text(n,model.client.ready()?(model.client.directoryUpdating()?"目录同步中；当前仍显示上次完整目录":"已连接服务器") : "服务器连接／事实恢复握手中");
            text(n,model.message());
            runtime.bind(previewError,text(n,previewError.get())::setText);
            if(model.client.refreshError()!=null)text(n,model.client.refreshError());
            button(n,"查询当前状态",true,model::query);
            if(model.waiting())button(n,"结束本地等待（不重发修改）",true,model::endWaiting);
            directory(n);details(n);create(n);return n;
        }
        private void directory(SceneNode n){
            text(n,"服务器实例 · 点击只读观察");
            List<Row> rows=new ArrayList<>(model.client.directory().values());
            int pages=Math.max(1,(rows.size()+11)/12),index=Math.min(page.get(),pages-1);
            text(n,"第 "+(index+1)+" / "+pages+" 页，共 "+rows.size()+" 个实例");
            for(int at=index*12;at<Math.min(rows.size(),index*12+12);at++){
                Row row=rows.get(at);
                button(n,(row.id.equals(model.selected())?"● ":"")+row.id+" · 维度 "+row.dimension+" · "+(row.type==InstanceFacts.Type.CREATIVE?"创造":"生存")
                    +" · "+(row.phase==InstanceFacts.Phase.ADJUSTING?"调整":"已固定"),!model.waiting()&&model.editing()==null,()->model.select(row.id));
            }
            button(n,"上一页",index>0,()->page.set(index-1));button(n,"下一页",index+1<pages,()->page.set(index+1));
        }
        private void details(SceneNode n){
            Detail d=model.detail();if(d==null){text(n,"选择实例后显示当前详情");return;}
            InstanceFacts f=d.facts;text(n,"实例 "+f.id);text(n,"创建者 "+f.owner+" · 维度 "+f.dimension);
            text(n,"尺寸 "+f.sizeX+" × "+f.sizeY+" × "+f.sizeZ+" · 世界锚点 "+InstancePanelController.position(f.transform));
            text(n,"方向 "+Arrays.toString(f.transform.basis())+" · "+(f.phase==InstanceFacts.Phase.ADJUSTING?"可调整":"内容与变换已永久固定"));
            text(n,"扫描："+scanLabel(f.scan));
            text(n,"展示："+(f.display==InstanceFacts.Display.TERRAIN?"地形":"逐方块")+" · 透明度 "+f.opacity);
            if(f.contentProblem!=null)text(n,"蓝图内容不可用："+f.contentProblem);
            if(!model.current())text(n,"详情已过时或正在读取，请查询后再修改");
            text(n,d.operation==null?"编辑空闲":"当前操作者 "+d.operation.player+" · 连接 "+d.operation.connection+" · "+(d.operation.kind==OperationKind.ADJUSTMENT?"调整":"展示编辑"));
            boolean idle=model.current()&&!model.waiting()&&d.operation==null;
            button(n,"开始调整",idle&&f.phase==InstanceFacts.Phase.ADJUSTING,()->model.begin(OperationKind.ADJUSTMENT));
            button(n,"编辑展示",idle,()->{opacity.set(Float.toString(f.opacity));display.set(f.display);model.begin(OperationKind.DISPLAY);});
            if(model.editing()==OperationKind.ADJUSTMENT)adjust(n);
            if(model.editing()==OperationKind.DISPLAY)showDisplay(n);
            if(d.operation!=null&&model.editing()==null)button(n,"结束当前查询到的本人编辑",model.current()&&!model.waiting(),model::abandonObserved);
            button(n,f.scan==InstanceFacts.Scan.RUNNING?"停止扫描":f.scan==InstanceFacts.Scan.NOT_REQUESTED?"固定内容并开始扫描":"重新扫描",idle&&f.scan!=InstanceFacts.Scan.STOPPING,()->model.prepare("scan"));
            button(n,"取消实例",model.current()&&!model.waiting(),()->model.prepare("cancel"));
            button(n,"管理员删除实例",model.current()&&!model.waiting(),()->model.prepare("admin"));
            String confirmation=model.confirmation();if(!confirmation.isEmpty()){
                text(n,confirmation);button(n,"确认当前实例状态",true,model::confirm);button(n,"返回",true,model::dismissConfirmation);
            }
        }
        private void adjust(SceneNode n){
            boolean enabled=model.qualified()&&!model.waiting();
            text(n,"本地试调 · "+model.intentCount()+" 步 · 锚点 "+InstancePanelController.position(model.trial()));
            text(n,"本地方向 "+Arrays.toString(model.trial().basis())+"；仅提交后共享变更");
            button(n,"参照系："+(frame.get()==SpatialTransform.Frame.WORLD?"世界":"蓝图局部")+"（点击切换）",enabled,()->{frame.set(frame.get()==SpatialTransform.Frame.WORLD?SpatialTransform.Frame.LOCAL:SpatialTransform.Frame.WORLD);pulse.set(pulse.get()+1);});
            input(n,"平移 X（整格）",dx,true,20);input(n,"平移 Y（整格）",dy,true,20);input(n,"平移 Z（整格）",dz,true,20);
            button(n,"加入平移",enabled,()->model.append(Adjustment.translate(Long.parseLong(dx.get()),Long.parseLong(dy.get()),Long.parseLong(dz.get()),frame.get())));
            for(SpatialTransform.Axis axis:SpatialTransform.Axis.values()){
                button(n,"绕 "+axis+" 轴 +90°",enabled,()->model.append(Adjustment.rotate(axis,1,frame.get())));
                button(n,"绕 "+axis+" 轴 -90°",enabled,()->model.append(Adjustment.rotate(axis,-1,frame.get())));
                button(n,"沿 "+axis+" 轴镜像",enabled,()->model.append(Adjustment.mirror(axis,frame.get())));
            }
            button(n,"重置本次试调",enabled,model::resetTrial);button(n,"提交全部试调",enabled,model::commit);button(n,"放弃本次编辑",enabled,model::abandon);
        }
        private void showDisplay(SceneNode n){
            boolean enabled=model.qualified()&&!model.waiting();
            button(n,"展示模式："+(display.get()==InstanceFacts.Display.TERRAIN?"地形":"逐方块")+"（点击切换）",enabled,()->{display.set(display.get()==InstanceFacts.Display.TERRAIN?InstanceFacts.Display.PER_BLOCK:InstanceFacts.Display.TERRAIN);changed();});
            input(n,"透明度（0到1）",opacity,true,16);
            button(n,"应用展示设置",enabled,()->model.display(display.get(),Float.parseFloat(opacity.get())));button(n,"放弃展示编辑",enabled,model::abandon);
        }
        private void create(SceneNode n){
            text(n,"从服务器已有蓝图创建");text(n,"填写正式蓝图身份。缺失的本体由服务器报告；蓝图库与文件上传入口待接入。");
            input(n,"蓝图 UUID",blueprint,false,36);input(n,"本体 SHA-256",hash,false,64);
            input(n,"世界锚点 X",x,true,20);input(n,"世界锚点 Y",y,true,20);input(n,"世界锚点 Z",z,true,20);
            button(n,"实例类型："+(type.get()==InstanceFacts.Type.SURVIVAL?"生存":"创造")+"（点击切换）",!model.waiting(),()->{type.set(type.get()==InstanceFacts.Type.SURVIVAL?InstanceFacts.Type.CREATIVE:InstanceFacts.Type.SURVIVAL);pulse.set(pulse.get()+1);});
            button(n,"创建实例",model.client.ready()&&!model.waiting()&&model.editing()==null,()->model.create(new BlueprintIdentity(UUID.fromString(blueprint.get()),parseHash(hash.get())),Long.parseLong(x.get()),Long.parseLong(y.get()),Long.parseLong(z.get()),type.get()));
        }
        @Override protected SceneNode getRoot(){return root;}
        @Override public void dispose(){
            if(disposed)return;disposed=true;
            try{model.close();}finally{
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
    private static byte[] parseHash(String text){
        if(text.length()!=64)throw new IllegalArgumentException("本体哈希须为64位十六进制SHA-256");
        byte[] bytes=new byte[32];for(int at=0;at<bytes.length;at++){
            int hi=Character.digit(text.charAt(at*2),16),lo=Character.digit(text.charAt(at*2+1),16);
            if(hi<0||lo<0)throw new IllegalArgumentException("本体哈希含非十六进制字符");bytes[at]=(byte)((hi<<4)|lo);
        }return bytes;
    }
}
