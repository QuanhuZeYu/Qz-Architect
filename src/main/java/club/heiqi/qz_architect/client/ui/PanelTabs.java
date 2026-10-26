package club.heiqi.qz_architect.client.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import club.heiqi.uilib.ui.reactive.Owner;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.control.SceneAppearance;
import club.heiqi.uilib.ui.scene.control.SceneButton;
import club.heiqi.uilib.ui.scene.control.SceneTheme;
import club.heiqi.uilib.ui.scene.control.SceneTextPolicy;
import club.heiqi.uilib.ui.scene.control.SceneControl;
import club.heiqi.uilib.ui.scene.control.SceneScrollArea;
import club.heiqi.uilib.ui.scene.control.SceneTabs;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.input.SceneEditContinuation;
import club.heiqi.uilib.ui.scene.input.SceneEditEvent;
import club.heiqi.uilib.ui.scene.input.SceneFocusTraversal;
import club.heiqi.uilib.ui.scene.layout.ChildPlacements;
import club.heiqi.uilib.ui.scene.layout.Constraints;
import club.heiqi.uilib.ui.scene.layout.LayoutBox;
import club.heiqi.uilib.ui.scene.layout.MeasuredSize;
import club.heiqi.uilib.ui.scene.layout.SceneChildMeasurer;
import club.heiqi.uilib.ui.scene.layout.SceneFlowLayout;
import club.heiqi.uilib.ui.scene.layout.SceneGeometryView;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.motion.EntranceOptions;
import club.heiqi.uilib.ui.scene.motion.SceneMotion;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.paint.PaintPlanBuilder;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;
import club.heiqi.uilib.ui.scene.runtime.SceneFocusRouter;
import club.heiqi.uilib.ui.scene.semantics.SceneSemantics;
import club.heiqi.uilib.ui.scene.text.SceneTextMeasurer;

/** 工作面分段导航：标准按钮负责输入与反馈，选中表面跟随同一批流布局，由 UILib 驱动位置动画。 */
final class PanelTabs<K> {
    static <K> SceneNode create(ScenePageContext page,List<SceneTabs.Tab<K>> declarations,
            ReadableSignal<K> selected,Consumer<K> change){
        return new PanelTabs<>(page,declarations,selected,change).root;
    }
    private final ScenePageContext page;
    private final List<SceneTabs.Tab<K>> tabs;
    private final ReadableSignal<K> selected;
    private final Consumer<K> change;
    private final Map<K,SceneNode> buttons=new HashMap<>();
    private final SceneNode indicator,root;

