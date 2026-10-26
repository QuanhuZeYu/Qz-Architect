package club.heiqi.qz_architect.client.ui;

import java.nio.file.Files;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.awt.image.BufferedImage;
import java.util.concurrent.CompletableFuture;
import javax.imageio.ImageIO;
import static org.lwjgl.glfw.GLFW.glfwGetCurrentContext;
import static org.lwjgl.glfw.GLFW.glfwSetWindowSize;
import static org.lwjgl.opengl.GL11.GL_FRONT;
import static org.lwjgl.opengl.GL11.GL_NO_ERROR;
import static org.lwjgl.opengl.GL11.GL_READ_BUFFER;
import static org.lwjgl.opengl.GL11.GL_RGBA;
import static org.lwjgl.opengl.GL11.GL_UNSIGNED_BYTE;
import static org.lwjgl.opengl.GL11.glFinish;
import static org.lwjgl.opengl.GL11.glGetError;
import static org.lwjgl.opengl.GL11.glGetInteger;
import static org.lwjgl.opengl.GL11.glReadBuffer;
import static org.lwjgl.opengl.GL11.glReadPixels;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import club.heiqi.uilib.host.desktop.DesktopPageServices;
import club.heiqi.uilib.host.desktop.DesktopWindow;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.host.ScenePage;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.qz_architect.core.space.SpatialTransform.Axis;
import club.heiqi.uilib.ui.scene.inspection.SceneInspectionSnapshot;
import club.heiqi.uilib.ui.scene.semantics.SceneSemanticRequest;
import club.heiqi.uilib.ui.scene.semantics.SceneSemanticSnapshot;
import club.heiqi.uilib.ui.scene.semantics.SceneSemantics;
import club.heiqi.uilib.ui.scene.localization.LocalizationBinding;
import club.heiqi.uilib.ui.scene.localization.LocalizationFlow;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;
import club.heiqi.uilib.ui.settings.SettingsPage;

