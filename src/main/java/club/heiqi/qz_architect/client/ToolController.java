package club.heiqi.qz_architect.client;

import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.util.MovingObjectPosition;
import net.minecraft.util.Vec3;
import club.heiqi.qz_architect.client.ui.ArchitectPanel;
import club.heiqi.qz_architect.client.ui.ToolPanels;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.space.WorldInteraction;
import club.heiqi.qz_architect.platform.forge.ArchitectTools;
import club.heiqi.qz_architect.platform.forge.network.ToolMessage;

/** 一客户端一选区；右键位置和方向在请求之前复制，等待期间不重新采样。 */
public final class ToolController {
    private final ClientRuntime runtime;
    private long[] first,second;
    private int dimension=Integer.MIN_VALUE,picking=-1;
    private boolean progressMode;
    private long generation;
    private UUID pending;
    public ToolController(ClientRuntime runtime){this.runtime=runtime;}
    public static final class Selection {
        public final long[] first,second;
        Selection(long[] first,long[] second){this.first=first==null?null:first.clone();this.second=second==null?null:second.clone();}
    }
    public Selection selection(){return new Selection(first,second);}
    public boolean progressMode(){return progressMode;}
    public boolean isProgressMode(){return progressMode;}
    public void setCorner(int index,long x,long y,long z){
        if(index<0||index>1)throw new IllegalArgumentException("非法角点");
        long[] point={x,y,z};if(index==0)first=point;else second=point;
    }
    public void reselect(int index){if(index<0||index>1)throw new IllegalArgumentException("非法角点");picking=index;}
    public void restart(){first=null;second=null;picking=-1;}
    public void setProgressMode(boolean value){progressMode=value;}
    /** 接管属于工具状态，不随窗口 dispose 丢失；该回调仍由 ToolClient 的128项限额和连接 epoch 管理。 */
    public UUID captureSelection(String name,java.util.function.Consumer<ToolMessage> observer){
        Selection selected=selection();
        if(selected.first==null||selected.second==null)throw new IllegalStateException("先确定两个角点");
        long[] a=selected.first,b=selected.second;
        return runtime.tools().capture(a[0],a[1],a[2],b[0],b[1],b[2],name,reply->{
            if(reply.kind==ToolMessage.Kind.CAPTURED&&reply.capture!=null&&reply.error.isEmpty())progressMode=true;
            observer.accept(reply);
        });
    }
    public void captureAccepted(){progressMode=true;ToolPanels.openProgress(runtime);}
    public void disconnected(){generation++;pending=null;dimension=Integer.MIN_VALUE;restart();progressMode=false;}
    public void tick(){
        Minecraft mc=Minecraft.getMinecraft();
        if(mc.thePlayer!=null&&mc.thePlayer.dimension!=dimension){
            if(dimension!=Integer.MIN_VALUE){restart();generation++;if(pending!=null)runtime.tools().detach(pending);pending=null;}
            dimension=mc.thePlayer.dimension;
        }
    }
    public void use(ArchitectTools.Kind kind){
        Minecraft mc=Minecraft.getMinecraft();if(mc.thePlayer==null||mc.theWorld==null||mc.currentScreen!=null)return;
        tick();generation++;if(pending!=null){runtime.tools().detach(pending);pending=null;}
        try{
            if(kind==ArchitectTools.Kind.SELECTION){select(mc);return;}
            if(!runtime.tools().ready())throw new IllegalStateException("工具连接正在准备，请稍后再使用");
            if(kind==ArchitectTools.Kind.LIBRARY){ToolPanels.openLibrary(runtime,null);return;}
            long captured=generation;int world=dimension;
            if(kind==ArchitectTools.Kind.ADMIN){
                pending=runtime.tools().authority(reply->{if(!current(captured,world))return;pending=null;
                    if(reply.kind==ToolMessage.Kind.AUTHORITY_REPLY&&reply.administrator)ArchitectPanel.openAdmin(runtime);
                    else ClientRuntime.tell(reply.error.isEmpty()?"管理员管理器需要管理员或 OP 权限":reply.error);});return;
            }
            Vec3 eye=mc.thePlayer.getPosition(1),look=mc.thePlayer.getLook(1);
            double reach=mc.playerController.getBlockReachDistance();MovingObjectPosition hit=mc.thePlayer.rayTrace(reach,1);
            double blocked=hit!=null&&hit.typeOfHit==MovingObjectPosition.MovingObjectType.BLOCK?eye.distanceTo(hit.hitVec):reach;
            long[] target=hit!=null&&hit.typeOfHit==MovingObjectPosition.MovingObjectType.BLOCK
                ?new long[]{hit.blockX,Math.addExact((long)hit.blockY,1),hit.blockZ}
                :new long[]{(long)Math.floor(eye.xCoord+look.xCoord*5),(long)Math.floor(eye.yCoord+look.yCoord*5),(long)Math.floor(eye.zCoord+look.zCoord*5)};
            double[] direction={look.xCoord,look.yCoord,look.zCoord};
            pending=runtime.tools().pick(new double[]{eye.xCoord,eye.yCoord,eye.zCoord},direction,reach,blocked,reply->{
                if(!current(captured,world))return;pending=null;
                if(reply.kind!=ToolMessage.Kind.PICKED){ClientRuntime.tell(reply.error);return;}
                if(reply.picked!=null)ArchitectPanel.openSelected(runtime,reply.picked);
                else ToolPanels.openLibrary(runtime,(card,type)->{
                    if(Minecraft.getMinecraft().thePlayer==null||Minecraft.getMinecraft().thePlayer.dimension!=world)
                        throw new IllegalStateException("放置时所在维度已改变，请重新使用放置工具");
                    if(type==InstanceFacts.Type.CREATIVE&&!Minecraft.getMinecraft().thePlayer.capabilities.isCreativeMode)throw new IllegalStateException("当前玩家不能创建创造实例");
                    long[] anchor=WorldInteraction.placementAnchor(card.sizeX,card.sizeY,card.sizeZ,target,direction);
                    return runtime.instances().create(card.identity,anchor[0],anchor[1],anchor[2],type);
                });
            });
        }catch(IllegalArgumentException|IllegalStateException e){ClientRuntime.tell(e.getMessage());}
    }
    private boolean current(long captured,int world){
        Minecraft mc=Minecraft.getMinecraft();return generation==captured&&mc.thePlayer!=null&&mc.thePlayer.dimension==world&&mc.currentScreen==null;
    }
    private void select(Minecraft mc){
        if(mc.thePlayer.isSneaking()){ToolPanels.openModes(runtime,this);return;}
        if(progressMode){ToolPanels.openProgress(runtime);return;}
        if(picking<0&&first!=null&&second!=null){ToolPanels.openSelection(runtime,this);return;}
        long[] point=aim();
        if(picking>=0){setCorner(picking,point[0],point[1],point[2]);picking=-1;ToolPanels.openSelection(runtime,this);}
        else if(first==null)first=point;
        else{second=point;ToolPanels.openSelection(runtime,this);}
    }
    private long[] aim(){
        Minecraft mc=Minecraft.getMinecraft();Vec3 eye=mc.thePlayer.getPosition(1),look=mc.thePlayer.getLook(1);
        MovingObjectPosition hit=mc.thePlayer.rayTrace(mc.playerController.getBlockReachDistance(),1);
        if(hit!=null&&hit.typeOfHit==MovingObjectPosition.MovingObjectType.BLOCK)return new long[]{hit.blockX,hit.blockY,hit.blockZ};
        return new long[]{(long)Math.floor(eye.xCoord+look.xCoord*3),(long)Math.floor(eye.yCoord+look.yCoord*3),(long)Math.floor(eye.zCoord+look.zCoord*3)};
    }
    public Selection previewSelection(){
        Minecraft mc=Minecraft.getMinecraft();if(mc.thePlayer==null||mc.thePlayer.dimension!=dimension)return new Selection(null,null);
        if(first!=null&&(second==null||picking==1))return new Selection(first,aim());
        if(picking==0)return new Selection(aim(),second);
        return selection();
    }
}
