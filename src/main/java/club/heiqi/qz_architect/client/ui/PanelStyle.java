package club.heiqi.qz_architect.client.ui;

import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Computed;
import club.heiqi.uilib.ui.reactive.Effect;
import java.util.function.Supplier;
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
    // ROW 的宽度仅用 grow 权重；叠加 percentWidth 会在 UILib 对已分配宽度再缩放一次。
    static SceneNode cell(SceneNode parent){SceneNode n=column().setFlexGrow(1).setMinWidth(1);parent.appendChild(n);return n;}
    static void surface(SceneRuntime rt,SceneNode n,SceneTheme.Role role){
        SceneSurfaceBinder.bind(rt,n,recipe(rt,role,false,false),()->true,rt.interactionState(n));
    }
    private static ReadableSignal<SceneSurfaceStyle> recipe(SceneRuntime rt,SceneTheme.Role role,boolean selected,boolean tab){
        ReadableSignal<Integer> foreground=SceneThemes.foreground(rt);
        // 原型配色覆盖业务表面；配方依然追踪主题与滤镜。浅色主题使用对应的浅底深字，避免只染背景造成低对比。
        return SceneThemes.derivedSurface(rt,role,style->{
            boolean dark=brightness(foreground.get())>=128;
            boolean primary=role==SceneTheme.Role.BUTTON_PRIMARY,danger=role==SceneTheme.Role.BUTTON_DANGER;
            int accent=dark?0xFFC5DEA0:0xFF405A2A,edge=selected?accent:dark?0x3064777A:0x4064777A;
            int idle=role==SceneTheme.Role.PANEL?(dark?0xF5121D25:0xF5E8F0EB):dark?0xFF1A2B34:0xFFE0EAE3;
            int hover=dark?0xFF33494F:0xFFCDDCD1,pressed=dark?0xFF203139:0xFFC1D2C7;
            int text=dark?0xFFEDF1EC:0xFF1D2D23;
            if(role==SceneTheme.Role.INPUT){idle=dark?0xFF0C171E:0xFFF4F7F3;hover=dark?0xFF13232B:0xFFEBF1EC;pressed=idle;}
            if(primary){idle=0xFFBDD593;hover=0xFFD1E7AC;pressed=0xFFABC383;text=0xFF1D2D23;edge=idle;}
            if(danger){idle=dark?0xFF412B29:0xFFF0DED7;hover=dark?0xFF593631:0xFFE7C5B8;pressed=dark?0xFF352322:0xFFDBB3A3;text=dark?0xFFE2B0A0:0xFF793D30;edge=0x66D89379;}
            if(tab){idle=0;hover=dark?0x1833494F:0x18CDDCD1;pressed=hover;edge=0;text=selected?accent:dark?0xFF8FA4AE:0xFF526B64;}
            if(style.getBackdrop()==null&&!tab)idle|=0xFF000000;
            return style.toBuilder().cornerRadius(tab?0:role==SceneTheme.Role.PANEL?14:role==SceneTheme.Role.INPUT?5:8).borderWidth(tab?0:1)
                .idle(state(style.getIdle(),idle,edge)).hovered(state(style.getHovered(),hover,selected?accent:0x6664777A))
                .pressed(state(style.getPressed(),pressed,edge)).disabled(state(style.getDisabled(),idle,edge))
                .focusEdge(accent).foreground(text).reliefDisabled(true).build();
        });
    }
    private static SceneSurfaceStyle.StateStyle state(SceneSurfaceStyle.StateStyle source,int tint,int edge){return new SceneSurfaceStyle.StateStyle(tint,edge,source.getElevation(),source.getLensFactor());}
    private static int brightness(int color){return (((color>>>16)&255)*299+((color>>>8)&255)*587+(color&255)*114)/1000;}
    private static ReadableSignal<Integer> ink(SceneRuntime rt,boolean muted){ReadableSignal<Integer> foreground=SceneThemes.foreground(rt);return initialized(()->brightness(foreground.get())>=128?(muted?0xFF91A6AE:0xFFEDF1EC):(muted?0xFF526B64:0xFF1D2D23));}
    static SceneNode card(SceneRuntime rt,SceneNode parent){SceneNode n=column().setPadding(10);surface(rt,n,SceneTheme.Role.GROUP);parent.appendChild(n);return n;}
    static SceneNode text(SceneRuntime rt,SceneNode parent,String value,boolean muted){
        SceneNode n=new SceneNode().setText(value).setFillParentWidth(true).setHitTestable(false);
        rt.bind(ink(rt,muted),n::setTextColor);parent.appendChild(n);wrap(rt,parent,n);return n;
    }
    static void pair(SceneRuntime rt,SceneNode parent,String label,String value){SceneNode n=row(parent);text(rt,cell(n).setFlexGrow(42),label,true);text(rt,cell(n).setFlexGrow(56),value,false);}
    static void button(SceneRuntime rt,SceneNode parent,String label,boolean enabled,SceneButtonVariant variant,Runnable action){
        SceneTheme.Role role=variant==SceneButtonVariant.PRIMARY?SceneTheme.Role.BUTTON_PRIMARY:variant==SceneButtonVariant.DANGER?SceneTheme.Role.BUTTON_DANGER:SceneTheme.Role.BUTTON_STANDARD;
        SceneNode n=rt.mount(parent,SceneButton.create(rt,new SceneButton.Props(Signal.create(label),Signal.create(enabled),action,variant,recipe(rt,role,false,false)))).getRoot();wrapButton(rt,n);
    }
    private static <T> Computed<T> initialized(Supplier<T> derivation){
        // 控件挂载会同步消费主题：Computed 的无初值工厂在首次 flush 前为 null。
        // 非追踪求真实初值，避免把依赖登记到正在重建面板的外层 effect；后续仍由派生订阅失效。
        final java.util.List<T> initial=new java.util.ArrayList<>(1);Effect.untrack(()->initial.add(derivation.get()));
        return Computed.create(initial.get(0),derivation);
    }
    static void inputTheme(SceneRuntime rt,Runnable build){
        ReadableSignal<SceneTheme> inherited=SceneThemes.resolve(rt);ReadableSignal<SceneSurfaceStyle> input=recipe(rt,SceneTheme.Role.INPUT,false,false);ReadableSignal<Integer> foreground=ink(rt,false);
        // 输入控件没有独立配方参数；用正式局部主题作用域，控件自身仍是唯一外观写入者。
        SceneThemes.withTheme(initialized(()->inherited.get().toBuilder().surface(SceneTheme.Role.INPUT,input.get()).foreground(foreground.get()).borderFocus(brightness(foreground.get())>=128?0xFFC5DEA0:0xFF405A2A).build()),build);
    }
    static SceneNode heading(SceneRuntime rt,SceneNode parent,String label){SceneNode n=text(rt,parent,label,false);rt.bind(rt.layoutDoneSignal(),ignored->n.setFontSize(FontSizeLimits.clampFontSize(parent.declaredFontSize()*8/7)));return n;}
    static SceneNode badge(SceneRuntime rt,SceneNode parent,String label){SceneNode n=text(rt,parent,label,false).setPadding(5);surface(rt,n,SceneTheme.Role.INDICATOR);return n;}
    static void tab(SceneRuntime rt,SceneNode parent,String label,boolean selected,boolean enabled,Runnable action){
        SceneNode container=column().setGap(0);parent.appendChild(container);
        SceneNode button=rt.mount(container,SceneButton.create(rt,new SceneButton.Props(Signal.create(label),Signal.create(enabled),action,SceneButtonVariant.STANDARD,recipe(rt,SceneTheme.Role.BUTTON_STANDARD,selected,true)))).getRoot();wrapButton(rt,button);
        SceneNode line=new SceneNode().setFillParentWidth(true).setPreferredHeight(2).setHitTestable(false);container.appendChild(line);
        ReadableSignal<Integer> foreground=SceneThemes.foreground(rt);rt.bind(initialized(()->selected?(brightness(foreground.get())>=128?0xFFC5DEA0:0xFF405A2A):0),line::setBackgroundColor);
    }
    static SceneNode selectedCard(SceneRuntime rt,SceneNode parent,boolean selected,boolean enabled,Runnable action){
        SceneNode n=rt.mount(parent,SceneButton.create(rt,new SceneButton.Props(Signal.create(""),Signal.create(enabled),action,SceneButtonVariant.STANDARD,recipe(rt,SceneTheme.Role.BUTTON_STANDARD,selected,false)))).getRoot();
        // 复用正式按钮焦点/键盘/点击；空标签不占卡片的正文高度，不拆掉控件拥有的节点。
        for(SceneNode child:n.__getChildren())child.setCollapsed(true);
        return n.setFlexDirection(FlexDirection.COLUMN).setFillParentWidth(true).setGap(8).setPadding(12);
    }
    static int availableWidth(SceneNode n){LayoutBox box=(LayoutBox)n.getCachedLayout();return box==null?0:Math.max(0,box.getWidth()-n.getPaddingLeft()-n.getPaddingRight());}
    static void sidePane(SceneRuntime rt,SceneNode n){rt.bind(rt.layoutDoneSignal(),ignored->n.setMaxWidth(Math.max(1,n.getFontSize()*205/7)));}
    static SceneNode cover(SceneRuntime rt,SceneNode parent){SceneNode n=card(rt,parent).setPadding(12);text(rt,n,"暂无封面",true);rt.bind(rt.layoutDoneSignal(),ignored->{int width=availableWidth(n);if(width>0)n.setPreferredHeight(Math.max(n.getFontSize()*3,width*13/20));});return n;}
    static void header(SceneRuntime rt,SceneNode panel,String eyebrow,String title,String subtitle,Runnable close){
        SceneNode h=column().setPadding(20);surface(rt,h,SceneTheme.Role.GROUP);panel.appendChild(h);fixedChromeHeight(rt,h);
        SceneNode top=row(h);SceneNode titles=cell(top);SceneNode small=text(rt,titles,eyebrow,true),large=text(rt,titles,title,false);
        rt.bind(rt.layoutDoneSignal(),ignored->{int base=h.declaredFontSize();small.setFontSize(FontSizeLimits.clampFontSize(base*3/4));large.setFontSize(FontSizeLimits.clampFontSize(base*23/14));});
        SceneNode closeCell=column().setFillParentWidth(false).setPreferredWidth(36);top.appendChild(closeCell);button(rt,closeCell,"×",true,SceneButtonVariant.STANDARD,close);
        text(rt,h,subtitle,true);
    }
    static SceneNode scroll(SceneRuntime rt,SceneNode parent){
        SceneNode row=SceneNode.row(4).setFillParentWidth(true).setFlexGrow(1);parent.appendChild(row);
        SceneNode view=column().setFlexGrow(1).setMinWidth(1).setFillParentHeight(true).setScrollable(true).setClipChildren(true).setPadding(18);
        row.appendChild(view);row.appendChild(SceneScrollbar.createDefault(rt,view,SceneScrolls.attach(rt,view)).column());return view;
    }
    static SceneNode accent(SceneRuntime rt,SceneNode parent,String label,int color){
        SceneNode n=new SceneNode().setText(label).setTextColor(color).setHitTestable(false).setFillParentWidth(true);parent.appendChild(n);wrap(rt,parent,n);return n;
    }
    private static void wrapButton(SceneRuntime rt,SceneNode root){
        // 正式按钮的文字由标签叶节点持有；根节点的 TextProps 不会被子节点继承。
        for(SceneNode label:root.__getChildren())wrap(rt,root,label);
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