/** Architect 自有桌面入口；同一实例声明由 UILib 正式宿主完成输入、字体、布局与绘制。 */
public final class ArchitectDesktop {
    private ArchitectDesktop(){}
    public static void main(String[] args)throws Exception {
        boolean capture=args.length>0&&"--capture".equals(args[0]);
        boolean profile=args.length>0&&"--profile".equals(args[0]);
        boolean position=args.length>0&&"--position".equals(args[0]);
        if(args.length>((capture||profile||position)?2:0))throw new IllegalArgumentException("用法：无参数人工预览；--capture / --position / --profile [输出目录] 有限取证");
        Path directory=Paths.get((capture||profile||position)&&args.length>1?args[1]:"architect-preview").toAbsolutePath();
        Preview[] preview=new Preview[1];
        Files.createDirectories(directory);
        ClassLoader loader=ArchitectDesktop.class.getClassLoader();
        String languageCode=System.getProperty("architect.language","zh_CN");
        try(LocalizationFlow language=new LocalizationFlow(languageCode,Locale.forLanguageTag(languageCode.replace('_','-')),
                selected->{java.io.InputStream input=loader.getResourceAsStream("assets/qz_architect/lang/"+selected+".lang");
                    if(input==null)throw new java.io.FileNotFoundException("Architect language: "+selected);return input;})){
            try(DesktopWindow window=DesktopWindow.openWithServices(directory.resolve("desktop.yaml"),
                services->preview[0]=new Preview(services,language,directory))){
                if(position)Evidence.positionRun(window,preview,directory);
                else if(profile)Evidence.profile(window,preview,directory);
                else if(capture)Evidence.run(window,preview,directory);
                else while(!window.shouldClose())window.frame();
            }

        }
    }
    private static final class Preview implements ScenePage {
        private enum Page { HOME, INSTANCE, SETTINGS }
        private final DesktopPageServices services;
        private final LocalizationFlow language;
        private final Path directory;
        private Signal<Page> selected;
        private Signal<List<SceneNode>> instance;
        private DesktopInstanceExample example;
        private InstancePanel panel;
        private ScenePageContext page;
        private PanelText text;
        private club.heiqi.uilib.ui.reactive.ReadableSignal<String> languageId;
        private SettingsPage settings;
        private boolean closed;
        private final java.util.concurrent.ExecutorService languageLoader=new java.util.concurrent.ThreadPoolExecutor(1,1,0,java.util.concurrent.TimeUnit.MILLISECONDS,new java.util.concurrent.ArrayBlockingQueue<>(1),task->{Thread thread=new Thread(task,"architect-language");thread.setDaemon(true);return thread;},new java.util.concurrent.ThreadPoolExecutor.AbortPolicy());
        private CompletableFuture<Void> languageChange=CompletableFuture.completedFuture(null);
        Preview(DesktopPageServices services,LocalizationFlow language,Path directory){this.services=services;this.language=language;this.directory=directory;}
        @Override public void build(ScenePageContext page){
            this.page=page;LocalizationBinding labels=page.localization(language);languageId=labels.language();
            text=(key,arguments)->labels.snapshot().get().format("qz_architect.tools."+key,arguments);
            selected=page.domain().signal(Page.HOME);instance=page.domain().signal(Collections.emptyList());
            PanelStyle ui=new PanelStyle(page,text);
            SceneNode menu=PanelStyle.full(PanelStyle.column());ui.surface(menu);
            ui.header(menu,"desktop_title","desktop_hint",()->selected.set(Page.HOME));
            SceneNode body=ui.scroll(menu);
            ui.button(body,()->text.text("desktop_position"),PanelStyle.ActionStyle.PRIMARY,
                ()->choose(DesktopInstanceExample.Scenario.CREATIVE,InstancePanel.Section.POSITION));
            for(DesktopInstanceExample.Scenario scenario:DesktopInstanceExample.Scenario.values()){
                String key="desktop_"+scenario.name().toLowerCase(Locale.ROOT);
                ui.button(body,()->text.text(key),PanelStyle.ActionStyle.STANDARD,()->choose(scenario));
            }
            ui.button(body,()->text.text("desktop_settings"),PanelStyle.ActionStyle.STANDARD,()->selected.set(Page.SETTINGS));
            ui.button(body,()->"中文 / English",PanelStyle.ActionStyle.STANDARD,()->selectLanguage("zh_CN".equals(languageId.get())?"en_US":"zh_CN"));
            SceneNode home=PanelStyle.frame(page,menu,true,94,48);home.bind(NodeBinding.value(()->selected.get()==Page.HOME,SceneNode::visible));
            settings=new SettingsPage(services.settings(),this::home);
            SceneNode configuration=settings.create(page);configuration.bind(NodeBinding.value(()->selected.get()==Page.SETTINGS,SceneNode::visible));
            SceneNode active=PanelStyle.full(PanelStyle.column()).gap(0)
                .bind(NodeBinding.value(()->selected.get()==Page.INSTANCE,SceneNode::visible))
                .bind(NodeBinding.ownedChildren(instance));
            page.mountOwned(PanelStyle.full(PanelStyle.column()).gap(0).add(home).add(configuration).add(active));
            services.onCloseRequested(complete->page.domain().execute(()->{if(selected.get()==Page.SETTINGS)settings.requestClose(complete);else complete.run();}));
            services.onReloadRequested(reload->page.domain().execute(()->{selectLanguage(languageId.get());if(selected.get()==Page.SETTINGS)settings.requestReload();else reload.run();}));
            page.own(()->{closed=true;languageLoader.shutdownNow();if(example!=null)example.close();});
        }
        private void selectLanguage(String selected){
            if(closed)return;
            // 语言资源加载离开输入状态域；发布经 LocalizationBinding 回域，旧页面不接收完成。
            languageChange=CompletableFuture.runAsync(()->{
                try{language.select(selected);}catch(java.io.IOException failure){throw new java.io.UncheckedIOException(failure);}
            },languageLoader).whenComplete((ignored,failure)->page.domain().enqueue(()->{
                if(closed)return;
                if(failure!=null)throw new IllegalStateException("桌面语言加载失败："+selected,failure);
                if(example!=null){example.refreshLanguage();if(panel!=null)panel.poll();}
            }));
        }
        private String label(String key,Object... arguments){return language.current().format("qz_architect.tools."+key,arguments);}
        private void choose(DesktopInstanceExample.Scenario scenario){choose(scenario,InstancePanel.Section.BUILD);}
        private void choose(DesktopInstanceExample.Scenario scenario,InstancePanel.Section initial){
            if(example!=null)example.close();example=new DesktopInstanceExample(page,directory,scenario,text);
            panel=new InstancePanel(page,example,example.id,text,this::home,initial);
            instance.set(Collections.singletonList(panel.node()));selected.set(Page.INSTANCE);panel.poll();
        }
        private void home(){
            if(example!=null){example.close();example=null;}panel=null;instance.set(Collections.emptyList());selected.set(Page.HOME);
        }
    }
    /** 有限开发取证只使用正式语义/检查快照；GLFW 调整窗口，GL 只读已呈现像素。 */
    private static final class Evidence {
        static void profile(DesktopWindow window,Preview[] holder,Path directory)throws Exception {
            await(window,window.ready());Preview preview=holder[0];resize(window,1280,900);
            org.lwjgl.glfw.GLFW.glfwSwapInterval(0);
            try(jdk.jfr.Recording recording=new jdk.jfr.Recording(jdk.jfr.Configuration.getConfiguration("profile"))){
                recording.start();
                activate(window,preview.label("desktop_creative"));
                StringBuilder result=new StringBuilder("{\n  \"width\":1280,\n  \"height\":900,\n  \"vsync\":false,\n  \"gpuSynchronized\":true,\n  \"scenes\":[\n");
                for(String section:new String[]{"tab_build","tab_position","tab_build","tab_position"}){
                    activate(window,preview.label(section));top(window);settle(window);
                    long[] idle=new long[90];
                    for(int index=0;index<idle.length;index++){glFinish();long start=System.nanoTime();window.frame();glFinish();idle[index]=System.nanoTime()-start;}
                    if(result.charAt(result.length()-1)!='\n')result.append(",\n");
                    result.append("    {\"section\":").append(quote(section)).append(",\"idleNanos\":").append(java.util.Arrays.toString(idle));
                    if("tab_position".equals(section)){
                        String right=direction(preview,"right","east","X+",1),left=direction(preview,"left","west","X−",1);
                        club.heiqi.uilib.ui.scene.layout.LayoutBox[] bounds=new club.heiqi.uilib.ui.scene.layout.LayoutBox[2];
                        for(SceneInspectionSnapshot.Entry entry:inspect(window,preview).entries){
                            if(right.equals(entry.name))bounds[0]=entry.worldBounds;if(left.equals(entry.name))bounds[1]=entry.worldBounds;
                        }
                        if(bounds[0]==null||bounds[1]==null)throw new IllegalStateException("圆盘缺少当前几何");
                        long[] hover=new long[90];
                        for(int index=0;index<hover.length;index++){
                            club.heiqi.uilib.ui.scene.layout.LayoutBox box=bounds[index%2];
                            glFinish();long start=System.nanoTime();cursor(window,box.x+box.width*.5,box.y+box.height*.5);
                            window.frame();glFinish();hover[index]=System.nanoTime()-start;
                        }
                        long[] moving=new long[60],moveStarts=new long[60];
                        for(int index=0;index<moving.length;index++){
                            SceneSemanticSnapshot.Entry entry=find(window,index%2==0?right:left,SceneSemantics.Action.ACTIVATE);
                            glFinish();moveStarts[index]=System.currentTimeMillis();long start=System.nanoTime();CompletableFuture<SceneSemanticRequest.Result> operation=window.semantic(SceneSemanticRequest.of(entry.id,SceneSemantics.Action.ACTIVATE));
                            do{window.frame();}while(!operation.isDone());window.frame();glFinish();moving[index]=System.nanoTime()-start;
                            if(operation.join()!=SceneSemanticRequest.Result.APPLIED)throw new IllegalStateException("连续移动请求未生效");
                        }
                        result.append(",\"hoverNanos\":").append(java.util.Arrays.toString(hover)).append(",\"moveRoundtripNanos\":").append(java.util.Arrays.toString(moving))
                            .append(",\"moveStartMillis\":").append(java.util.Arrays.toString(moveStarts));
                    }
                    result.append('}');
                }
                result.append("\n  ]\n}\n");Files.write(directory.resolve("frame-profile.json"),result.toString().replace(", ",",\n").getBytes(StandardCharsets.UTF_8));
                recording.stop();recording.dump(directory.resolve("frames.jfr"));
            }
            System.out.println("ARCHITECT_FRAME_PROFILE vsync=false gpuSynchronized=true output="+directory);
        }
        static void run(DesktopWindow window,Preview[] holder,Path directory)throws Exception {
            await(window,window.ready());Preview preview=holder[0];
            resize(window,1280,900);save(window,preview,directory,"home");
            activate(window,preview.label("desktop_position"));save(window,preview,directory,"position-wide");
            activate(window,preview.label("close"));
            activate(window,preview.label("desktop_creative"));save(window,preview,directory,"instance-wide");
            animation(window,preview,directory);

            preview.page.domain().execute(()->preview.selectLanguage("en_US"));await(window,preview.languageChange);settle(window);save(window,preview,directory,"instance-english");
            preview.page.domain().execute(()->preview.selectLanguage("zh_CN"));await(window,preview.languageChange);settle(window);
            activate(window,preview.label("order_z_negative"));save(window,preview,directory,"instance-direction");
            activate(window,preview.label("restore_start"));save(window,preview,directory,"restore-confirm");
            activate(window,preview.label("restore_confirm"));save(window,preview,directory,"restore-running");
            activate(window,preview.label("restore_stop"));save(window,preview,directory,"restore-stopped");
            activate(window,preview.label("tab_manage"));
            activate(window,preview.label("interaction_remove"));save(window,preview,directory,"remove-confirm");
            activate(window,preview.label("cancel"));
            activate(window,preview.label("tab_position"));
            resize(window,900,650);top(window);save(window,preview,directory,"instance-medium");
            resize(window,520,480);top(window);save(window,preview,directory,"instance-narrow");
            SceneSemanticSnapshot.Entry scrollbar=window.semantics().entries.stream().filter(e->e.enabled
                &&e.values.role==SceneSemantics.Role.SCROLLBAR&&e.values.maximum!=null&&e.values.minimum!=null
                &&e.values.maximum>e.values.minimum&&e.actions.contains(SceneSemantics.Action.SET_VALUE)).findFirst().orElse(null);
            if(scrollbar==null)throw new IllegalStateException("短窗没有可观察的正式滚动条");
            SceneSemanticRequest.Result scrolled=await(window,window.semantic(SceneSemanticRequest.value(scrollbar.id,scrollbar.values.maximum)));
            if(scrolled!=SceneSemanticRequest.Result.APPLIED)throw new IllegalStateException("滚动语义未接受："+scrolled);
            settle(window);save(window,preview,directory,"instance-narrow-scrolled");
            resize(window,426,240);top(window);save(window,preview,directory,"instance-small");
            for(SceneSemanticSnapshot.Entry entry:window.semantics().entries)if(entry.enabled&&entry.values.role==SceneSemantics.Role.SCROLLBAR
                &&entry.values.maximum!=null&&entry.values.maximum>0&&entry.actions.contains(SceneSemantics.Action.SET_VALUE))
                await(window,window.semantic(SceneSemanticRequest.value(entry.id,entry.values.maximum)));
            settle(window);save(window,preview,directory,"instance-small-scrolled");
            activate(window,preview.label("close"));resize(window,1100,760);
            activate(window,preview.label("desktop_survival"));save(window,preview,directory,"instance-survival");
            activate(window,preview.label("close"));
            activate(window,preview.label("desktop_missing"));save(window,preview,directory,"instance-unavailable");
            preview.page.domain().execute(()->preview.selectLanguage("en_US"));await(window,preview.languageChange);settle(window);save(window,preview,directory,"instance-unavailable-english");
            preview.page.domain().execute(()->preview.selectLanguage("zh_CN"));await(window,preview.languageChange);settle(window);activate(window,preview.label("close"));
            activate(window,preview.label("desktop_settings"));save(window,preview,directory,"uilib-settings");
            Files.write(directory.resolve("capture-complete.json"),
                ("{\"actualGpuPixels\":true,\"sharedInstancePanel\":true,\"semanticActions\":true,\"scrollResult\":\""+scrolled+"\"}\n").getBytes(StandardCharsets.UTF_8));
            System.out.println("ARCHITECT_DESKTOP actualGpuPixels=true sharedInstancePanel=true semanticActions=true output="+directory);
        }
        private static void animation(DesktopWindow window,Preview preview,Path directory)throws Exception {
            Path frames=directory.resolve("tab-animation");Files.createDirectories(frames);
            int sequence=0;
            for(String key:new String[]{"tab_manage","tab_position","tab_build"}){
                SceneSemanticSnapshot.Entry entry=window.semantics().entries.stream().filter(e->e.enabled
                    &&preview.label(key).equals(e.values.name)&&e.actions.contains(SceneSemantics.Action.ACTIVATE)).findFirst().orElseThrow(
                        ()->new IllegalStateException("缺少动画取证标签："+key));
                CompletableFuture<SceneSemanticRequest.Result> changed=window.semantic(SceneSemanticRequest.of(entry.id,SceneSemantics.Action.ACTIVATE));
                long start=System.nanoTime(),next=start,end=start+700_000_000L;
                do{window.frame();long now=System.nanoTime();if(now>=next){pixels(window,frames.resolve(String.format(Locale.ROOT,"%03d.png",sequence++)));next=now+45_000_000L;}}
                    while(System.nanoTime()<end);
                if(changed.get()!=SceneSemanticRequest.Result.APPLIED)throw new IllegalStateException("标签动画未命中实际切换");
                settle(window);
            }
        }
        private static void bottom(DesktopWindow window)throws Exception {
            for(SceneSemanticSnapshot.Entry entry:window.semantics().entries)if(entry.enabled&&entry.values.role==SceneSemantics.Role.SCROLLBAR&&entry.values.maximum!=null&&entry.values.maximum>0&&entry.actions.contains(SceneSemantics.Action.SET_VALUE))await(window,window.semantic(SceneSemanticRequest.value(entry.id,entry.values.maximum)));
        }
        private static void top(DesktopWindow window)throws Exception {
            for(SceneSemanticSnapshot.Entry entry:window.semantics().entries)if(entry.enabled&&entry.values.role==SceneSemantics.Role.SCROLLBAR&&entry.values.maximum!=null&&entry.values.maximum>0&&entry.actions.contains(SceneSemantics.Action.SET_VALUE))await(window,window.semantic(SceneSemanticRequest.value(entry.id,0)));
        }
        private static void resize(DesktopWindow window,int width,int height){
            glfwSetWindowSize(glfwGetCurrentContext(),width,height);settle(window);
        }
        private static void settle(DesktopWindow window){
            long until=System.nanoTime()+400_000_000L;
            do{if(window.shouldClose())throw new IllegalStateException("取证窗口提前关闭");window.frame();}while(System.nanoTime()<until);
        }
        private static <T> T await(DesktopWindow window,CompletableFuture<T> future)throws Exception {
            long deadline=System.nanoTime()+30_000_000_000L;
            while(!future.isDone()){
                if(window.shouldClose()||System.nanoTime()>deadline)throw new IllegalStateException("桌面操作未在期限内完成");
                window.frame();
            }
            T result=future.get();settle(window);return result;
        }
        private static SceneSemanticSnapshot.Entry find(DesktopWindow window,String name,SceneSemantics.Action action){
            return window.semantics().entries.stream().filter(entry->entry.enabled&&name.equals(entry.values.name)&&entry.actions.contains(action))
                .findFirst().orElseThrow(()->new IllegalStateException("缺少可用控件："+name+" / "+action));
        }
        private static void activate(DesktopWindow window,String name)throws Exception {
            SceneSemanticSnapshot.Entry entry=window.semantics().entries.stream()
                .filter(e->e.enabled&&name.equals(e.values.name)&&e.actions.contains(SceneSemantics.Action.ACTIVATE))
                .findFirst().orElseThrow(()->new IllegalStateException("缺少可用的真实控件："+name));
            await(window,window.semantic(SceneSemanticRequest.of(entry.id,SceneSemantics.Action.FOCUS)));
            SceneSemanticRequest.Result result=await(window,window.semantic(SceneSemanticRequest.of(entry.id,SceneSemantics.Action.ACTIVATE)));
            if(result!=SceneSemanticRequest.Result.APPLIED)throw new IllegalStateException("控件动作未接受："+name+" / "+result);
        }
        private static void positionRun(DesktopWindow window,Preview[] holder,Path directory)throws Exception {
            await(window,window.ready());Preview preview=holder[0];resize(window,1280,900);
            save(window,preview,directory,"home");activate(window,preview.label("desktop_position"));save(window,preview,directory,"position-wide");
            position(window,preview,directory);
        }
        private static String direction(Preview preview,String relative,String cardinal,String coordinate,long amount){
            return preview.label("position_direction_action",preview.label("position_"+relative),preview.label("position_"+cardinal),coordinate,amount);
        }
        private static void position(DesktopWindow window,Preview preview,Path directory)throws Exception {
            setCoordinate(window,preview,"X","129");setCoordinate(window,preview,"X","128");
            activate(window,preview.label("position_axis_action","X","+",1));anchor(preview,129,64,-256);
            activate(window,preview.label("position_axis_action","X","+",1));anchor(preview,130,64,-256);
            setCoordinate(window,preview,"X","140");setCoordinate(window,preview,"Y","70");setCoordinate(window,preview,"Z","-240");
            activate(window,preview.label("position_apply"));anchor(preview,140,70,-240);
            activate(window,preview.label("position_step_amount",4));
            activate(window,direction(preview,"right","east","X+",4));anchor(preview,144,70,-240);
            activate(window,direction(preview,"front","north","Z−",4));anchor(preview,144,70,-244);
            activate(window,preview.label("position_vertical_action",preview.label("position_up"),4));anchor(preview,144,74,-244);
            activate(window,direction(preview,"back","south","Z+",4));activate(window,direction(preview,"left","west","X−",4));
            activate(window,preview.label("position_vertical_action",preview.label("position_down"),4));anchor(preview,140,70,-240);
            setCoordinate(window,preview,"X","1.5");save(window,preview,directory,"position-invalid");
            activate(window,preview.label("position_discard"));anchor(preview,140,70,-240);
            setCoordinate(window,preview,"X",Long.toString(Long.MAX_VALUE));
            activate(window,preview.label("position_axis_action","X","+",4));anchor(preview,140,70,-240);
            save(window,preview,directory,"position-overflow");activate(window,preview.label("position_discard"));
            setCoordinate(window,preview,"X","128");setCoordinate(window,preview,"Y","64");setCoordinate(window,preview,"Z","-256");
            activate(window,preview.label("position_apply"));anchor(preview,128,64,-256);
            activate(window,preview.label("position_step_amount",1));
            String right=direction(preview,"right","east","X+",1);
            club.heiqi.uilib.ui.scene.layout.LayoutBox bounds=null;
            for(SceneInspectionSnapshot.Entry entry:inspect(window,preview).entries)if(right.equals(entry.name)){bounds=entry.worldBounds;break;}
            if(bounds==null)throw new IllegalStateException("圆盘右键缺少几何");
            cursor(window,bounds.x+bounds.width*.5,bounds.y+bounds.height*.5);settle(window);
            preview.page.domain().execute(()->{
                SceneNode hovered=preview.page.runtime().pointerRouter().hoverTarget().get();
                if(hovered==null||!right.equals(hovered.text()))throw new IllegalStateException("圆盘文字区域未命中右扇区，实际="+(hovered==null?"null":hovered.text()+" / "+hovered.control().getClass().getName()));
            });
            save(window,preview,directory,"position-hover");
            preview.page.domain().execute(()->preview.selectLanguage("en_US"));await(window,preview.languageChange);settle(window);save(window,preview,directory,"position-english");
            preview.page.domain().execute(()->preview.selectLanguage("zh_CN"));await(window,preview.languageChange);settle(window);
            resize(window,900,700);save(window,preview,directory,"position-medium");
            resize(window,520,480);save(window,preview,directory,"position-narrow");
            await(window,window.semantic(SceneSemanticRequest.of(find(window,direction(preview,"right","east","X+",1),SceneSemantics.Action.FOCUS).id,SceneSemantics.Action.FOCUS)));
            save(window,preview,directory,"position-narrow-pad");bottom(window);save(window,preview,directory,"position-narrow-scrolled");
            resize(window,426,240);top(window);save(window,preview,directory,"position-small");bottom(window);save(window,preview,directory,"position-small-scrolled");
            resize(window,1280,900);top(window);
            System.out.println("ARCHITECT_POSITION exact=true editedBackToBaseline=true directions=true vertical=true invalidPreserved=true overflowPreserved=true pointerHover=true");
        }
        private static void setCoordinate(DesktopWindow window,Preview preview,String axis,String value)throws Exception {
            SceneSemanticSnapshot.Entry entry=find(window,preview.label("position_coordinate",axis),SceneSemantics.Action.SET_TEXT);
            CompletableFuture<SceneSemanticRequest.Result> result=window.semantic(SceneSemanticRequest.text(entry.id,value));await(window,result);settle(window);
            if(result.join()!=SceneSemanticRequest.Result.APPLIED)throw new IllegalStateException("坐标输入未生效："+axis);
        }
        private static void anchor(Preview preview,long x,long y,long z){
            club.heiqi.qz_architect.core.instance.InstanceFacts facts=preview.example.session().instances().get(0);
            if(facts.transform.anchor(Axis.X)!=x||facts.transform.anchor(Axis.Y)!=y||facts.transform.anchor(Axis.Z)!=z)
                throw new IllegalStateException("坐标回执不符合操作目标");
        }
        /** 取证可在非前台窗口执行；重放宿主已安装的回调，确保 MOVE 进入同一正式指针通路。 */
        private static void cursor(DesktopWindow window,double x,double y){
            long handle=glfwGetCurrentContext();int[] width={0},height={0};org.lwjgl.glfw.GLFW.glfwGetWindowSize(handle,width,height);
            double clientX=x*width[0]/window.width(),clientY=y*height[0]/window.height();
            org.lwjgl.glfw.GLFW.glfwSetCursorPos(handle,clientX,clientY);
            org.lwjgl.glfw.GLFWCursorPosCallback callback=org.lwjgl.glfw.GLFW.glfwSetCursorPosCallback(handle,null);
            org.lwjgl.glfw.GLFW.glfwSetCursorPosCallback(handle,callback);
            if(callback==null)throw new IllegalStateException("桌面宿主未安装指针回调");callback.invoke(handle,clientX,clientY);
        }
        private static SceneInspectionSnapshot inspect(DesktopWindow window,Preview preview)throws Exception {
            CompletableFuture<SceneInspectionSnapshot> requested=new CompletableFuture<>();
            preview.page.domain().execute(()->preview.page.inspect().whenComplete((snapshot,error)->{
                if(error==null)requested.complete(snapshot);else requested.completeExceptionally(error);
            }));
            return await(window,requested);
        }
        private static void save(DesktopWindow window,Preview preview,Path directory,String name)throws Exception {
            settle(window);pixels(window,directory.resolve(name+".png"));
            SceneInspectionSnapshot inspection=inspect(window,preview);
            StringBuilder out=new StringBuilder("{\"width\":").append(window.width()).append(",\"height\":").append(window.height())
                .append(",\"entries\":[");boolean first=true;
            for(SceneInspectionSnapshot.Entry entry:inspection.entries){
                if(!first)out.append(',');first=false;
                out.append("{\"id\":").append(quote(entry.id.toString())).append(",\"name\":").append(quote(entry.name))
                    .append(",\"control\":").append(quote(entry.controlType)).append(",\"visible\":").append(entry.visible)
                    .append(",\"scrollOffset\":").append(entry.scrollOffset).append(",\"scrollMaximum\":").append(entry.scrollMaximum)
                    .append(",\"box\":").append(box(entry.worldBounds)).append('}');
            }
            out.append("],\"semantics\":[");first=true;
            for(SceneSemanticSnapshot.Entry entry:window.semantics().entries){
                if(!first)out.append(',');first=false;out.append("{\"name\":").append(quote(entry.values.name))
                    .append(",\"role\":").append(quote(String.valueOf(entry.values.role))).append(",\"enabled\":").append(entry.enabled)
                    .append(",\"selected\":").append(entry.values.selected).append(",\"value\":").append(quote(entry.values.value))
                    .append(",\"minimum\":").append(entry.values.minimum).append(",\"maximum\":").append(entry.values.maximum)
                    .append(",\"current\":").append(entry.values.current).append('}');
            }
            Files.write(directory.resolve(name+".json"),out.append("]}\n").toString().replace("},{","},\n{").getBytes(StandardCharsets.UTF_8));
        }
        private static void pixels(DesktopWindow window,Path target)throws Exception {
            int width=window.width(),height=window.height(),previous=glGetInteger(GL_READ_BUFFER);
            ByteBuffer rgba=ByteBuffer.allocateDirect(Math.multiplyExact(Math.multiplyExact(width,height),4));
            try{glFinish();glReadBuffer(GL_FRONT);glReadPixels(0,0,width,height,GL_RGBA,GL_UNSIGNED_BYTE,rgba);}
            finally{glReadBuffer(previous);}
            int error=glGetError();if(error!=GL_NO_ERROR)throw new IllegalStateException("GPU readback error: "+error);
            BufferedImage image=new BufferedImage(width,height,BufferedImage.TYPE_INT_ARGB);boolean varied=false;int first=0;
            for(int y=0;y<height;y++)for(int x=0;x<width;x++){int offset=(y*width+x)*4;
                int pixel=0xff000000|((rgba.get(offset)&255)<<16)|((rgba.get(offset+1)&255)<<8)|(rgba.get(offset+2)&255);
                if(x==0&&y==0)first=pixel;else if(pixel!=first)varied=true;image.setRGB(x,height-y-1,pixel);}
            if(!varied)throw new IllegalStateException("GPU readback 没有取得页面像素差异："+target);
            if(!ImageIO.write(image,"png",target.toFile()))throw new IllegalStateException("PNG encoder unavailable");
        }
        private static String box(club.heiqi.uilib.ui.scene.layout.LayoutBox value){
            return value==null?"null":"["+value.x+","+value.y+","+value.width+","+value.height+"]";
        }
        private static String quote(String value){
            if(value==null)return "null";StringBuilder out=new StringBuilder("\"");
            for(int i=0;i<value.length();i++){char c=value.charAt(i);if(c=='\\'||c=='\"')out.append('\\').append(c);
                else if(c<' ')out.append(String.format(Locale.ROOT,"\\u%04x",(int)c));else out.append(c);}
            return out.append('\"').toString();
        }
    }

}
