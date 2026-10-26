package club.heiqi.qz_architect.client.ui;

import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import club.heiqi.qz_architect.client.ClientRuntime;
import club.heiqi.qz_architect.client.ToolController;
import club.heiqi.qz_architect.core.capture.CaptureJob;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.core.tool.SingleplayerSession;
import club.heiqi.qz_architect.storage.png.PngCardReader;
import club.heiqi.uilib.ui.host.minecraft.MinecraftSceneScreen;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.control.SceneButton;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.world.World;

/** 页面拥有订阅；回执只更新仍属于原会话的页面，不拥有重新开窗的能力。 */
public final class ToolPanels {
    private ToolPanels() {}
    public static void openSelection(ClientRuntime client,ToolController controller){open(client,controller,null,null);}
    public static void openLibrary(ClientRuntime client,long[] target,double[] look){open(client,null,target.clone(),look.clone());}
    private static void open(ClientRuntime client,ToolController controller,long[] target,double[] look){
        Minecraft mc=Minecraft.getMinecraft();if(mc.theWorld==null||mc.thePlayer==null)return;
        GuiScreen origin=mc.currentScreen;World world=mc.theWorld;EntityPlayer player=mc.thePlayer;int dimension=player.dimension;
        SingleplayerSession session=client.session();
        client.enqueueUi(()->{
            if(mc.currentScreen!=origin||mc.theWorld!=world||mc.thePlayer!=player||player.dimension!=dimension||client.session()!=session)return;
            mc.displayGuiScreen(null);mc.displayGuiScreen(new Screen(client,controller,target,look));
        });
    }
    private static final class Screen extends MinecraftSceneScreen {
        private final ClientRuntime client;
        private final Surface[] surface;
        Screen(ClientRuntime client,ToolController controller,long[] target,double[] look){this(client,controller,target,look,new Surface[1]);}
        private Screen(ClientRuntime client,ToolController controller,long[] target,double[] look,Surface[] surface){
            super(client.uiDomain(),page->surface[0]=new Surface(page,client,controller,target,look));this.client=client;this.surface=surface;
        }
        @Override public void updateScreen(){super.updateScreen();client.post(()->{if(surface[0]!=null)surface[0].poll();});}
        @Override public boolean doesGuiPauseGame(){return false;}
        @Override public void drawDefaultBackground(){if(Minecraft.getMinecraft().theWorld==null)super.drawDefaultBackground();}
    }
    private static final class Surface implements AutoCloseable {
        private final ScenePageContext page;
        private final ClientRuntime client;
        private final ToolController controller;
        private final SingleplayerSession session;
        private final World world=Minecraft.getMinecraft().theWorld;
        private final EntityPlayer player=Minecraft.getMinecraft().thePlayer;
        private final int dimension=player.dimension;
        private final long[] target;
        private final double[] look;
        private final Signal<Integer> revision;
        private final Signal<String> status,search;
        private final PanelStyle.Inputs inputs=new PanelStyle.Inputs();
        private List<SingleplayerSession.CaptureStatus> captures=Collections.emptyList();
        private List<InstanceFacts> instances=Collections.emptyList();
        private List<PngCardReader.Summary> cards=Collections.emptyList();
        private PngCardReader.Summary selected;
        private UUID next,removeConfirm;
        private boolean closed,closing,busy,operation,ready;
        private long queryVersion;
        private String sessionProblem="";
        private int instanceOffset;
        private CaptureDraftEditor editor;
        Surface(ScenePageContext page,ClientRuntime client,ToolController controller,long[] target,double[] look){
            this.page=page;this.client=client;this.controller=controller;this.target=target;this.look=look;session=client.session();
            revision=page.domain().signal(0);status=page.domain().signal("");search=page.domain().signal("");
            ready=session!=null&&session.ready();page.own(this);
            SceneNode panel=PanelStyle.full(PanelStyle.column());PanelStyle.surface(page,panel,PanelStyle.Surface.PANEL);
            ToolText.header(page,panel,controller==null?"library":"capture",controller==null?"library_hint":"capture_hint",this::leave);
            SceneNode body=PanelStyle.scroll(page,panel);
            if(controller!=null){
                editor=new CaptureDraftEditor(page,controller,()->{revision.get();return ready&&!busy&&!operation;},this::leave);body.add(editor.node);
                page.own(controller.observeCapture(()->{if(current())changed();}));
                button(body,"capture_start",()->ready&&!busy&&!operation&&editor.ready(),()->{editor.requireReady();controller.captureSelection();});
                button(body,"restart",()->controller.captureState()!=ToolController.CaptureState.WAITING,()->{controller.restart();leave();});
                button(body,"library_open",()->ready,()->openLibrary(client,controller.placementTarget(),controller.look()));
            }else{
                ToolText.label(page,body,"target",true,target[0],target[1],target[2]);
                ToolText.label(page,body,"search",true);
                // 搜索节点只创建一次；分页及回执刷新不会打断焦点或输入法组字。
                inputs.input(page,body,search,false,4096,value->query(null));
                button(body,"refresh",()->ready&&!busy&&!operation,()->query(null));
            }
            SceneNode results=PanelStyle.column();body.add(results);
            results.bind(NodeBinding.repeat(()->Collections.singletonList(revision.get()),key->key,ignored->{SceneNode node=PanelStyle.column();if(controller!=null)captureProgress(node);else library(node);return node;}));
            PanelStyle.text(page,PanelStyle.footer(page,panel),"",false).bind(NodeBinding.value(()->{revision.get();ToolText.track();return ready?status.get():ToolController.sessionProblem(session);},SceneNode::text));
            page.mountOwned(PanelStyle.frame(page,panel,true,90,72));poll();if(controller==null&&ready)query(null);
        }
        private boolean current(){Minecraft mc=Minecraft.getMinecraft();return !closed&&mc.theWorld==world&&mc.thePlayer==player&&player.dimension==dimension&&client.session()==session&&(session==null||session.active());}
        private void changed(){if(!closed)revision.set(revision.get()+1);}
        private void leave(){
            if(closing||closed)return;closing=true;
            client.enqueueUi(()->{
                Minecraft mc=Minecraft.getMinecraft();GuiScreen active=mc.currentScreen;
                if(active instanceof Screen&&((Screen)active).surface[0]==this)mc.displayGuiScreen(null);
            });
        }
        private void run(Runnable action){if(!current())return;try{inputs.requireReady();action.run();}catch(IllegalArgumentException|IllegalStateException error){busy=false;operation=false;status.set(error.getMessage());changed();}}
        private void button(SceneNode parent,String key,BooleanSupplier enabled,Runnable action){
            SceneNode node=SceneButton.create(page,()->ToolText.trackedText(key),()->PanelStyle.theme(page,PanelStyle.ActionStyle.STANDARD,false),()->run(action));
            node.bind(NodeBinding.value(()->{revision.get();return current()&&enabled.getAsBoolean();},SceneNode::enabled));parent.add(node);
        }
        void poll(){
            if(closed)return;if(!current()){leave();return;}
            boolean nextReady=session!=null&&session.ready();boolean becameReady=!ready&&nextReady;boolean refresh=ready!=nextReady;ready=nextReady;
            String problem=session==null?"":session.problem();if(!sessionProblem.equals(problem)){sessionProblem=problem;refresh=true;}
            if(session!=null){
                List<SingleplayerSession.CaptureStatus> nextCaptures=session.captures();List<InstanceFacts> nextInstances=session.instances();
                if(controller!=null&&captures!=nextCaptures){captures=nextCaptures;refresh=true;}
                if(controller==null&&instances!=nextInstances){instances=nextInstances;if(instanceOffset>=instances.size())instanceOffset=0;removeConfirm=null;refresh=true;}
            }
            if(refresh)changed();if(controller==null&&becameReady&&!busy&&!operation)query(null);
        }
        private void captureProgress(SceneNode parent){
            PanelStyle.text(page,parent,controller.captureStatus(),false);
            for(SingleplayerSession.CaptureStatus capture:captures){
                if(!capture.id.equals(controller.captureId()))continue;
                PanelStyle.heading(page,parent,capture.name);
                ToolText.label(page,parent,"state_"+capture.state.name().toLowerCase(java.util.Locale.ROOT),false);
                PanelStyle.text(page,parent,capture.detail,true);
                if(capture.state==CaptureJob.State.COMPLETE)ToolText.label(page,parent,"capture_saved",false);
            }
        }
        private void query(UUID cursor){
            if(!current()||!ready)return;
            long version=++queryVersion;busy=true;selected=null;next=null;cards=Collections.emptyList();changed();
            session.library(search.get(),cursor,result->client.post(()->{
                if(!current()||version!=queryVersion)return;busy=false;
                if(result.success()){cards=result.value.cards;next=result.value.next;status.set("");}
                else status.set(result.error);changed();
            }));
        }
        private void library(SceneNode parent){
            ToolText.heading(page,parent,"library");
            if(cards.isEmpty())ToolText.label(page,parent,busy?"loading":"empty",true);
            for(PngCardReader.Summary card:cards){
                SceneNode row=PanelStyle.selectedCard(page,parent,selected==card,!busy&&!operation,()->{selected=card;changed();});
                PanelStyle.text(page,row,card.name,false);ToolText.label(page,row,"size",true,card.sizeX,card.sizeY,card.sizeZ);
            }
            button(parent,"first_page",()->ready&&!busy&&!operation,()->query(null));
            button(parent,"next_page",()->ready&&!busy&&!operation&&next!=null,()->query(next));
            if(selected!=null){
                PanelStyle.heading(page,parent,selected.name);ToolText.label(page,parent,"size",true,selected.sizeX,selected.sizeY,selected.sizeZ);
                button(parent,"place",()->ready&&!busy&&!operation,this::place);
            }
            ToolText.heading(page,parent,"instances");
            int start=Math.min(instanceOffset,Math.max(0,instances.size()-1)),end=Math.min(instances.size(),start+32);
            if(instances.isEmpty())ToolText.label(page,parent,"instances_empty",true);
            for(int at=start;at<end;at++){
                InstanceFacts facts=instances.get(at);SceneNode card=PanelStyle.card(page,parent);
                ToolText.label(page,card,"instance",false,PanelStyle.shortId(facts.id),facts.dimension);
                ToolText.label(page,card,"size",true,facts.sizeX,facts.sizeY,facts.sizeZ);
                ToolText.label(page,card,"anchor",true,facts.transform.anchor(SpatialTransform.Axis.X),facts.transform.anchor(SpatialTransform.Axis.Y),facts.transform.anchor(SpatialTransform.Axis.Z));
                if(facts.contentProblem!=null)PanelStyle.text(page,card,facts.contentProblem,true);
                preview(card,facts.id);
                button(card,"remove",()->ready&&!busy&&!operation,()->{removeConfirm=facts.id;changed();});
                if(facts.id.equals(removeConfirm)){
                    ToolText.label(page,card,"remove_hint",true);
                    button(card,"remove_confirm",()->ready&&!busy&&!operation,()->remove(facts.id));
                    button(card,"cancel",()->!busy&&!operation,()->{removeConfirm=null;changed();});
                }
            }
            button(parent,"previous_instances",()->!busy&&!operation&&instanceOffset>0,()->{instanceOffset=Math.max(0,instanceOffset-32);changed();});
            button(parent,"next_instances",()->!busy&&!operation&&instanceOffset+32<instances.size(),()->{instanceOffset+=32;changed();});
        }
        private void preview(SceneNode parent,UUID id){
            SceneNode preview=PanelStyle.column();parent.add(preview);
            preview.bind(NodeBinding.repeat(()->{
                client.previewRevision().get();String problem=client.previewProblem(id);
                return problem.isEmpty()?Collections.<String>emptyList():Collections.singletonList(problem);
            },problem->problem,problem->{
                SceneNode node=PanelStyle.column();PanelStyle.text(page,node,"",true).bind(NodeBinding.value(problem,SceneNode::text));
                button(node,"retry_preview",()->ready&&!operation,()->client.retryPreview(id));return node;
            }));
        }
        private void place(){
            if(selected==null||busy||operation||!ready)return;PngCardReader.Summary card=selected;operation=true;status.set(ToolText.trackedText("placing"));changed();
            session.place(card.identity,dimension,target,look,result->client.post(()->{
                if(!current())return;operation=false;status.set(result.success()?ToolText.trackedText("placed",PanelStyle.shortId(result.value.id)):result.error);changed();
            }));
        }
        private void remove(UUID id){
            operation=true;changed();session.remove(id,result->client.post(()->{
                if(!current())return;operation=false;removeConfirm=null;status.set(result.success()?ToolText.trackedText("removed"):result.error);changed();
            }));
        }
        @Override public void close(){closed=true;queryVersion++;}
    }
}
