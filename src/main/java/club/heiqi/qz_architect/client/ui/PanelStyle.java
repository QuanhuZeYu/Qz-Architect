package club.heiqi.qz_architect.client.ui;

import java.util.UUID;
import java.util.function.Consumer;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.control.SceneAppearance;
import club.heiqi.uilib.ui.scene.control.SceneLabel;
import club.heiqi.uilib.ui.scene.control.SceneScrollArea;
import club.heiqi.uilib.ui.scene.control.SceneTextField;
import club.heiqi.uilib.ui.scene.edit.SceneEditState;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.motion.EntranceOptions;
import club.heiqi.uilib.ui.scene.motion.SceneMotion;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;

/** 每页唯一外观入口；布局归普通 scene，视觉和交互反馈归正式现代控件。 */
final class PanelStyle {
    enum ActionStyle { STANDARD, PRIMARY, DANGER }
    private final ScenePageContext page;
    private final SceneAppearance appearance;

    PanelStyle(ScenePageContext page){this.page=page;appearance=new SceneAppearance(page,page.theme());}
    static SceneNode column(){return new SceneNode().size(Size.fill(1),Size.natural()).gap(SceneAppearance.GAP);}
    // 不安装固定方向的 Flow control，允许窄窗在原节点上动态换轴。
    static SceneNode row(int gap){return column().axis(SceneNode.Axis.ROW).gap(gap);}
    static SceneNode row(SceneNode parent){SceneNode node=row(6);parent.add(node);return node;}
    static SceneNode cell(SceneNode parent){return cell(parent,1);}
    static SceneNode cell(SceneNode parent,int weight){SceneNode node=column().size(Size.fill(weight).bounds(1,Integer.MAX_VALUE),Size.natural());parent.add(node);return node;}
    static SceneNode full(SceneNode node){return node.size(node.width(),Size.fill(1));}
    static int em(ScenePageContext page){return Math.max(1,Math.round(page.theme().get().textStyle.logicalEm));}
    static int panelWidth(ScenePageContext page,int percent,int ems){return Math.min(Math.max(1,page.viewportWidth().get()*percent/100-2*Math.max(8,em(page)*12/7)),em(page)*ems);}
    /** 根可用空间是正式宿主事实；居中与侧栏留白由普通 ROW 分配。 */
    static SceneNode frame(ScenePageContext page,SceneNode content,boolean centered,int percent,int ems){
        SceneNode root=full(row(0)).bind(NodeBinding.value(()->Math.max(8,em(page)*12/7),SceneNode::padding));
        root.add(column().size(Size.fill(1),Size.fill(1)));
        // 短窗口保留一页可用高度，由正式外层滚动区承接溢出，不能只把正文压成零。
        content.bind(NodeBinding.value(()->Math.max(em(page)*30,page.viewportHeight().get()-2*Math.max(8,em(page)*12/7)),
            (node,height)->node.size(Size.fill(1),Size.fixed(height))));
        SceneNode viewport=SceneScrollArea.create(page,content).node();
        viewport.bind(NodeBinding.value(()->panelWidth(page,percent,ems),(node,width)->node.size(Size.fixed(width),Size.fill(1))));
        viewport.bind(SceneMotion.enter(()->new EntranceOptions(page.theme().get().spatialMotion,page.theme().get().feedbackMotion,0,em(page))));
        root.add(viewport);
        if(centered)root.add(column().size(Size.fill(1),Size.fill(1)));
        return root;
    }
    static String shortId(UUID id){String value=id.toString();return value.substring(0,8)+"…"+value.substring(value.length()-4);}
    void surface(SceneNode node){node.bind(NodeBinding.value(()->appearance.colors.get().canvas,SceneNode::background));}
    private SceneNode attach(SceneNode parent,SceneNode node){parent.add(node);return node;}
    private SceneNode nonempty(SceneNode node,ReadableSignal<String> text){return node.bind(NodeBinding.value(()->!text.get().isEmpty(),SceneNode::visible));}
    SceneNode text(SceneNode parent,ReadableSignal<String> text,boolean muted){return attach(parent,nonempty(appearance.label(text,1,muted),text));}
    SceneNode text(SceneNode parent,String text,boolean muted){return text(parent,()->text,muted);}
    SceneNode ellipsis(SceneNode parent,ReadableSignal<String> text,boolean muted){return attach(parent,nonempty(appearance.ellipsis(text,1,muted),text));}
    SceneNode label(SceneNode parent,String key,boolean muted,Object... args){return text(parent,()->ToolText.trackedText(key,args),muted);}
    SceneNode heading(SceneNode parent,String key){return attach(parent,appearance.label(()->ToolText.trackedText(key),1.15f,false));}
    SceneNode card(SceneNode parent){SceneNode content=column();attach(parent,appearance.card(content));return content;}
    SceneNode button(SceneNode parent,ReadableSignal<String> text,ActionStyle style,Runnable action){
        SceneNode node;
        if(style==ActionStyle.DANGER){
            SceneNode content=SceneLabel.create(page,text,()->appearance.colors.get().theme(1,appearance.colors.get().error,0));
            node=appearance.action(text,content,action,SceneAppearance.Role.OUTLINE,()->false);
        }else node=appearance.action(text,null,action,style==ActionStyle.PRIMARY?SceneAppearance.Role.PRIMARY:SceneAppearance.Role.OUTLINE);
        return attach(parent,node);
    }
    SceneNode entry(SceneNode parent,ReadableSignal<String> name,SceneNode content,ReadableSignal<Boolean> selected,Runnable action){return attach(parent,appearance.action(name,content,action,SceneAppearance.Role.ENTRY,selected));}
    void header(SceneNode panel,String titleKey,String hintKey,Runnable close){
        SceneNode header=column().padding(10).gap(6);panel.add(header);
        SceneNode top=row(header);heading(cell(top),titleKey);
        SceneNode closeCell=column().size(Size.natural(),Size.natural());top.add(closeCell);button(closeCell,()->"×",ActionStyle.STANDARD,close);
        ellipsis(header,()->ToolText.trackedText(hintKey),true);
        panel.add(appearance.line());
    }
    SceneNode scroll(SceneNode parent){SceneNode content=column().padding(10);attach(parent,SceneScrollArea.create(page,content).node());return content;}
    SceneNode footer(SceneNode parent){SceneNode footer=column().padding(10).gap(6);footer.add(appearance.line());return attach(parent,footer);}
    SceneNode field(SceneEditState state,ReadableSignal<Boolean> readonly,Consumer<SceneEditState.Submission> submit){
        SceneNode editor=SceneTextField.create(page,state,()->appearance.colors.get().editorTheme(),readonly,submit,SceneTextField.SubmitPolicy.INPUT).size(Size.fill(1),Size.natural());
        return appearance.field(editor);
    }
}
