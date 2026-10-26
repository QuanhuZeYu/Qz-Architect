package club.heiqi.qz_architect.client.ui;

import net.minecraft.client.resources.I18n;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;

/** 资源版本只使文字绑定失效，不替换页面或输入节点。 */
public final class ToolText {
    private static ReadableSignal<Integer> resourcesRevision;
    private ToolText() {}
    public static void install(ReadableSignal<Integer> revision){resourcesRevision=java.util.Objects.requireNonNull(revision);}
    public static String text(String key,Object... arguments){return I18n.format("qz_architect.tools."+key,arguments);}
    // 普通工具事件在状态域外；只有页面绑定通过此入口跟踪资源失效。
    static void track(){if(resourcesRevision!=null)resourcesRevision.get();}
    static String trackedText(String key,Object... arguments){track();return text(key,arguments);}
    static SceneNode label(ScenePageContext page,SceneNode parent,String key,boolean muted,Object... arguments){
        return PanelStyle.text(page,parent,"",muted).bind(NodeBinding.value(()->trackedText(key,arguments),SceneNode::text));
    }
    static SceneNode heading(ScenePageContext page,SceneNode parent,String key){
        return PanelStyle.heading(page,parent,"").bind(NodeBinding.value(()->trackedText(key),SceneNode::text));
    }
    static void header(ScenePageContext page,SceneNode panel,String title,String subtitle,Runnable close){
        SceneNode header=PanelStyle.column().padding(20);PanelStyle.surface(page,header,PanelStyle.Surface.GROUP);panel.add(header);
        SceneNode top=PanelStyle.row(header),titles=PanelStyle.cell(top);PanelStyle.text(page,titles,"QZ ARCHITECT",true);heading(page,titles,title);
        SceneNode closeCell=PanelStyle.column().size(Size.fixed(36),Size.natural());top.add(closeCell);
        PanelStyle.button(page,closeCell,"×",true,PanelStyle.ActionStyle.STANDARD,close);label(page,header,subtitle,true);
    }
}
