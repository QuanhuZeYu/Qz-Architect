package club.heiqi.qz_architect.client.ui;

import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.font.layout.FontSizeLimits;
import club.heiqi.uilib.ui.scene.layout.LayoutBox;
import club.heiqi.uilib.ui.scene.control.SceneButton;
import club.heiqi.uilib.ui.scene.control.SceneButtonVariant;
import club.heiqi.uilib.ui.scene.control.SceneScrollbar;
import club.heiqi.uilib.ui.scene.layout.CrossAxisAlign;
import club.heiqi.uilib.ui.scene.layout.FlexDirection;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.SceneRuntime;
import club.heiqi.uilib.ui.scene.runtime.SceneScrolls;
import club.heiqi.uilib.ui.scene.theme.SceneSurfaceBinder;
import club.heiqi.uilib.ui.scene.theme.SceneSurfaceStyle;
import club.heiqi.uilib.ui.scene.theme.SceneTheme;
import club.heiqi.uilib.ui.scene.theme.SceneThemes;

/** 四份已认可样板共用的布局与主题配方；不管理业务、屏幕或请求。 */
final class PanelStyle {
    static final int CORNER_A=0xFFE6B87D,CORNER_B=0xFF8FC9E5;
    private PanelStyle() {}
    static SceneNode column(){return SceneNode.column().setFillParentWidth(true).setGap(8);}
    static SceneNode row(SceneNode parent){SceneNode n=SceneNode.row(6).setFillParentWidth(true).setCrossAxisAlign(CrossAxisAlign.CENTER);parent.appendChild(n);return n;}
    static SceneNode cell(SceneNode parent){SceneNode n=column().setFlexGrow(1).setMinWidth(1);parent.appendChild(n);return n;}
    static void surface(SceneRuntime rt,SceneNode n,SceneTheme.Role role){
        // 模板的深蓝染色仅派生此表面，保持用户主题、背景滤镜及交互状态的失效通道。
        SceneSurfaceBinder.bind(rt,n,SceneThemes.derivedSurface(rt,role,style->style.toBuilder()
            .idle(shade(style.getIdle())).hovered(shade(style.getHovered())).pressed(shade(style.getPressed())).disabled(shade(style.getDisabled())).build()),()->true,rt.interactionState(n));
    }
    private static SceneSurfaceStyle.StateStyle shade(SceneSurfaceStyle.StateStyle state){
        int c=state.getTint();int r=(((c>>>16)&255)*3+19)/4,g=(((c>>>8)&255)*3+33)/4,b=((c&255)*3+42)/4;
        return new SceneSurfaceStyle.StateStyle((c&0xFF000000)|(r<<16)|(g<<8)|b,state.getEdge(),state.getElevation(),state.getLensFactor());
    }
    static SceneNode card(SceneRuntime rt,SceneNode parent){SceneNode n=column().setPadding(10);surface(rt,n,SceneTheme.Role.GROUP);parent.appendChild(n);return n;}
    static SceneNode text(SceneRuntime rt,SceneNode parent,String value,boolean muted){
        SceneNode n=new SceneNode().setText(value).setFillParentWidth(true).setHitTestable(false);
        rt.bind(muted?SceneThemes.mutedForeground(rt):SceneThemes.foreground(rt),n::setTextColor);parent.appendChild(n);wrap(rt,parent,n);return n;
    }
    static void pair(SceneRuntime rt,SceneNode parent,String label,String value){SceneNode n=row(parent);text(rt,cell(n).setPercentWidth(42),label,true);text(rt,cell(n).setPercentWidth(56),value,false);}
    static void button(SceneRuntime rt,SceneNode parent,String label,boolean enabled,SceneButtonVariant variant,Runnable action){
        SceneNode n=rt.mount(parent,SceneButton.create(rt,new SceneButton.Props(Signal.create(label),Signal.create(enabled),action,variant))).getRoot();wrap(rt,parent,n);
    }
    static void header(SceneRuntime rt,SceneNode panel,String eyebrow,String title,String subtitle,Runnable close){
        SceneNode h=column().setPadding(12);surface(rt,h,SceneTheme.Role.GROUP);panel.appendChild(h);fixedChromeHeight(rt,h);
        SceneNode top=row(h);SceneNode titles=cell(top);SceneNode small=text(rt,titles,eyebrow,true),large=text(rt,titles,title,false);
        rt.bind(rt.layoutDoneSignal(),ignored->{int base=h.declaredFontSize();small.setFontSize(FontSizeLimits.clampFontSize(base*3/4));large.setFontSize(FontSizeLimits.clampFontSize(base*5/4));});
        SceneNode closeCell=column().setFillParentWidth(false).setPreferredWidth(36);top.appendChild(closeCell);button(rt,closeCell,"×",true,SceneButtonVariant.STANDARD,close);
        text(rt,h,subtitle,true);
    }
    static SceneNode scroll(SceneRuntime rt,SceneNode parent){
        SceneNode row=SceneNode.row(4).setFillParentWidth(true).setFlexGrow(1);parent.appendChild(row);
        SceneNode view=column().setFlexGrow(1).setMinWidth(1).setFillParentHeight(true).setScrollable(true).setClipChildren(true).setPadding(10);
        row.appendChild(view);row.appendChild(SceneScrollbar.createDefault(rt,view,SceneScrolls.attach(rt,view)).column());return view;
    }
    static SceneNode accent(SceneRuntime rt,SceneNode parent,String label,int color){
        SceneNode n=new SceneNode().setText(label).setTextColor(color).setHitTestable(false).setFillParentWidth(true);parent.appendChild(n);wrap(rt,parent,n);return n;
    }
    private static void wrap(SceneRuntime rt,SceneNode parent,SceneNode label){
        // 官方文本区采用相同的布局纪元桥接；只改派生换行宽，不重建输入或业务回调。
        label.setMaxTextWidth(1);
        rt.bind(rt.layoutDoneSignal(),ignored->{LayoutBox box=(LayoutBox)parent.getCachedLayout();if(box!=null)label.setMaxTextWidth(Math.max(1,box.getWidth()-parent.getPaddingLeft()-parent.getPaddingRight()-label.getPaddingLeft()-label.getPaddingRight()));});
    }
    static SceneNode footer(SceneRuntime rt,SceneNode panel){SceneNode n=column().setPadding(10);surface(rt,n,SceneTheme.Role.GROUP);panel.appendChild(n);fixedChromeHeight(rt,n);return n;}
    static void fixedChromeHeight(SceneRuntime rt,SceneNode chrome){
        // 固定兄弟必须提供先验高，否则 COLUMN grow 分配整体回退，正文无法形成滚动视口。
        // 只聚合自然叶盒；容器缓存含旧 preferred/fill 高度，不能拿来反馈而锁住缩小。
        chrome.setPreferredHeight(1);
        rt.bind(rt.layoutDoneSignal(),ignored->{int height=naturalChromeHeight(chrome);if(height>=0)chrome.setPreferredHeight(Math.max(1,height));});
    }
    private static int naturalChromeHeight(SceneNode node){
        if(node.__getChildren().isEmpty()||node.isCollapsed()){LayoutBox box=(LayoutBox)node.getCachedLayout();return box==null?-1:box.getHeight();}
        boolean row=node.getFlexDirection()==FlexDirection.ROW;int total=0,count=0;
        for(SceneNode child:node.__getChildren()){
            int height=naturalChromeHeight(child);if(height<0)return -1;
            int occupied=height+child.getMarginTop()+child.getMarginBottom();total=row?Math.max(total,occupied):total+occupied;count++;
        }
        return total+node.getPaddingTop()+node.getPaddingBottom()+(row||count<2?0:node.getGap()*(count-1));
    }
    static String shortId(java.util.UUID id){String s=id.toString();return s.substring(0,8)+"…"+s.substring(s.length()-4);}
}
