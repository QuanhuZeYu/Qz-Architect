package club.heiqi.qz_architect.client.ui;

import java.util.IdentityHashMap;
import java.util.Map;
import java.util.function.Consumer;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.reactive.Observation;
import club.heiqi.uilib.ui.scene.control.SceneButton;
import club.heiqi.uilib.ui.scene.control.SceneTextField;
import club.heiqi.uilib.ui.scene.control.SceneTheme;
import club.heiqi.uilib.ui.scene.edit.SceneEditState;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;

/** 业务面板的布局与配色；节点、输入、滚动及绘制由 UILib 正式 scene 负责。 */
final class PanelStyle {
    enum ActionStyle { STANDARD, PRIMARY, DANGER }
    enum Surface { PANEL, GROUP, OVERLAY }
    static final int CORNER_A=0xFFE6B87D,CORNER_B=0xFF8FC9E5;
    private PanelStyle() {}
    static SceneNode column(){return new SceneNode().size(Size.fill(1),Size.natural()).gap(8);}
    static SceneNode row(int gap){return column().axis(SceneNode.Axis.ROW).gap(gap);}
    static SceneNode row(SceneNode parent){SceneNode node=row(6);parent.add(node);return node;}
    static SceneNode cell(SceneNode parent){return cell(parent,1);}
    static SceneNode cell(SceneNode parent,int weight){SceneNode node=column().size(Size.fill(weight).bounds(1,Integer.MAX_VALUE),Size.natural());parent.add(node);return node;}
    static SceneNode full(SceneNode node){return node.size(node.width(),Size.fill(1));}
    static SceneNode weighted(SceneNode node,int weight,boolean horizontal){return node.size(horizontal?Size.fill(weight):Size.fill(1),horizontal?Size.fill(1):Size.fill(weight));}
    static int em(ScenePageContext page){return Math.max(1,Math.round(page.theme().get().textStyle.logicalEm));}
    static int panelWidth(ScenePageContext page,int percent,int ems){return Math.min(Math.max(1,page.viewportWidth().get()*percent/100-2*Math.max(8,em(page)*12/7)),em(page)*ems);}
    /** 根可用空间是正式宿主事实；居中与侧栏留白由普通 ROW 分配，不回读布局盒。 */
    static SceneNode frame(ScenePageContext page,SceneNode content,boolean centered,int percent,int ems){
        SceneNode root=full(row(0)).bind(NodeBinding.value(()->Math.max(8,em(page)*12/7),SceneNode::padding));
        root.add(column().size(Size.fill(1),Size.fill(1)));
        content.size(Size.fixed(panelWidth(page,percent,ems)),Size.fill(1));
        content.bind(NodeBinding.value(()->panelWidth(page,percent,ems),(node,width)->node.size(Size.fixed(width),Size.fill(1))));
        root.add(content);
        if(centered)root.add(column().size(Size.fill(1),Size.fill(1)));
        return root;
    }
    private static boolean dark(ScenePageContext page){int c=page.theme().get().textStyle.color;return (((c>>>16)&255)*299+((c>>>8)&255)*587+(c&255)*114)/1000>=128;}
    private static int ink(ScenePageContext page,boolean muted){return dark(page)?(muted?0xFF91A6AE:0xFFEDF1EC):(muted?0xFF526B64:0xFF1D2D23);}
    static SceneTheme theme(ScenePageContext page,ActionStyle action,boolean selected){
        SceneTheme source=page.theme().get();boolean dark=dark(page);int accent=dark?0xFFC5DEA0:0xFF405A2A;
        int idle=dark?0xFF1A2B34:0xFFE0EAE3,hover=dark?0xFF33494F:0xFFCDDCD1,pressed=dark?0xFF203139:0xFFC1D2C7,text=ink(page,false);
        if(action==ActionStyle.PRIMARY){idle=0xFFBDD593;hover=0xFFD1E7AC;pressed=0xFFABC383;text=0xFF1D2D23;}
        if(action==ActionStyle.DANGER){idle=dark?0xFF412B29:0xFFF0DED7;hover=dark?0xFF593631:0xFFE7C5B8;pressed=dark?0xFF352322:0xFFDBB3A3;text=dark?0xFFE2B0A0:0xFF793D30;}
        return source.withColors(selected?accent:idle,idle,hover,pressed,accent,idle,source.disabledText,source.tooltip,source.tooltipText).withTextStyle(source.textStyle.withColor(text));
    }
    static void surface(ScenePageContext page,SceneNode node,Surface surface){
        node.bind(NodeBinding.value(()->surface==Surface.PANEL?(dark(page)?0xF5121D25:0xF5E8F0EB):(dark(page)?0xFF1A2B34:0xFFE0EAE3),SceneNode::background));
    }
    static SceneNode card(ScenePageContext page,SceneNode parent){SceneNode node=column().padding(10);surface(page,node,Surface.GROUP);parent.add(node);return node;}
    static SceneNode text(ScenePageContext page,SceneNode parent,String value,boolean muted){
        SceneNode node=column().text(value).bind(NodeBinding.value(()->page.theme().get().textStyle.withColor(ink(page,muted)),SceneNode::style));parent.add(node);return node;
    }
    static void pair(ScenePageContext page,SceneNode parent,String label,String value){SceneNode row=row(parent);text(page,cell(row,42),label,true);text(page,cell(row,56),value,false);}
    static SceneNode button(ScenePageContext page,SceneNode parent,String label,boolean enabled,ActionStyle action,Runnable handler){
        SceneNode node=SceneButton.create(page,()->label,()->theme(page,action,false),handler).enabled(enabled);parent.add(node);return node;
    }
    static SceneNode heading(ScenePageContext page,SceneNode parent,String label){SceneNode node=text(page,parent,label,false);node.bind(NodeBinding.value(()->page.theme().get().textStyle.withEm(em(page)*8/7f).withColor(ink(page,false)),SceneNode::style));return node;}
    static SceneNode badge(ScenePageContext page,SceneNode parent,String label){SceneNode node=text(page,parent,label,false).padding(5);surface(page,node,Surface.GROUP);return node;}
    static void tab(ScenePageContext page,SceneNode parent,String label,boolean selected,boolean enabled,Runnable handler){button(page,parent,label,enabled,selected?ActionStyle.PRIMARY:ActionStyle.STANDARD,handler);}
    static SceneNode selectedCard(ScenePageContext page,SceneNode parent,boolean selected,boolean enabled,Runnable handler){
        // 普通可聚焦容器沿唯一 scene router 激活；正文保留普通流布局。
        SceneNode node=column().enabled(enabled).focusable(true).clickFocus(true).onClick(handler).padding(12);
        node.bind(NodeBinding.value(()->{SceneTheme style=theme(page,ActionStyle.STANDARD,false);return page.runtime().pointerRouter().pressedTarget().get()==node?style.pressed:selected||page.runtime().focusRouter().focused().get()==node||page.runtime().pointerRouter().hoverTarget().get()==node?style.hover:style.panel;},SceneNode::background));parent.add(node);return node;
    }
    static SceneNode cover(ScenePageContext page,SceneNode parent){SceneNode node=card(page,parent).padding(12);text(page,node,"暂无封面",true);return node;}
    static void header(ScenePageContext page,SceneNode panel,String eyebrow,String title,String subtitle,Runnable close){
        SceneNode header=column().padding(20);surface(page,header,Surface.GROUP);panel.add(header);
        SceneNode top=row(header),titles=cell(top);text(page,titles,eyebrow,true);heading(page,titles,title);
        SceneNode closeCell=column().size(Size.fixed(36),Size.natural());top.add(closeCell);button(page,closeCell,"×",true,ActionStyle.STANDARD,close);text(page,header,subtitle,true);
    }
    static SceneNode scroll(ScenePageContext page,SceneNode parent){SceneNode view=full(column()).scrollable(true).clip(true).padding(18);parent.add(view);return view;}
    static SceneNode accent(ScenePageContext page,SceneNode parent,String label,int color){SceneNode node=text(page,parent,label,false);node.bind(NodeBinding.value(()->page.theme().get().textStyle.withColor(color),SceneNode::style));return node;}
    static SceneNode footer(ScenePageContext page,SceneNode panel){SceneNode node=column().padding(10);surface(page,node,Surface.GROUP);panel.add(node);return node;}
    static String shortId(java.util.UUID id){String value=id.toString();return value.substring(0,8)+"…"+value.substring(value.length()-4);}
    /** 草稿与历史归本次业务页面，普通内容换页不通过重新创建字段丢失草稿。 */
    static final class Inputs {
        private static final class Entry {
            final SceneEditState state;
            String current;
            SceneEditState.Snapshot before;
            Observation selection;
            Entry(ScenePageContext page,String value){
                state=new SceneEditState(page.domain(),value);current=value;
                // 插入限额只约束新文字，需保留输入前的选区，不能把整串截断而丢掉后文。
                selection=page.domain().observe(page.scope(),()->{SceneEditState.Snapshot next=state.snapshot().get();if(next.text.equals(current))before=next;},()->selection.refresh());
                selection.refresh();
            }
            void external(String next){if(!current.equals(next)){current=next;state.reset(next);}}
            void accept(SceneEditState.Submission submission,boolean number,int length,Signal<String> value,Consumer<String> changed){
                SceneEditState.Snapshot previous=before;String next=submission.text;int anchor=-1,caret=-1;
                if(!next.equals(current)){
                    int start=Math.min(previous.anchor,previous.caret),end=Math.max(previous.anchor,previous.caret);
                    String prefix=current.substring(0,start),suffix=current.substring(end);
                    if(next.length()>=prefix.length()+suffix.length()&&next.startsWith(prefix)&&next.endsWith(suffix)){
                        String inserted=next.substring(start,next.length()-suffix.length());
                        int available=Math.max(0,length-current.codePointCount(0,current.length())+current.codePointCount(start,end));
                        String filtered=filter(inserted,number,available);
                        if(!inserted.isEmpty()&&filtered.isEmpty()){next=current;anchor=previous.anchor;caret=previous.caret;}
                        else if(!inserted.equals(filtered)){next=prefix+filtered+suffix;anchor=caret=start+filtered.length();state.select(anchor,caret);}
                    }
                }
                // 这是旧受控字段的输入过滤，不是业务拒绝；可见值和动作读取的 Signal 同时确认。
                boolean updated=!current.equals(next);String baseline=current;current=next;if(!state.accept(submission,next)){current=baseline;return;}if(anchor>=0)state.select(anchor,caret);value.set(next);if(updated)changed.accept(next);
            }
            private static String filter(String insertion,boolean number,int available){
                StringBuilder accepted=new StringBuilder();int count=0;
                for(int at=0;at<insertion.length()&&count<available;){
                    int cp=insertion.codePointAt(at);at+=Character.charCount(cp);
                    if(Character.isISOControl(cp)||cp==0x2028||cp==0x2029)continue;
                    if(number&&!(cp>='0'&&cp<='9'||cp=='.'||cp=='+'||cp=='-'||cp=='e'||cp=='E'))continue;
                    accepted.appendCodePoint(cp);count++;
                }
                return accepted.toString();
            }
        }
        private final Map<Signal<String>,Entry> states=new IdentityHashMap<>();
        boolean composing(){for(Entry entry:states.values())if(entry.state.snapshot().get().composing)return true;return false;}
        void requireReady(){if(composing())throw new IllegalStateException("请先完成输入法组字");}
        void input(ScenePageContext page,SceneNode parent,Signal<String> value,boolean number,int length,Consumer<String> changed){
            Entry entry=states.computeIfAbsent(value,key->new Entry(page,key.get()));
            entry.external(value.get());SceneEditState state=entry.state;
            SceneNode field=SceneTextField.create(page,state,()->theme(page,ActionStyle.STANDARD,false),()->false,
                submission->entry.accept(submission,number,length,value,changed),SceneTextField.SubmitPolicy.INPUT).size(Size.fill(1),Size.natural());
            // 此处沿用原受控 Signal：用户输入立即发布，重置锚点等外部命令更新字段基线。
            field.bind(NodeBinding.value(value,(node,next)->entry.external(next)));parent.add(field);
        }
    }
}
