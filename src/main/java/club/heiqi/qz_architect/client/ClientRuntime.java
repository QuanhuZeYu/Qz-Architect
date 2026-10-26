package club.heiqi.qz_architect.client;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.util.ChatComponentText;
import net.minecraftforge.client.event.RenderWorldLastEvent;
import net.minecraftforge.common.MinecraftForge;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import cpw.mods.fml.common.network.FMLNetworkEvent;
import club.heiqi.qz_architect.core.library.SharedContentAccess;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.uilib.ui.reactive.ReactiveDomain;
import net.minecraft.client.resources.IReloadableResourceManager;
import net.minecraft.client.resources.IResourceManagerReloadListener;

/** 客户端输入/准备/绘制装配。单后台工作者，所有平台材质与GL工作回客户端线程。 */
public final class ClientRuntime {
    private club.heiqi.qz_architect.core.tool.SingleplayerSession singleplayer;
    private final ToolController toolController=new ToolController(this);
    private final Map<java.util.UUID,Integer> worldPreviews=new LinkedHashMap<>();
    private List<club.heiqi.qz_architect.core.instance.InstanceFacts> instanceSnapshot=java.util.Collections.emptyList();
    private boolean worldDirty=true;
    private int worldDimension=Integer.MIN_VALUE;
    private long worldX=Long.MIN_VALUE,worldY,worldZ;
    private long nextContentPoll;
    private boolean pollingContent;
    public club.heiqi.qz_architect.core.tool.SingleplayerSession session(){return singleplayer;}
    public ToolController toolController(){return toolController;}
    /** 后台结果仅排队；UI 状态与节点始终在客户端状态域内更新。 */
    public void post(Runnable action){returned.add(action);}
    private void clearWorldPreviews(){
        for(Integer id:new ArrayList<>(worldPreviews.values()))close(id);
        worldPreviews.clear();instanceSnapshot=java.util.Collections.emptyList();worldDimension=Integer.MIN_VALUE;worldDirty=true;
    }
    private void reconcileWorldPreviews(Minecraft mc){
        club.heiqi.qz_architect.core.tool.SingleplayerSession available=mc.theWorld!=null&&mc.thePlayer!=null&&mc.isSingleplayer()
            ?club.heiqi.qz_architect.QzArchitect.proxy.session():null;
        if(available!=null&&!available.active())available=null;
        if(available!=singleplayer){
            clearWorldPreviews();closeAll();toolController.disconnected();singleplayer=available;
        }
        if(singleplayer==null||!singleplayer.ready())return;
        if(worldDimension!=mc.thePlayer.dimension){clearWorldPreviews();worldDimension=mc.thePlayer.dimension;}
        List<club.heiqi.qz_architect.core.instance.InstanceFacts> facts=singleplayer.instances();
        if(facts!=instanceSnapshot){instanceSnapshot=facts;worldDirty=true;}
        long x=(long)Math.floor(mc.thePlayer.posX),y=(long)Math.floor(mc.thePlayer.posY),z=(long)Math.floor(mc.thePlayer.posZ);
        if(x!=worldX||y!=worldY||z!=worldZ){worldX=x;worldY=y;worldZ=z;worldDirty=true;}
        if(!worldDirty)return;worldDirty=false;
        Map<java.util.UUID,club.heiqi.qz_architect.core.instance.InstanceFacts> visible=new LinkedHashMap<>();
        for(club.heiqi.qz_architect.core.instance.InstanceFacts fact:facts){
            if(fact.dimension==worldDimension&&fact.contentAvailable()
                &&PreviewSession.distanceSquared(fact.transform,fact.sizeX,fact.sizeY,fact.sizeZ,mc.thePlayer.posX,mc.thePlayer.posY,mc.thePlayer.posZ)<=distance*distance)
                visible.put(fact.id,fact);
        }
        for(java.util.UUID id:new ArrayList<>(worldPreviews.keySet())){
            Integer preview=worldPreviews.get(id);PreviewSession current=sessions.get(preview);
            club.heiqi.qz_architect.core.instance.InstanceFacts fact=visible.get(id);
            if(fact==null||current==null||!fact.content.equals(current.expectedContent)){
                worldPreviews.remove(id);close(preview);
            }
        }
        for(club.heiqi.qz_architect.core.instance.InstanceFacts fact:visible.values()){
            if(worldPreviews.containsKey(fact.id))continue;
            PreviewSession preview=new PreviewSession(++nextId,fact.dimension);
            preview.source=singleplayer.cardFile(fact.content);preview.expectedContent=fact.content;
            preview.sx=fact.sizeX;preview.sy=fact.sizeY;preview.sz=fact.sizeZ;
            preview.transform=fact.transform;preview.mode=PreviewSession.Mode.TERRAIN;preview.opacity=fact.opacity;preview.instance=fact.id;
            sessions.put(preview.id,preview);worldPreviews.put(fact.id,preview.id);
        }
    }
    /** 文件事件的 stamp 校验也留在后台，客户端帧不做磁盘读取。 */
    private void pollContentChanges(){
        long now=System.nanoTime();if(pollingContent||now<nextContentPoll)return;
        pollingContent=true;nextContentPoll=now+250_000_000L;
        try{worker.execute(()->{try{content.pollChanges();}finally{returned.add(()->pollingContent=false);}});}
        catch(RejectedExecutionException error){pollingContent=false;}
    }
    private final SharedContentAccess content;
    private final ThreadPoolExecutor worker;
    private final ConcurrentLinkedQueue<Runnable> returned=new ConcurrentLinkedQueue<>();
    private final Map<Integer,PreviewSession> sessions=new LinkedHashMap<>();
    private final PreviewPlanner planner=new PreviewPlanner();
    private final PreviewBackend backend=new PreviewBackend();
    private final ReactiveDomain uiDomain=ReactiveDomain.direct();
    private club.heiqi.uilib.ui.reactive.Signal<Integer> resourceRevision;
    private club.heiqi.uilib.ui.reactive.Signal<Integer> previewRevision;
    private final IResourceManagerReloadListener reload=manager->returned.add(()->{
        resourceRevision.set(resourceRevision.get()+1);for(PreviewSession preview:sessions.values())preview.invalidate();
    });
    public club.heiqi.uilib.ui.reactive.ReadableSignal<Integer> resourcesRevision(){return resourceRevision;}
    public club.heiqi.uilib.ui.reactive.ReadableSignal<Integer> previewRevision(){return previewRevision;}
    public String previewProblem(java.util.UUID instance){
        previewRevision.get();Integer id=worldPreviews.get(instance);PreviewSession preview=id==null?null:sessions.get(id);
        return preview!=null&&preview.failed?preview.status:"";
    }
    public void retryPreview(java.util.UUID instance){
        if(singleplayer==null||!singleplayer.ready())throw new IllegalStateException("单人会话已关闭");
        Integer id=worldPreviews.get(instance);PreviewSession preview=id==null?null:sessions.get(id);
        if(preview==null||preview.closed)return;
        preview.invalidate();if(preview.lease!=null){retireLease(preview.lease);preview.lease=null;}
        preview.failed=false;preview.status="等待准备";previewRevision.set(previewRevision.get()+1);
    }
    private void previewFailed(PreviewSession preview,String reason){
        preview.failed=true;preview.status=reason;previewRevision.set(previewRevision.get()+1);
        tell("预览 "+preview.id+" "+reason);
    }
    private final ConcurrentLinkedQueue<Runnable> uiActions=new ConcurrentLinkedQueue<>();
    public ReactiveDomain uiDomain(){return uiDomain;}
    /** 延后切页，保持原开页资格核验，并让输入事件先完成自身结算。 */
    public void enqueueUi(Runnable action){uiActions.add(action);}
    private int nextId,roundRobin;
    private boolean cacheClearPending;
    private PreviewPreparation preparation;
    private static final int ACQUIRE_LIMIT=16;
    // 限制新增工作而非可见用途数量；关闭积压最多来自既有租约与已取得任务，不继续扩张。
    private int acquiringLeases,retiringLeaseCount;
    private boolean closingLeases;
    private final java.util.ArrayDeque<SharedContentAccess.Lease> retiringLeases=new java.util.ArrayDeque<>();
    private double distance=96;
    private long budgetNanos=2_000_000;
    public final Path imports;
    public ClientRuntime(Path directory) throws IOException {
        uiDomain.execute(()->{resourceRevision=uiDomain.signal(0);previewRevision=uiDomain.signal(0);});
        Files.createDirectories(directory);imports=directory.resolve("qz-architect/imports");Files.createDirectories(imports);
        content=new SharedContentAccess(directory.resolve("qz-architect/cards"));
        worker=new ThreadPoolExecutor(1,1,0,TimeUnit.MILLISECONDS,new ArrayBlockingQueue<>(16),r->{
            Thread thread=new Thread(r,"Qz-Architect preview reader");thread.setDaemon(true);return thread;});
        preparation=new PreviewPreparation(worker,this::post,planner,backend,this::previewFailed);
        club.heiqi.qz_architect.client.ui.ToolText.install(resourcesRevision());
        ((IReloadableResourceManager)Minecraft.getMinecraft().getResourceManager()).registerReloadListener(reload);
        MinecraftForge.EVENT_BUS.register(this);FMLCommonHandler.instance().bus().register(this);
    }
    public int open(Path file){
        Minecraft mc=Minecraft.getMinecraft();if(mc.theWorld==null||mc.thePlayer==null)throw new IllegalStateException("需要进入客户端世界");
        if(sessions.size()>=16)throw new IllegalStateException("开发会话上限16，请先关闭会话");
        PreviewSession s=new PreviewSession(++nextId,mc.thePlayer.dimension);s.source=file.toAbsolutePath().normalize();sessions.put(s.id,s);
        long x=(long)Math.floor(mc.thePlayer.posX),y=(long)Math.floor(mc.thePlayer.posY),z=(long)Math.floor(mc.thePlayer.posZ);
        s.openingAnchor=new long[]{x,y,z};acquire(s,x,y,z);return s.id;
    }
    private void acquire(PreviewSession s,long x,long y,long z){
        if(s.opening||acquiringLeases>=ACQUIRE_LIMIT||retiringLeaseCount!=0)return;
        s.opening=true;acquiringLeases++;Path acquiredSource=s.source;
        try{worker.execute(()->{
            SharedContentAccess.Lease lease=null;
            try{lease=content.acquire(acquiredSource);long[] size=lease.read(r->new long[]{r.sizeX(),r.sizeY(),r.sizeZ()});
                if(s.expectedContent!=null&&(!s.expectedContent.equals(lease.identity())
                    ||size[0]!=s.sx||size[1]!=s.sy||size[2]!=s.sz))throw new IOException("本体身份或尺寸与实例事实不一致");
                SharedContentAccess.Lease result=lease;lease=null;
                returned.add(()->{acquiringLeases--;s.opening=false;
                    // 文件取得不依赖外观代次：mode/reload期间取得成功仍归属同一用途。
                    if(s.closed||sessions.get(s.id)!=s||!acquiredSource.equals(s.source)){retireLease(result);return;}
                    if(!result.valid()){retireLease(result);previewFailed(s,"取得期间文件变化，请在蓝图浏览器重新读取预览");return;}
                    if(s.transform==null)s.opened(result,size,x,y,z);else{s.lease=result;s.status="局部准备中";}
                    tell("预览 "+s.id+"："+result.identity()+"，范围 "+size[0]+"×"+size[1]+"×"+size[2]);});
            }catch(Exception e){
                if(lease!=null){closeLeaseNow(lease);lease=null;}
                String reason=e.getMessage();org.apache.logging.log4j.LogManager.getLogger("Qz-Architect").error("预览本体打开失败 session="+s.id+" source="+acquiredSource,e);
                returned.add(()->{acquiringLeases--;s.opening=false;if(!s.closed&&sessions.get(s.id)==s)previewFailed(s,"失败："+reason);});
            }finally{if(lease!=null)closeLeaseNow(lease);}
        });}catch(RejectedExecutionException e){acquiringLeases--;s.opening=false;s.status="等待准备";}
    }
    public PreviewSession session(int id){PreviewSession s=sessions.get(id);if(s==null)throw new IllegalArgumentException("不存在的预览会话");return s;}
    public void close(int id){worldDirty=true;PreviewSession s=sessions.remove(id);if(s!=null){
        s.closed=true;s.invalidate();if(s.lease!=null){retireLease(s.lease);s.lease=null;}
        preparation.discardObsolete();
    }
        if(sessions.isEmpty()){cacheClearPending=true;submitCacheClear();}
    }
    private void closeAll(){for(Integer id:new ArrayList<>(sessions.keySet()))close(id);preparation.discardObsolete();}
    private void submitCacheClear(){
        if(!cacheClearPending)return;
        try{worker.execute(planner::clear);cacheClearPending=false;}
        catch(RejectedExecutionException e){/* 保留需求，下个客户端帧重试，不在客户端线程触碰后台缓存。 */}
    }
    public void configureDistance(double value){if(!Double.isFinite(value)||value<=0||value>512)throw new IllegalArgumentException("展示距离需在(0,512]内");distance=value;worldDirty=true;}
    public void configureBudget(double ms){if(!Double.isFinite(ms)||ms<=0||ms>50)throw new IllegalArgumentException("准备预算需在(0,50]毫秒内");budgetNanos=(long)(ms*1_000_000);}
    @SubscribeEvent public void disconnect(FMLNetworkEvent.ClientDisconnectionFromServerEvent event){
        returned.add(()->{clearWorldPreviews();closeAll();singleplayer=null;toolController.disconnected();});
    }
    @SubscribeEvent public void tick(TickEvent.ClientTickEvent event){
        if(event.phase!=TickEvent.Phase.END)return;
        // 切屏位于状态域外：旧页 close 的顶层清理必须完成，才能同步 initGui 取得下一页原生输入桥。
        // 只消费本轮起点已有的动作，切页或状态回调追加的动作留到下一 tick。
        for(int count=uiActions.size();count>0;count--){Runnable action=uiActions.poll();if(action!=null)action.run();}
        uiDomain.execute(this::advanceClient);
    }
    private void advanceClient(){
        long deadline=System.nanoTime()+budgetNanos;submitLeaseClosures();submitCacheClear();pollContentChanges();Runnable next;
        while(System.nanoTime()<deadline&&(next=returned.poll())!=null)next.run();
        Minecraft mc=Minecraft.getMinecraft();
        reconcileWorldPreviews(mc);
        toolController.tick();
        if(mc.theWorld==null||mc.thePlayer==null){clearWorldPreviews();if(!sessions.isEmpty())closeAll();return;}
        boolean acquired=false;
        for(PreviewSession s:new ArrayList<>(sessions.values())){
            if(s.dimension!=mc.thePlayer.dimension){close(s.id);continue;}
            if(s.lease!=null&&!s.lease.valid()){s.invalidate();retireLease(s.lease);s.lease=null;previewFailed(s,"蓝图文件已变化，请在蓝图浏览器重新读取预览");s.active=false;continue;}
            s.active=s.distanceSquared(mc.thePlayer.posX,mc.thePlayer.posY,mc.thePlayer.posZ)<=distance*distance;
            if(!s.active&&s.lease!=null){s.invalidate();retireLease(s.lease);s.lease=null;s.status="展示距离外";}
            if(!acquired&&s.active&&s.lease==null&&!s.failed&&!s.opening&&(s.transform!=null||s.openingAnchor!=null)){
                acquired=true;
                if(s.transform==null)acquire(s,s.openingAnchor[0],s.openingAnchor[1],s.openingAnchor[2]);
                else acquire(s,s.transform.anchor(SpatialTransform.Axis.X),s.transform.anchor(SpatialTransform.Axis.Y),s.transform.anchor(SpatialTransform.Axis.Z));
            }
        }
        preparation.discardObsolete();
        if(System.nanoTime()>=deadline)return;
        List<PreviewSession> list=new ArrayList<>(sessions.values());
        if(!list.isEmpty())java.util.Collections.rotate(list,-Math.floorMod(roundRobin++,list.size()));
        // 需求发现最多消费剩余预算的一半，持续移动或多用途不能饿死已经就绪的外观生成。
        long now=System.nanoTime(),demandDeadline=now+Math.max(0,(deadline-now)/2);
        for(PreviewSession s:list){
            if(System.nanoTime()>=demandDeadline)break;
            if(!s.active||s.failed||s.lease==null||!s.lease.valid())continue;
            List<PreviewPart.Key> demand=demand(s,mc.renderViewEntity==null?mc.thePlayer:mc.renderViewEntity,demandDeadline);
            if(demand==null)break;
            s.demanded=demand;s.retainCompletions(new HashSet<>(demand));
            s.meshes.keySet().retainAll(new HashSet<>(demand));
        }
        preparation.discardObsolete();
        fillPreparation(list,deadline);
        preparation.advance(deadline,()->fillPreparation(list,deadline));
    }
    private void fillPreparation(List<PreviewSession> list,long deadline){
        // 每轮每用途先取一个，再轮转填满有限前瞻；后台可与当前外观生成重叠。
        boolean added;
        do{
            added=false;
            for(PreviewSession s:list){
                if(!preparation.hasRoom()||System.nanoTime()>=deadline)break;
                if(!s.active||s.failed||s.lease==null||!s.lease.valid())continue;
                for(PreviewPart.Key key:s.demanded)if(!s.meshes.containsKey(key)&&preparation.request(s,key)){added=true;break;}
            }
        }while(added&&preparation.hasRoom()&&System.nanoTime()<deadline);
        preparation.dispatch();
    }
    private List<PreviewPart.Key> demand(PreviewSession s,EntityLivingBase eye,long deadline){
        if(s.demandTransform==s.transform&&s.demandX==eye.posX&&s.demandY==eye.posY&&s.demandZ==eye.posZ&&s.demandYaw==eye.rotationYaw&&s.demandPitch==eye.rotationPitch)return s.demanded;
        long[] local=s.transform.inverseCell((long)Math.floor(eye.posX),(long)Math.floor(eye.posY),(long)Math.floor(eye.posZ));
        long px=Math.min((s.sx-1)/PreviewPart.EDGE,Math.max(0,Math.floorDiv(local[0],PreviewPart.EDGE)));
        long py=Math.min((s.sy-1)/PreviewPart.EDGE,Math.max(0,Math.floorDiv(local[1],PreviewPart.EDGE)));
        long pz=Math.min((s.sz-1)/PreviewPart.EDGE,Math.max(0,Math.floorDiv(local[2],PreviewPart.EDGE)));
        List<ScoredPart> candidates=new ArrayList<>();
        net.minecraft.util.Vec3 look=eye.getLook(1);
        // 小邻域不断跟随相机；有界驻留，准备优先相机附近与面朝方向。
        for(long x=Math.max(0,px-3);x<=Math.min((s.sx-1)/PreviewPart.EDGE,px+3);x++)
            for(long y=Math.max(0,py-3);y<=Math.min((s.sy-1)/PreviewPart.EDGE,py+3);y++)
                for(long z=Math.max(0,pz-3);z<=Math.min((s.sz-1)/PreviewPart.EDGE,pz+3);z++){
                    if(System.nanoTime()>=deadline)return null;
                    PreviewPart.Key key=new PreviewPart.Key(x,y,z);
                    double[] center=s.transform.point(x*PreviewPart.EDGE+2,y*PreviewPart.EDGE+2,z*PreviewPart.EDGE+2);
                    double dx=center[0]-eye.posX,dy=center[1]-eye.posY,dz=center[2]-eye.posZ;
                    double score=dx*dx+dy*dy+dz*dz+(dx*look.xCoord+dy*look.yCoord+dz*look.zCoord<0?4096:0);
                    candidates.add(new ScoredPart(key,score));
                }
        candidates.sort(Comparator.comparingDouble(part->part.score));
        List<PreviewPart.Key> keys=new ArrayList<>();
        for(int i=0;i<Math.min(128,candidates.size());i++)keys.add(candidates.get(i).key);
        if(System.nanoTime()>=deadline)return null;
        s.demandTransform=s.transform;s.demandX=eye.posX;s.demandY=eye.posY;s.demandZ=eye.posZ;s.demandYaw=eye.rotationYaw;s.demandPitch=eye.rotationPitch;
        return keys;
    }
    private static final class ScoredPart {
        final PreviewPart.Key key;final double score;
        ScoredPart(PreviewPart.Key key,double score){this.key=key;this.score=score;}
    }
    @SubscribeEvent public void render(RenderWorldLastEvent event){
        EntityLivingBase eye=Minecraft.getMinecraft().renderViewEntity;if(eye==null)return;
        double t=event.partialTicks;
        if(toolController!=null&&Minecraft.getMinecraft().thePlayer!=null){
            net.minecraft.item.ItemStack held=Minecraft.getMinecraft().thePlayer.getHeldItem();
            if(held!=null&&held.getItem()==club.heiqi.qz_architect.platform.forge.ArchitectTools.CAPTURE){
                ToolController.Selection selection=toolController.previewSelection();
                backend.selection(selection.first,selection.second,eye.lastTickPosX+(eye.posX-eye.lastTickPosX)*t,
                    eye.lastTickPosY+(eye.posY-eye.lastTickPosY)*t,eye.lastTickPosZ+(eye.posZ-eye.lastTickPosZ)*t);
            }
        }
        backend.render(sessions.values(),eye.lastTickPosX+(eye.posX-eye.lastTickPosX)*t,
            eye.lastTickPosY+(eye.posY-eye.lastTickPosY)*t,eye.lastTickPosZ+(eye.posZ-eye.lastTickPosZ)*t);
    }
    public String inspect(int id){PreviewSession s=session(id);return s.id+" "+s.status+" mode="+s.mode+" opacity="+s.opacity+"，"+preparation.inspect();}
    private void retireLease(SharedContentAccess.Lease lease){retiringLeases.addLast(lease);retiringLeaseCount++;submitLeaseClosures();}
    private void submitLeaseClosures(){
        if(closingLeases||retiringLeases.isEmpty())return;
        List<SharedContentAccess.Lease> closing=new ArrayList<>(retiringLeases);
        try{worker.execute(()->{try{for(SharedContentAccess.Lease lease:closing)closeLeaseNow(lease);}
            finally{post(()->{retiringLeaseCount-=closing.size();closingLeases=false;submitLeaseClosures();});}});
            closingLeases=true;retiringLeases.clear();}
        catch(RejectedExecutionException error){/* 保留所有权，下轮优先重试；关闭回执归还前不再取得新租约。 */}
    }
    private static void closeLeaseNow(SharedContentAccess.Lease lease){try{lease.close();}catch(IOException|RuntimeException e){org.apache.logging.log4j.LogManager.getLogger("Qz-Architect").error("关闭蓝图读取失败",e);}}
    static void tell(String text){if(Minecraft.getMinecraft().thePlayer!=null)Minecraft.getMinecraft().thePlayer.addChatMessage(new ChatComponentText(text));}
}