    private PanelTabs(ScenePageContext page,List<SceneTabs.Tab<K>> declarations,ReadableSignal<K> selected,Consumer<K> change){
        this.page=page;this.selected=selected;this.change=change;
        tabs=Collections.unmodifiableList(new ArrayList<>(declarations));
        java.util.Set<K> keys=new HashSet<>();
        for(SceneTabs.Tab<K> tab:tabs)if(!keys.add(tab.key))throw new IllegalArgumentException("导航键重复: "+tab.key);
        Owner owner=page.scope().child();SceneAppearance appearance=new SceneAppearance(page,page.theme());
        indicator=appearance.card(new SceneNode(),()->appearance.colors.get().background).padding(0)
            .size(Size.fill(1),Size.fill(1));
        SceneNode labels=PanelStyle.row(2).size(Size.natural(),Size.natural()).padding(3).control(new Segments());
        labels.add(indicator);
        labels.bind(SceneMotion.layoutPositions(()->page.theme().get().spatialMotion));
        for(SceneTabs.Tab<K> tab:tabs){
            // 选中表面由共享滑块负责，透明标准按钮只提供文字、悬停过渡与可见焦点边线。
            ReadableSignal<SceneTheme> theme=()->{
                SceneAppearance.Palette colors=appearance.colors.get();
                SceneTheme base=colors.theme(1,Objects.equals(selected.get(),tab.key)?colors.text:colors.muted,10);
                return base.withColors(0,0,0x0c9494a3,0x209494a3,colors.muted,0,colors.muted,colors.primary,colors.onPrimary);
            };
            SceneNode button=SceneButton.create(page,tab.title,theme,()->select(tab.key),SceneTextPolicy.ELLIPSIS_SINGLE_LINE);
            button.size(Size.natural(),Size.natural()).bind(NodeBinding.value(tab.enabled,SceneNode::enabled));
            button.bind(NodeBinding.semantics(()->SceneSemantics.builder(SceneSemantics.Role.TAB).name(tab.title.get())
                .selected(Objects.equals(selected.get(),tab.key)).position(tabs.indexOf(tab)+1,tabs.size())
                .actions(SceneSemantics.Action.FOCUS,SceneSemantics.Action.ACTIVATE,SceneSemantics.Action.SELECT).build()));
            buttons.put(tab.key,button);labels.add(button);
        }
        SceneNode track=appearance.card(labels,()->appearance.colors.get().hover).padding(0).size(Size.natural(),Size.natural());
        SceneNode scroll=SceneScrollArea.create(page,track,()->new SceneScrollArea.Options().axes(SceneScrollArea.Axes.HORIZONTAL)).node()
            .size(Size.fill(1),Size.natural());
        // 横向溢出条也在同一个逻辑停靠边界内，Tab 不在页签和正文之间多停一次。
        SceneNode header=PanelStyle.column().gap(0).size(Size.fill(1),Size.natural()).control(new Navigation()).add(scroll);
        header.bind(NodeBinding.semantics(()->SceneSemantics.builder(SceneSemantics.Role.TAB_LIST).count(tabs.size()).actions().build()));
        ReadableSignal<List<SceneTabs.Tab<K>>> active=page.domain().computed(owner,()->{
            for(SceneTabs.Tab<K> tab:tabs)if(Objects.equals(selected.get(),tab.key))return Collections.singletonList(tab);
            return Collections.emptyList();
        });
        SceneNode body=PanelStyle.full(PanelStyle.column()).gap(0);
        body.bind(NodeBinding.repeat(active,tab->tab.key,current->current.get().content.get()
            .bind(SceneMotion.enter(()->new EntranceOptions(page.theme().get().spatialMotion,page.theme().get().feedbackMotion,0,0)))));
        body.bind(NodeBinding.semantics(()->{
            page.runtime().interactionRevision().get();
            return active.get().isEmpty()?null:SceneSemantics.builder(SceneSemantics.Role.TAB_PANEL)
                .labelledBy(buttons.get(active.get().get(0).key)).build();
        }));
        body.bind(NodeBinding.value(()->{page.runtime().interactionRevision().get();return !active.get().isEmpty()&&!hasFocusableChild(body);},
            (node,value)->{if(node.focusable()!=value)node.focusable(value);}));
        root=PanelStyle.full(PanelStyle.column()).gap(12).add(header).add(body).own(owner).own(appearance.scope);
    }
    private void select(K key){
        SceneNode button=buttons.get(key);
        if(button!=null&&page.runtime().interactive(button)&&!Objects.equals(selected.get(),key))change.accept(key);
    }
    private List<SceneNode> available(){
        List<SceneNode> result=new ArrayList<>();
        for(SceneTabs.Tab<K> tab:tabs){SceneNode node=buttons.get(tab.key);if(tab.enabled.get()&&node.runtime()==page.runtime()&&page.runtime().interactive(node))result.add(node);}
        return result;
    }
    private K key(SceneNode button){for(SceneTabs.Tab<K> tab:tabs)if(buttons.get(tab.key)==button)return tab.key;return null;}
    private static boolean hasFocusableChild(SceneNode root){
        for(SceneNode child:root.children())if(child.visible()&&child.enabled()&&!child.destroyed()&&(child.focusable()||hasFocusableChild(child)))return true;
        return false;
    }
    private final class Segments implements SceneControl {
        @Override public List<ReadableSignal<?>> measureDependencies(SceneNode node){return Collections.singletonList(selected);}
        private SceneChildMeasurer items(SceneChildMeasurer source){
            List<SceneNode> items=new ArrayList<>(source.flowChildren());items.remove(indicator);
            return new SceneChildMeasurer(){
                public List<SceneNode> flowChildren(){return items;}
                public MeasuredSize measureChild(SceneNode child,Constraints limits){return source.measureChild(child,limits);}
                public Size sizeIntent(SceneNode child,SceneNode.Axis axis){return source.sizeIntent(child,axis);}
            };
        }
        @Override public MeasuredSize measure(SceneNode node,Constraints limits,SceneTextMeasurer text){return new MeasuredSize(0,0);}
        @Override public MeasuredSize measure(SceneNode node,Constraints limits,SceneTextMeasurer text,SceneChildMeasurer children){
            return SceneFlowLayout.measure(node,limits,items(children));
        }
        @Override public ChildPlacements arrange(SceneNode node,LayoutBox allocated,SceneChildMeasurer children){
            List<ChildPlacements.Entry> positions=new ArrayList<>(SceneFlowLayout.arrange(node,allocated,items(children)).entries());
            LayoutBox target=new LayoutBox(0,0,0,0);SceneNode active=buttons.get(selected.get());
            for(ChildPlacements.Entry position:positions)if(position.child==active)target=position.relativeBox;
            positions.add(0,new ChildPlacements.Entry(indicator,target));return new ChildPlacements(positions);
        }
        @Override public void paint(SceneNode node,SceneGeometryView geometry,PaintPlanBuilder paint){}
    }
    private final class Navigation implements SceneControl {
        @Override public MeasuredSize measure(SceneNode node,Constraints limits,SceneTextMeasurer text){return new MeasuredSize(0,0);}
        @Override public MeasuredSize measure(SceneNode node,Constraints limits,SceneTextMeasurer text,SceneChildMeasurer children){return SceneFlowLayout.measure(node,limits,children);}
        @Override public ChildPlacements arrange(SceneNode node,LayoutBox allocated,SceneChildMeasurer children){return SceneFlowLayout.arrange(node,allocated,children);}
        @Override public SceneFocusTraversal focusTraversal(SceneNode node){return (from,backward)->new SceneFocusTraversal.Cursor(){
            private boolean closed;
            public SceneFocusTraversal.Result prepare(){
                if(closed||from!=null)return SceneFocusTraversal.Result.end();
                List<SceneNode> enabled=available();if(enabled.isEmpty())return SceneFocusTraversal.Result.end();
                SceneNode target=page.runtime().focusRouter().focused().get();
                if(!enabled.contains(target))target=buttons.get(selected.get());
                return SceneFocusTraversal.Result.ready(enabled.contains(target)?target:enabled.get(0));
            }
            public void close(){closed=true;}
        };}
        private boolean move(SceneNode focused,SceneEditEvent event){
            List<SceneNode> enabled=available();int index=enabled.indexOf(focused);if(index<0)return false;
            int target;
            switch(event.command){
                case LEFT:target=Math.floorMod(index-1,enabled.size());break;
                case RIGHT:target=(index+1)%enabled.size();break;
                case HOME:target=0;break;
                case END:target=enabled.size()-1;break;
                default:return false;
            }
            SceneNode next=enabled.get(target);SceneFocusRouter.RangeHandle range=page.runtime().focusRouter().captureRange();
            if(page.runtime().focusRouter().navigateTo(page.runtime().captureMount(next))&&range.current()
                &&page.runtime().focusRouter().focused().get()==next)select(key(next));return true;
        }
        @Override public boolean editFallback(SceneNode node,SceneNode focused,SceneEditEvent event,SceneGeometryView geometry){return move(focused,event);}
        @Override public SceneEditContinuation editContinuation(SceneNode node,SceneNode focused,SceneEditEvent event){
            if(!available().contains(focused)||event.command!=SceneEditEvent.Command.LEFT&&event.command!=SceneEditEvent.Command.RIGHT
                &&event.command!=SceneEditEvent.Command.HOME&&event.command!=SceneEditEvent.Command.END)return null;
            return new SceneEditContinuation(){public boolean accepts(SceneNode actual){return available().contains(actual);}
                public boolean repeat(SceneEditEvent next){return move(page.runtime().focusRouter().focused().get(),next);}};
        }
        @Override public void paint(SceneNode node,SceneGeometryView geometry,PaintPlanBuilder paint){}
    }
}
