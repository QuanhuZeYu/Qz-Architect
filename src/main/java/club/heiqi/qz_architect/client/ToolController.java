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
    private net.minecraft.world.World draftWorld;
    private net.minecraft.entity.player.EntityPlayer draftPlayer;
    private UUID draftId=UUID.randomUUID();
    private final String[][] coordinates={{"","",""},{"","",""}};
    private String captureName="";
    private boolean captureComposing;
    public enum CaptureState { EDITING, WAITING, UNCONFIRMED, ACCEPTED }
    private CaptureState captureState=CaptureState.EDITING;
    private String captureStatus="";
    private final java.util.Set<Runnable> captureObservers=new java.util.LinkedHashSet<>();
    public AutoCloseable observeCapture(Runnable observer){captureObservers.add(observer);return ()->captureObservers.remove(observer);}
    private void captureChanged(){for(Runnable observer:new java.util.ArrayList<>(captureObservers))observer.run();}
    public UUID draftId(){return draftId;}
    public String captureName(){return captureName;}
    public String coordinate(int corner,int axis){return coordinates[corner][axis];}
    public CaptureState captureState(){return captureState;}
    public String captureStatus(){return captureStatus;}
    public boolean draftCurrent(UUID id){Minecraft mc=Minecraft.getMinecraft();return draftWorld!=null&&draftId.equals(id)&&mc.theWorld==draftWorld&&mc.thePlayer==draftPlayer&&draftPlayer!=null&&draftPlayer.dimension==dimension;}
    /** 原始输入归工具草稿；只有整个范围合法才发布供世界预览使用的已接受角点。 */
    public void editCapture(UUID id,String[][] values,String name,boolean composing){
        if(!draftCurrent(id)||captureState!=CaptureState.EDITING)throw new IllegalStateException("捕获草稿已变化或已提交");
        for(int corner=0;corner<2;corner++)for(int axis=0;axis<3;axis++)coordinates[corner][axis]=values[corner][axis];
        captureName=name;captureComposing=composing;
        if(!composing&&regionProblem().isEmpty()){first=parseCorner(0);second=parseCorner(1);}
    }
    private long[] parseCorner(int corner){return new long[]{Long.parseLong(coordinates[corner][0]),Long.parseLong(coordinates[corner][1]),Long.parseLong(coordinates[corner][2])};}
    public String regionProblem(){
        if(!draftCurrent(draftId))return "捕获场景已变化，请重新使用选区工具";
        try{
            for(int corner=0;corner<2;corner++)for(int axis=0;axis<3;axis++){String problem=coordinateProblem(axis,coordinates[corner][axis]);if(!problem.isEmpty())return problem;}
            long[] a=parseCorner(0),b=parseCorner(1);
            for(int axis=0;axis<3;axis++){
                Math.addExact(Math.subtractExact(Math.max(a[axis],b[axis]),Math.min(a[axis],b[axis])),1);
            }
            return "";
        }catch(NumberFormatException error){return "两个角点的坐标均须为完整整数";}
        catch(ArithmeticException error){return "选区尺寸超出可表达范围";}
    }
    public String coordinateProblem(int axis,String value){
        if(!draftCurrent(draftId))return "捕获场景已变化";
        try{long coordinate=Long.parseLong(value);long limit=axis==1?draftWorld.getHeight():29999999L;
            return (axis==1?(coordinate<0||coordinate>=limit):(coordinate<-limit||coordinate>limit))?"坐标超出当前世界范围":"";
        }catch(NumberFormatException error){return "请输入完整整数坐标";}
    }
    public String nameProblem(String value){
        if(value.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>ToolMessage.MAX_NAME)return "捕获名称超出 UTF-8 字节上限 "+ToolMessage.MAX_NAME;
        for(int at=0;at<value.length();){int cp=value.codePointAt(at);at+=Character.charCount(cp);if(Character.isISOControl(cp))return "捕获名称不能包含控制字符";}
        return "";
    }
    public String captureProblem(){
        if(captureComposing)return "请先完成输入法组字";
        String problem=regionProblem();if(!problem.isEmpty())return problem;
        return nameProblem(captureName);
    }
    public String captureDimensions(){
        String problem=regionProblem();if(!problem.isEmpty())return problem;
        long[] a=parseCorner(0),b=parseCorner(1);StringBuilder result=new StringBuilder("尺寸：");
        for(int axis=0;axis<3;axis++){if(axis>0)result.append(" × ");result.append(Math.addExact(Math.subtractExact(Math.max(a[axis],b[axis]),Math.min(a[axis],b[axis])),1));}
        return result.toString();
    }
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
        long[] point={x,y,z};if(index==0)first=point;else second=point;for(int axis=0;axis<3;axis++)coordinates[index][axis]=Long.toString(point[axis]);
    }
    public void reselect(int index){if(index<0||index>1)throw new IllegalArgumentException("非法角点");picking=index;}
    public void restart(){first=null;second=null;picking=-1;draftId=UUID.randomUUID();captureName="";captureComposing=false;captureState=CaptureState.EDITING;captureStatus="";for(String[] corner:coordinates)java.util.Arrays.fill(corner,"");}
    public void setProgressMode(boolean value){progressMode=value;}
    /** 接管属于工具状态，不随窗口 dispose 丢失；该回调仍由 ToolClient 的128项限额和连接 epoch 管理。 */
    public UUID captureSelection(String name,java.util.function.Consumer<ToolMessage> observer){
        if(captureState!=CaptureState.EDITING)throw new IllegalStateException("捕获已提交；请查询进度，不重复发送");
        if(!captureName.equals(name))throw new IllegalStateException("名称草稿已变化，请确认当前输入");
        String problem=captureProblem();if(!problem.isEmpty())throw new IllegalArgumentException(problem);
        long[] a=parseCorner(0),b=parseCorner(1);final UUID submitted=draftId;
        captureState=CaptureState.WAITING;captureStatus="等待服务端接管捕获";captureChanged();
        try{return runtime.tools().capture(a[0],a[1],a[2],b[0],b[1],b[2],name,reply->{
            if(draftCurrent(submitted)){
                if(reply.kind==ToolMessage.Kind.CAPTURED&&reply.capture!=null&&reply.error.isEmpty()){captureState=CaptureState.ACCEPTED;captureStatus="服务端已接管捕获";progressMode=true;}
                else if(!reply.error.isEmpty()){captureState=CaptureState.EDITING;captureStatus=reply.error;}
                else{captureState=CaptureState.UNCONFIRMED;captureStatus="捕获结果未确认，请查询进度；不会自动重发";}
                captureChanged();
            }
            observer.accept(reply);
        });}catch(RuntimeException error){captureState=CaptureState.UNCONFIRMED;captureStatus="接管结果未确认，请查询进度";captureChanged();throw error;}
    }
    public void captureAccepted(){progressMode=true;ToolPanels.openProgress(runtime);}
    public void disconnected(){generation++;pending=null;dimension=Integer.MIN_VALUE;draftWorld=null;draftPlayer=null;restart();progressMode=false;}
    public void tick(){
        Minecraft mc=Minecraft.getMinecraft();
        if(mc.theWorld!=draftWorld||mc.thePlayer!=draftPlayer||mc.thePlayer!=null&&mc.thePlayer.dimension!=dimension){
            restart();generation++;if(pending!=null)runtime.tools().detach(pending);pending=null;
            draftWorld=mc.theWorld;draftPlayer=mc.thePlayer;dimension=mc.thePlayer==null?Integer.MIN_VALUE:mc.thePlayer.dimension;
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
        else if(first==null)setCorner(0,point[0],point[1],point[2]);
        else{setCorner(1,point[0],point[1],point[2]);ToolPanels.openSelection(runtime,this);}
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
