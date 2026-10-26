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
        if(args.length>(capture?2:0))throw new IllegalArgumentException("用法：无参数人工预览；--capture [输出目录] 有限取证");
        Path directory=Paths.get(capture&&args.length>1?args[1]:"architect-preview").toAbsolutePath();
        Preview[] preview=new Preview[1];
        Files.createDirectories(directory);
        ClassLoader loader=ArchitectDesktop.class.getClassLoader();
        String languageCode=System.getProperty("architect.language","zh_CN");
        try(LocalizationFlow language=new LocalizationFlow(languageCode,Locale.forLanguageTag(languageCode.replace('_','-')),
                selected->{java.io.InputStream input=loader.getResourceAsStream("assets/qz_architect/lang/"+selected+".lang");
                    if(input==null)throw new java.io.FileNotFoundException("Architect language: "+selected);return input;})){
            try(DesktopWindow window=DesktopWindow.openWithServices(directory.resolve("desktop.yaml"),
                services->preview[0]=new Preview(services,language,directory))){
                if(capture)Evidence.run(window,preview,directory);
                else while(!window.shouldClose())window.frame();
            }
            if(capture)try(DesktopWindow reopened=DesktopWindow.openWithServices(directory.resolve("desktop.yaml"),
                    services->preview[0]=new Preview(services,language,directory))){
                Evidence.await(reopened,reopened.ready());Evidence.resize(reopened,1100,760);
                Evidence.activate(reopened,preview[0].label("desktop_settings"));Evidence.activate(reopened,"交互");
                Evidence.save(reopened,preview[0],directory,"wheel-settings-restarted");
                Evidence.activate(reopened,"返回");Evidence.activate(reopened,preview[0].label("desktop_creative"));
                Evidence.wheel(reopened,preview[0],directory,"wheel-restarted");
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
        private String label(String key){return language.current().format("qz_architect.tools."+key);}
        private void choose(DesktopInstanceExample.Scenario scenario){
            if(example!=null)example.close();example=new DesktopInstanceExample(page,directory,scenario,text);
            panel=new InstancePanel(page,example,example.id,text,this::home);
            instance.set(Collections.singletonList(panel.node()));selected.set(Page.INSTANCE);panel.poll();
        }
        private void home(){
            if(example!=null){example.close();example=null;}panel=null;instance.set(Collections.emptyList());selected.set(Page.HOME);
        }
    }
    /** 有限开发取证只使用正式语义/检查快照；GLFW 调整窗口，GL 只读已呈现像素。 */
    private static final class Evidence {
        static void run(DesktopWindow window,Preview[] holder,Path directory)throws Exception {
            await(window,window.ready());Preview preview=holder[0];
            resize(window,1280,900);save(window,preview,directory,"home");
            activate(window,preview.label("desktop_creative"));save(window,preview,directory,"instance-wide");
            wheel(window,preview,directory,"wheel-default");
            preview.page.domain().execute(()->preview.selectLanguage("en_US"));await(window,preview.languageChange);settle(window);save(window,preview,directory,"instance-english");
            preview.page.domain().execute(()->preview.selectLanguage("zh_CN"));await(window,preview.languageChange);settle(window);
            activate(window,preview.label("order_z_negative"));save(window,preview,directory,"instance-direction");
            activate(window,preview.label("restore_start"));save(window,preview,directory,"restore-confirm");
            activate(window,preview.label("restore_confirm"));save(window,preview,directory,"restore-running");
            activate(window,preview.label("restore_stop"));save(window,preview,directory,"restore-stopped");
            activate(window,preview.label("interaction_remove"));save(window,preview,directory,"remove-confirm");
            activate(window,preview.label("cancel"));
            resize(window,900,650);top(window);save(window,preview,directory,"instance-medium");
            resize(window,520,480);top(window);save(window,preview,directory,"instance-narrow");
            SceneSemanticSnapshot.Entry scrollbar=window.semantics().entries.stream().filter(e->e.enabled
                &&e.values.role==SceneSemantics.Role.SCROLLBAR&&e.values.maximum!=null&&e.values.minimum!=null
                &&e.values.maximum>e.values.minimum&&e.actions.contains(SceneSemantics.Action.SET_VALUE)).findFirst().orElse(null);
            if(scrollbar==null)throw new IllegalStateException("短窗没有可观察的正式滚动条");
            SceneSemanticRequest.Result scrolled=await(window,window.semantic(SceneSemanticRequest.value(scrollbar.id,scrollbar.values.maximum)));
            if(scrolled!=SceneSemanticRequest.Result.APPLIED)throw new IllegalStateException("滚动语义未接受："+scrolled);
            settle(window);save(window,preview,directory,"instance-narrow-scrolled");
            activate(window,preview.label("close"));resize(window,1100,760);
            activate(window,preview.label("desktop_survival"));save(window,preview,directory,"instance-survival");
            activate(window,preview.label("close"));
            activate(window,preview.label("desktop_missing"));save(window,preview,directory,"instance-unavailable");
            preview.page.domain().execute(()->preview.selectLanguage("en_US"));await(window,preview.languageChange);settle(window);save(window,preview,directory,"instance-unavailable-english");
            preview.page.domain().execute(()->preview.selectLanguage("zh_CN"));await(window,preview.languageChange);settle(window);activate(window,preview.label("close"));
            activate(window,preview.label("desktop_settings"));save(window,preview,directory,"uilib-settings");
            activate(window,"交互");save(window,preview,directory,"wheel-settings-default");
            SceneSemanticSnapshot.Entry field=window.semantics().entries.stream().filter(e->e.enabled&&e.actions.contains(SceneSemantics.Action.SET_TEXT)&&"60".equals(e.values.value)).findFirst().orElseThrow(()->new IllegalStateException("缺少默认60的滚轮字段"));
            await(window,window.semantic(SceneSemanticRequest.text(field.id,"0")));save(window,preview,directory,"wheel-settings-invalid");
            await(window,window.semantic(SceneSemanticRequest.text(field.id,"")));save(window,preview,directory,"wheel-settings-empty");
            await(window,window.semantic(SceneSemanticRequest.text(field.id,"120")));
            activate(window,"应用全部更改");activate(window,"保存到文件");save(window,preview,directory,"wheel-settings-saved");
            activate(window,"返回");activate(window,preview.label("desktop_creative"));wheel(window,preview,directory,"wheel-custom");
            activate(window,preview.label("close"));activate(window,preview.label("desktop_settings"));activate(window,"交互");save(window,preview,directory,"wheel-settings-reopened");
            Files.write(directory.resolve("capture-complete.json"),
                ("{\"actualGpuPixels\":true,\"sharedInstancePanel\":true,\"semanticActions\":true,\"scrollResult\":\""+scrolled+"\"}\n").getBytes(StandardCharsets.UTF_8));
            System.out.println("ARCHITECT_DESKTOP actualGpuPixels=true sharedInstancePanel=true semanticActions=true output="+directory);
        }
        private static void top(DesktopWindow window)throws Exception {
            for(SceneSemanticSnapshot.Entry entry:window.semantics().entries)if(entry.enabled&&entry.values.role==SceneSemantics.Role.SCROLLBAR&&entry.values.maximum!=null&&entry.values.maximum>0&&entry.actions.contains(SceneSemantics.Action.SET_VALUE))await(window,window.semantic(SceneSemanticRequest.value(entry.id,0)));
        }
        private static void wheel(DesktopWindow window,Preview preview,Path directory,String name)throws Exception {
            SceneSemanticSnapshot.Entry bar=window.semantics().entries.stream().filter(e->e.enabled&&e.values.role==SceneSemantics.Role.SCROLLBAR&&e.values.maximum!=null&&e.values.maximum>200&&e.actions.contains(SceneSemantics.Action.SET_VALUE)).findFirst().orElseThrow();
            await(window,window.semantic(SceneSemanticRequest.value(bar.id,0)));
            long handle=glfwGetCurrentContext();
            org.lwjgl.glfw.GLFWCursorPosCallback cursor=org.lwjgl.glfw.GLFW.glfwSetCursorPosCallback(handle,null);org.lwjgl.glfw.GLFW.glfwSetCursorPosCallback(handle,cursor);
            org.lwjgl.glfw.GLFWScrollCallback scroll=org.lwjgl.glfw.GLFW.glfwSetScrollCallback(handle,null);org.lwjgl.glfw.GLFW.glfwSetScrollCallback(handle,scroll);
            int[] width={0},height={0};org.lwjgl.glfw.GLFW.glfwGetWindowSize(handle,width,height);
            cursor.invoke(handle,width[0]/2.0,height[0]/2.0);scroll.invoke(handle,0,-1);settle(window);save(window,preview,directory,name);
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
        private static void activate(DesktopWindow window,String name)throws Exception {
            SceneSemanticSnapshot.Entry entry=window.semantics().entries.stream()
                .filter(e->e.enabled&&name.equals(e.values.name)&&e.actions.contains(SceneSemantics.Action.ACTIVATE))
                .findFirst().orElseThrow(()->new IllegalStateException("缺少可用的真实控件："+name));
            await(window,window.semantic(SceneSemanticRequest.of(entry.id,SceneSemantics.Action.FOCUS)));
            SceneSemanticRequest.Result result=await(window,window.semantic(SceneSemanticRequest.of(entry.id,SceneSemantics.Action.ACTIVATE)));
            if(result!=SceneSemanticRequest.Result.APPLIED)throw new IllegalStateException("控件动作未接受："+name+" / "+result);
        }
        private static void save(DesktopWindow window,Preview preview,Path directory,String name)throws Exception {
            settle(window);pixels(window,directory.resolve(name+".png"));
            CompletableFuture<SceneInspectionSnapshot> requested=new CompletableFuture<>();
            preview.page.domain().execute(()->preview.page.inspect().whenComplete((snapshot,error)->{
                if(error==null)requested.complete(snapshot);else requested.completeExceptionally(error);
            }));
            SceneInspectionSnapshot inspection=await(window,requested);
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
            Files.write(directory.resolve(name+".json"),out.append("]}\n").toString().getBytes(StandardCharsets.UTF_8));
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
