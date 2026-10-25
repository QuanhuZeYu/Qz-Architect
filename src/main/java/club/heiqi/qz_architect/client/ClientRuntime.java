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
    private club.heiqi.qz_architect.client.network.InstanceClient instances;
    public void attachNetwork(club.heiqi.qz_architect.platform.forge.network.InstanceNetwork network) {
        instances = new club.heiqi.qz_architect.client.network.InstanceClient(network, returned::add);
        instances.subscribeChanged(()->worldDirty=true);
    }
    public club.heiqi.qz_architect.client.network.InstanceClient instances() { return instances; }
    private club.heiqi.qz_architect.client.network.ToolClient toolClient;
    private ToolController toolController;
    public void attachToolNetwork(club.heiqi.qz_architect.platform.forge.network.ToolNetwork network){
        toolClient=new club.heiqi.qz_architect.client.network.ToolClient(network,task->{
            if(!networkMessages.offer(task))throw new IllegalStateException("工具回复队列已满");
        });
        toolController=new ToolController(this);
    }
    public club.heiqi.qz_architect.client.network.ToolClient tools(){return toolClient;}
    public ToolController toolController(){return toolController;}
    private volatile club.heiqi.qz_architect.client.network.ContentClient contentClient;
    private final Path contentRoot;
    private final LocalCards localCards;
    private final Map<java.util.UUID,club.heiqi.qz_architect.platform.forge.network.ContentMessage> transfers=new LinkedHashMap<>();
    private final java.util.Set<java.util.UUID> manualTransfers=new java.util.LinkedHashSet<>();
    public java.util.UUID uploadCard(Path file){return manual(contents().upload(file));}
    public java.util.UUID downloadCard(club.heiqi.qz_architect.core.library.BlueprintIdentity identity){return manual(contents().download(identity));}
    private java.util.UUID manual(java.util.UUID token){
        manualTransfers.add(token);if(manualTransfers.size()>64)manualTransfers.remove(manualTransfers.iterator().next());return token;
    }
    public boolean manualTransfer(java.util.UUID token){return manualTransfers.contains(token);}
    public void releaseManualTransfer(java.util.UUID token){
        requireManual(token);contents().release(token);manualTransfers.remove(token);transfers.remove(token);
    }
    public void retryManualTransfer(java.util.UUID token){requireManual(token);contents().retry(token);}
    private void requireManual(java.util.UUID token){if(!manualTransfers.contains(token))throw new IllegalArgumentException("该用途属于世界预览，不能在传输页取消");}
    public LocalCards localCards(){return localCards;}
    public List<club.heiqi.qz_architect.platform.forge.network.ContentMessage> transferStates(){return java.util.Collections.unmodifiableList(new ArrayList<>(transfers.values()));}
    private final ArrayBlockingQueue<Runnable> networkMessages = new ArrayBlockingQueue<>(128);
    private boolean waitingContentConnection, contentConnectionReady;
    private final Map<java.util.UUID,InstancePreview> instancePreviews=new LinkedHashMap<>();
    private final Map<java.util.UUID,club.heiqi.qz_architect.client.network.InstanceClient.Subscription> worldObservations=new LinkedHashMap<>();
    private final Map<java.util.UUID,PreviewOverride> previewOverrides=new LinkedHashMap<>();
    private boolean worldDirty=true;
    private int worldDimension=Integer.MIN_VALUE;
    private long worldX=Long.MIN_VALUE,worldY,worldZ;
    private static final class PreviewOverride {
        final SpatialTransform transform;final club.heiqi.qz_architect.core.instance.InstanceFacts.Display display;final float opacity;
        PreviewOverride(SpatialTransform transform,club.heiqi.qz_architect.core.instance.InstanceFacts.Display display,float opacity){this.transform=transform;this.display=display;this.opacity=opacity;}
    }
    private static final class InstancePreview {
        club.heiqi.qz_architect.core.instance.InstanceFacts facts;
        SpatialTransform transform;
        club.heiqi.qz_architect.core.instance.InstanceFacts.Display display;
        float opacity; java.util.UUID token; Integer session; Path source; boolean failed;
        InstancePreview(club.heiqi.qz_architect.core.instance.InstanceFacts facts){this.facts=facts;}
    }
    public void attachContentNetwork(club.heiqi.qz_architect.platform.forge.network.ContentNetwork network) throws IOException {
        contentClient = new club.heiqi.qz_architect.client.network.ContentClient(
            network, contentRoot, worker, returned::add, request -> networkMessages.offer(request));
        contentClient.listener(message -> {
            if(message.token!=null){
                transfers.put(message.token,message);
                if(transfers.size()>64)transfers.remove(transfers.keySet().iterator().next());
            }
            if(message.state==club.heiqi.qz_architect.core.transfer.TransferReceiver.State.FAILED)tell("本体取得失败："+message.reason);
        }, (token,path) -> {
            for(InstancePreview view:new ArrayList<>(instancePreviews.values())) {
                if(token.equals(view.token)){view.source=path;updateInstancePreview(view);break;}
            }
        });
    }
    public club.heiqi.qz_architect.client.network.ContentClient contents() { return contentClient; }
    /** 面板只覆盖自己的本地试调；正式用途始终由目录和可见范围维护。 */
    public void showInstancePreview(club.heiqi.qz_architect.core.instance.InstanceFacts facts, SpatialTransform transform,
        club.heiqi.qz_architect.core.instance.InstanceFacts.Display display, float opacity) {
        if(!Float.isFinite(opacity)||opacity<0||opacity>1)throw new IllegalArgumentException("非法预览透明度");
        PreviewOverride prior=previewOverrides.get(facts.id);
        if(prior!=null&&sameTransform(prior.transform,transform)&&prior.display==display&&prior.opacity==opacity)return;
        previewOverrides.put(facts.id,new PreviewOverride(java.util.Objects.requireNonNull(transform),java.util.Objects.requireNonNull(display),opacity));worldDirty=true;
    }
    public void hideInstancePreview(java.util.UUID id) {if(previewOverrides.remove(id)!=null)worldDirty=true;}
    private static boolean sameTransform(SpatialTransform a,SpatialTransform b){
        if(a==b)return true;if(a==null||b==null||!java.util.Arrays.equals(a.basis(),b.basis()))return false;
        for(SpatialTransform.Axis axis:SpatialTransform.Axis.values())if(a.anchor(axis)!=b.anchor(axis))return false;return true;
    }
    private void releaseInstancePreview(java.util.UUID id) {
        InstancePreview view=instancePreviews.remove(id);if(view==null)return;
        try{if(view.token!=null&&contentClient!=null)contentClient.release(view.token);}
        catch(RuntimeException e){org.apache.logging.log4j.LogManager.getLogger("Qz-Architect").error("释放预览传输用途失败",e);}
        finally{if(view.session!=null)close(view.session);}
    }
    private void clearWorldPreviews(){
        for(java.util.UUID id:new ArrayList<>(instancePreviews.keySet()))releaseInstancePreview(id);
        for(club.heiqi.qz_architect.client.network.InstanceClient.Subscription demand:new ArrayList<>(worldObservations.values()))demand.close();
        worldObservations.clear();previewOverrides.clear();worldDimension=Integer.MIN_VALUE;worldDirty=true;
    }
    private void reconcileWorldPreviews(Minecraft mc){
        if(mc.theWorld==null||mc.thePlayer==null||instances==null||!instances.ready()){if(!worldObservations.isEmpty()||!instancePreviews.isEmpty())clearWorldPreviews();return;}
        int dimension=mc.thePlayer.dimension;
        if(worldDimension!=dimension){clearWorldPreviews();worldDimension=dimension;}
        long x=(long)Math.floor(mc.thePlayer.posX),y=(long)Math.floor(mc.thePlayer.posY),z=(long)Math.floor(mc.thePlayer.posZ);
        if(x!=worldX||y!=worldY||z!=worldZ){worldX=x;worldY=y;worldZ=z;worldDirty=true;}
        if(!worldDirty)return;worldDirty=false;
        // 未完成目录不能裁决移除；保留已经授权的用途，完整快照安装后再更新。
        if(instances.directoryUpdating())return;
        Map<java.util.UUID,club.heiqi.qz_architect.core.instance.InstanceWireCodec.Row> directory=instances.directory();
        for(java.util.UUID id:new ArrayList<>(worldObservations.keySet())){
            club.heiqi.qz_architect.core.instance.InstanceWireCodec.Row row=directory.get(id);
            if(row==null||row.dimension!=dimension){worldObservations.remove(id).close();previewOverrides.remove(id);releaseInstancePreview(id);}
        }
        // 目录没有包围框，先取得当前维度的轻量详情；仅范围内用途取得本体。每轮发现受等待槽限制。
        int discovered=0;
        for(club.heiqi.qz_architect.core.instance.InstanceWireCodec.Row row:directory.values())if(row.dimension==dimension&&!worldObservations.containsKey(row.id)){
            if(discovered>=16||instances.pending().size()>=club.heiqi.qz_architect.client.network.InstanceClient.MAX_PENDING){worldDirty=true;break;}
            worldObservations.put(row.id,instances.observeWorld(row.id));discovered++;
        }
        // 先释放离域实例再补位，保留仍可见用途；发现顺序稳定，避免每次事实刷新轮换已有16个用途。
        for(InstancePreview existing:new ArrayList<>(instancePreviews.values())){
            club.heiqi.qz_architect.core.instance.InstanceWireCodec.Detail detail=instances.detail(existing.facts.id);if(detail==null)continue;
            PreviewOverride local=previewOverrides.get(existing.facts.id);SpatialTransform transform=local==null?detail.facts.transform:local.transform;
            if(!detail.facts.contentAvailable()||PreviewSession.distanceSquared(transform,detail.facts.sizeX,detail.facts.sizeY,detail.facts.sizeZ,mc.thePlayer.posX,mc.thePlayer.posY,mc.thePlayer.posZ)>distance*distance)releaseInstancePreview(existing.facts.id);
        }
        java.util.Set<java.util.UUID> visible=new java.util.LinkedHashSet<>();
        for(java.util.UUID id:worldObservations.keySet()){
            club.heiqi.qz_architect.core.instance.InstanceWireCodec.Detail detail=instances.detail(id);
            if(detail==null)continue;
            club.heiqi.qz_architect.core.instance.InstanceFacts facts=detail.facts;
            if(!facts.contentAvailable())continue;
            PreviewOverride local=previewOverrides.get(id);SpatialTransform transform=local==null?facts.transform:local.transform;
            if(PreviewSession.distanceSquared(transform,facts.sizeX,facts.sizeY,facts.sizeZ,mc.thePlayer.posX,mc.thePlayer.posY,mc.thePlayer.posZ)>distance*distance)continue;
            visible.add(id);InstancePreview view=instancePreviews.get(id);
            if(view!=null&&!view.facts.content.equals(facts.content)){releaseInstancePreview(id);view=null;}
            if(view==null){if(sessions.size()>=16)continue;view=new InstancePreview(facts);instancePreviews.put(id,view);}
            view.facts=facts;view.transform=transform;view.display=local==null?facts.display:local.display;view.opacity=local==null?facts.opacity:local.opacity;
            requestInstanceBody(view);updateInstancePreview(view);
        }
        for(java.util.UUID id:new ArrayList<>(instancePreviews.keySet()))if(!visible.contains(id)){releaseInstancePreview(id);worldDirty=true;}
    }
    public void retryInstancePreview(java.util.UUID id){
        if(instances!=null)instances.retryWorld(id);InstancePreview view=instancePreviews.get(id);if(view==null){worldDirty=true;return;}
        view.failed=false;if(view.source==null&&view.token!=null&&contentClient!=null)contentClient.retry(view.token);
        if(completionRead!=null&&completionRead.session.instance.equals(id))cancelCompletionRead();
        PreviewSession session=view.session==null?null:sessions.get(view.session);if(session!=null){session.failed=false;session.pending.clear();session.completionFailed.clear();if(session.lease==null&&!session.opening&&session.source!=null)acquire(session,0,0,0);}
        worldDirty=true;
    }
    private void requestInstanceBody(InstancePreview view) {
        if(!contentConnectionReady||contentClient==null||view.token!=null||view.failed)return;
        try{view.token=contentClient.download(view.facts.content);}
        catch(IllegalStateException e){view.failed=true;tell("无法取得预览本体："+e.getMessage());}
    }
    private void updateInstancePreview(InstancePreview view) {
        if(instancePreviews.get(view.facts.id)!=view)return;
        PreviewSession s=view.session==null?null:sessions.get(view.session);
        if(s==null){
            if(sessions.size()>=16){view.failed=true;tell("预览会话已满");return;}
            s=new PreviewSession(++nextId,view.facts.dimension);s.source=view.source;
            s.expectedContent=view.facts.content;s.sx=view.facts.sizeX;s.sy=view.facts.sizeY;s.sz=view.facts.sizeZ;
            sessions.put(s.id,s);view.session=s.id;
        }
        PreviewSession.Mode mode=view.display==club.heiqi.qz_architect.core.instance.InstanceFacts.Display.TERRAIN?PreviewSession.Mode.TERRAIN:PreviewSession.Mode.BLOCKS;
        boolean modeChanged=s.mode!=mode,transformChanged=!sameTransform(s.transform,view.transform);
        if(transformChanged){s.transform=view.transform;s.transformChanged();}
        s.mode=mode;s.opacity=view.opacity;s.source=view.source;s.instance=view.facts.id;
        s.completionFacts(view.facts.round,view.facts.resultRevision);if(modeChanged)s.invalidate();
        if(s.source!=null&&s.lease==null&&!s.opening&&!s.failed)acquire(s,0,0,0);
    }
    private final SharedContentAccess content;
    private final ThreadPoolExecutor worker;
    private final ConcurrentLinkedQueue<Runnable> returned=new ConcurrentLinkedQueue<>();
    private final Map<Integer,PreviewSession> sessions=new LinkedHashMap<>();
    private final PreviewPlanner planner=new PreviewPlanner();
    private final PreviewBackend backend=new PreviewBackend();
    private final IResourceManagerReloadListener reload=manager->returned.add(()->{for(PreviewSession s:sessions.values())s.invalidate();});
    private final ReactiveDomain uiDomain=ReactiveDomain.direct();
    private final ConcurrentLinkedQueue<Runnable> uiActions=new ConcurrentLinkedQueue<>();
    public ReactiveDomain uiDomain(){return uiDomain;}
    /** 延后切页，保持原开页资格核验，并让输入事件先完成自身结算。 */
    public void enqueueUi(Runnable action){uiActions.add(action);}
    private int nextId,roundRobin;
    private boolean preparing, cacheClearPending;
    private PendingBuilder pendingBuilder;
    private CompletionRead completionRead;
    private static final class CompletionRead {
        final PreviewSession session;final PreviewPart.Key key;final java.util.UUID round;final long revision;
        final List<club.heiqi.qz_architect.core.instance.PreviewCompletions.Row> rows=new ArrayList<>();
        java.util.UUID request;long cursor;
        CompletionRead(PreviewSession session,PreviewPart.Key key){this.session=session;this.key=key;round=session.round;revision=session.resultRevision;}
    }
    private double distance=96;
    private long budgetNanos=2_000_000;
    public final Path imports;
    public ClientRuntime(Path directory) throws IOException {
        Files.createDirectories(directory);imports=directory.resolve("imports");Files.createDirectories(imports);
        content=new SharedContentAccess(directory.resolve("library"));
        contentRoot=directory.resolve("content");
        worker=new ThreadPoolExecutor(1,1,0,TimeUnit.MILLISECONDS,new ArrayBlockingQueue<>(16),r->{
            Thread t=new Thread(r,"Qz-Architect preview reader");t.setDaemon(true);return t;}) {
            @Override protected void afterExecute(Runnable task, Throwable failure) {
                super.afterExecute(task, failure);
                club.heiqi.qz_architect.client.network.ContentClient current=contentClient;
                if(current!=null)current.finishCloseOnWorker();
            }
        };
        localCards=new LocalCards(contentRoot.resolve("cards"),worker,returned::add);
        ((IReloadableResourceManager)Minecraft.getMinecraft().getResourceManager()).registerReloadListener(reload);
        MinecraftForge.EVENT_BUS.register(this);FMLCommonHandler.instance().bus().register(this);
    }
    public int open(Path file){
        Minecraft mc=Minecraft.getMinecraft();if(mc.theWorld==null||mc.thePlayer==null)throw new IllegalStateException("需要进入客户端世界");
        if(sessions.size()>=16)throw new IllegalStateException("开发会话上限16，请先关闭会话");
        PreviewSession s=new PreviewSession(++nextId,mc.thePlayer.dimension);s.source=file.toAbsolutePath().normalize();sessions.put(s.id,s);
        long x=(long)Math.floor(mc.thePlayer.posX),y=(long)Math.floor(mc.thePlayer.posY),z=(long)Math.floor(mc.thePlayer.posZ);
        acquire(s,x,y,z);return s.id;
    }
    private void acquire(PreviewSession s,long x,long y,long z){
        if(s.opening)return;s.opening=true;Path acquiredSource=s.source;
        try{worker.execute(()->{
            SharedContentAccess.Lease lease=null;
            try{lease=content.importCard(acquiredSource);long[] size=lease.read(r->new long[]{r.sizeX(),r.sizeY(),r.sizeZ()});
                if(s.expectedContent!=null&&(!s.expectedContent.equals(lease.identity())
                    ||size[0]!=s.sx||size[1]!=s.sy||size[2]!=s.sz))throw new IOException("本体身份或尺寸与实例事实不一致");
                SharedContentAccess.Lease result=lease;lease=null;
                returned.add(()->{s.opening=false;
                    // 文件取得不依赖外观代次：mode/reload期间取得成功仍归属同一用途。
                    if(s.closed||sessions.get(s.id)!=s||!acquiredSource.equals(s.source)){closeLease(result);return;}
                    if(!result.valid()){closeLease(result);s.failed=true;s.status="取得期间文件变化，请重新打开";tell("预览 "+s.id+" "+s.status);return;}
                    if(s.transform==null)s.opened(result,size,x,y,z);else{s.lease=result;s.status="局部准备中";}
                    tell("预览 "+s.id+"："+result.identity()+"，范围 "+size[0]+"×"+size[1]+"×"+size[2]);});
            }catch(Exception e){String reason=e.getMessage();org.apache.logging.log4j.LogManager.getLogger("Qz-Architect").error("预览本体打开失败 session="+s.id+" source="+acquiredSource,e);returned.add(()->{s.opening=false;if(!s.closed){s.failed=true;s.status="失败："+reason;tell("预览 "+s.id+" "+s.status);}});
            }finally{if(lease!=null)closeLease(lease);}
        });}catch(RejectedExecutionException e){s.opening=false;s.failed=true;s.status="准备队列已满，请稍后重新打开";tell("预览 "+s.id+" "+s.status);}
    }
    public PreviewSession session(int id){PreviewSession s=sessions.get(id);if(s==null)throw new IllegalArgumentException("不存在的预览会话");return s;}
    public void close(int id){worldDirty=true;PreviewSession s=sessions.remove(id);if(s!=null){if(completionRead!=null&&completionRead.session==s)cancelCompletionRead();try{s.release();}catch(IOException e){tell("释放预览失败："+e.getMessage());}}
        if(sessions.isEmpty()){cacheClearPending=true;submitCacheClear();}
    }
    private void closeAll(){for(Integer id:new ArrayList<>(sessions.keySet()))close(id);
        if(pendingBuilder!=null){pendingBuilder=null;preparing=false;}
    }
    private void submitCacheClear(){
        if(!cacheClearPending)return;
        try{worker.execute(planner::clear);cacheClearPending=false;}
        catch(RejectedExecutionException e){/* 保留需求，下个客户端帧重试，不在客户端线程触碰后台缓存。 */}
    }
    public void configureDistance(double value){if(!Double.isFinite(value)||value<=0||value>512)throw new IllegalArgumentException("展示距离需在(0,512]内");distance=value;worldDirty=true;}
    public void configureBudget(double ms){if(!Double.isFinite(ms)||ms<=0||ms>50)throw new IllegalArgumentException("准备预算需在(0,50]毫秒内");budgetNanos=(long)(ms*1_000_000);}
    @SubscribeEvent public void connected(FMLNetworkEvent.ClientConnectedToServerEvent event) {
        returned.add(() -> { if (instances != null) instances.connected(); if(toolClient!=null)toolClient.connected(); waitingContentConnection=true; });
    }
    @SubscribeEvent public void disconnect(FMLNetworkEvent.ClientDisconnectionFromServerEvent event){
        returned.add(() -> { if (instances != null) instances.disconnected(); waitingContentConnection=false;
            contentConnectionReady=false;
            if(toolClient!=null)toolClient.disconnected();
            transfers.clear();manualTransfers.clear();
            if(toolController!=null)toolController.disconnected();
            if(contentClient!=null)contentClient.disconnected();
            clearWorldPreviews();
            networkMessages.clear(); closeAll(); });
    }
    @SubscribeEvent public void tick(TickEvent.ClientTickEvent event){
        if(event.phase!=TickEvent.Phase.END)return;
        // 切屏位于状态域外：旧页 close 的顶层清理必须完成，才能同步 initGui 取得下一页原生输入桥。
        // 只消费本轮起点已有的动作，切页或状态回调追加的动作留到下一 tick。
        for(int count=uiActions.size();count>0;count--){Runnable action=uiActions.poll();if(action!=null)action.run();}
        uiDomain.execute(this::advanceClient);
    }
    private void advanceClient(){
        long deadline=System.nanoTime()+budgetNanos;submitCacheClear();content.pollChanges(deadline,32);Runnable next;
        while(System.nanoTime()<deadline&&(next=returned.poll())!=null)next.run();
        for(int n=0;n<32&&(next=networkMessages.poll())!=null;n++){
            try{next.run();}catch(RuntimeException e){org.apache.logging.log4j.LogManager.getLogger("Qz-Architect").error("内容网络回复处理失败",e);}
        }
        Minecraft mc=Minecraft.getMinecraft();
        if(waitingContentConnection&&mc.thePlayer!=null&&contentClient!=null){
            waitingContentConnection=false;contentClient.connected(mc.thePlayer.getUniqueID());contentConnectionReady=true;
        }
        reconcileWorldPreviews(mc);
        for(InstancePreview view:instancePreviews.values())requestInstanceBody(view);
        if(contentClient!=null)contentClient.pump();
        if(toolClient!=null&&mc.thePlayer!=null)toolClient.pump();
        if(toolController!=null)toolController.tick();
        if(mc.theWorld==null||mc.thePlayer==null){clearWorldPreviews();if(!sessions.isEmpty())closeAll();return;}
        for(PreviewSession s:new ArrayList<>(sessions.values())){
            if(s.dimension!=mc.thePlayer.dimension){close(s.id);continue;}
            if(s.lease!=null&&!s.lease.valid()){s.invalidate();closeLease(s.lease);s.lease=null;s.failed=true;s.status="文件变化，请重新打开";s.active=false;continue;}
            s.active=s.distanceSquared(mc.thePlayer.posX,mc.thePlayer.posY,mc.thePlayer.posZ)<=distance*distance;
            if(!s.active&&s.lease!=null){s.invalidate();closeLease(s.lease);s.lease=null;s.status="展示距离外";}
            if(s.active&&s.lease==null&&s.transform!=null&&s.status.equals("展示距离外"))
                acquire(s,s.transform.anchor(SpatialTransform.Axis.X),s.transform.anchor(SpatialTransform.Axis.Y),s.transform.anchor(SpatialTransform.Axis.Z));
        }
        advanceCompletionRead();
        advanceBuilder(deadline);
        if(preparing||System.nanoTime()>=deadline)return;
        List<PreviewSession> list=new ArrayList<>(sessions.values());
        for(int i=0;i<list.size();i++){
            PreviewSession s=list.get(Math.floorMod(roundRobin++,list.size()));
            if(!s.active||s.failed||s.lease==null||!s.lease.valid())continue;
            List<PreviewPart.Key> demand=demand(s,mc.renderViewEntity==null?mc.thePlayer:mc.renderViewEntity,deadline);
            if(demand==null)return;
            s.demanded=demand;s.retainCompletions(new HashSet<>(demand));
            s.meshes.keySet().retainAll(new HashSet<>(demand));
            for(PreviewPart.Key key:demand)if(!s.meshes.containsKey(key)&&!s.pending.contains(key)){
                schedule(s,key);return;
            }
        }
    }
    private void cancelCompletionRead(){CompletionRead read=completionRead;completionRead=null;if(read!=null&&read.request!=null&&instances!=null)instances.detachPreviewCompletions(read.request);}
    private boolean completionCurrent(CompletionRead read){PreviewSession s=read.session;return !s.closed&&s.active&&s.mode==PreviewSession.Mode.BLOCKS&&s.demanded.contains(read.key)&&java.util.Objects.equals(s.round,read.round)&&s.resultRevision==read.revision;}
    private void advanceCompletionRead(){
        if(instances==null||!instances.ready()){cancelCompletionRead();return;}
        if(completionRead!=null&&!completionCurrent(completionRead))cancelCompletionRead();
        if(completionRead==null){
            outer:for(PreviewSession session:sessions.values())if(session.active&&session.instance!=null&&session.mode==PreviewSession.Mode.BLOCKS&&session.round!=null){
                club.heiqi.qz_architect.core.instance.InstanceWireCodec.Detail detail=instances.detail(session.instance);
                if(detail==null||detail.facts.scan!=club.heiqi.qz_architect.core.instance.InstanceFacts.Scan.COMPLETE)continue;
                for(PreviewPart.Key key:session.demanded)if(!session.completionReady.contains(key)&&!session.completionFailed.contains(key)){completionRead=new CompletionRead(session,key);break outer;}
            }
        }
        CompletionRead read=completionRead;if(read==null||read.request!=null||instances.pending().size()>=club.heiqi.qz_architect.client.network.InstanceClient.MAX_PENDING)return;
        try{read.request=instances.previewCompletions(read.session.instance,read.round,read.revision,read.key.x,read.key.y,read.key.z,read.cursor,page->{
            if(completionRead!=read||!completionCurrent(read))return;read.request=null;
            if(page.availability!=club.heiqi.qz_architect.core.instance.ScanResults.Availability.READY||!java.util.Objects.equals(page.round,read.round)||page.revision!=read.revision){
                read.session.completionFailed.add(read.key);read.session.status="完成隐藏等待重试："+page.message;completionRead=null;return;
            }
            if(read.rows.size()+page.rows.size()>128){read.session.completionFailed.add(read.key);read.session.status="局部完成隐藏超出展示预算，请缩小可见内容后重试";completionRead=null;return;}
            read.rows.addAll(page.rows);
            if(page.nextCursor==0){read.session.replaceCompleted(read.key,read.rows);completionRead=null;}
            else if(page.nextCursor==read.cursor){read.session.completionFailed.add(read.key);read.session.status="局部完成游标没有推进";completionRead=null;}
            else read.cursor=page.nextCursor;
        });}catch(RuntimeException e){read.session.completionFailed.add(read.key);read.session.status="完成隐藏读取失败："+e.getMessage();completionRead=null;org.apache.logging.log4j.LogManager.getLogger("Qz-Architect").error("局部完成用途失败 instance="+read.session.instance,e);}
    }
    private List<PreviewPart.Key> demand(PreviewSession s,EntityLivingBase eye,long deadline){
        if(s.demandTransform==s.transform&&s.demandX==eye.posX&&s.demandY==eye.posY&&s.demandZ==eye.posZ&&s.demandYaw==eye.rotationYaw&&s.demandPitch==eye.rotationPitch)return s.demanded;
        long[] local=s.transform.inverseCell((long)Math.floor(eye.posX),(long)Math.floor(eye.posY),(long)Math.floor(eye.posZ));
        long px=Math.min((s.sx-1)/PreviewPart.EDGE,Math.max(0,Math.floorDiv(local[0],PreviewPart.EDGE)));
        long py=Math.min((s.sy-1)/PreviewPart.EDGE,Math.max(0,Math.floorDiv(local[1],PreviewPart.EDGE)));
        long pz=Math.min((s.sz-1)/PreviewPart.EDGE,Math.max(0,Math.floorDiv(local[2],PreviewPart.EDGE)));
        List<PreviewPart.Key> keys=new ArrayList<>();
        // 小邻域不断跟随相机；有界驻留，准备优先相机附近与面朝方向。
        for(long x=Math.max(0,px-3);x<=Math.min((s.sx-1)/PreviewPart.EDGE,px+3);x++)
            for(long y=Math.max(0,py-3);y<=Math.min((s.sy-1)/PreviewPart.EDGE,py+3);y++)
                for(long z=Math.max(0,pz-3);z<=Math.min((s.sz-1)/PreviewPart.EDGE,pz+3);z++){
                    if(System.nanoTime()>=deadline)return null;
                    keys.add(new PreviewPart.Key(x,y,z));
                }
        net.minecraft.util.Vec3 look=eye.getLook(1);
        keys.sort(Comparator.comparingDouble(k->{double[] p=s.transform.point(k.x*PreviewPart.EDGE+2,k.y*PreviewPart.EDGE+2,k.z*PreviewPart.EDGE+2);
            double x=p[0]-eye.posX,y=p[1]-eye.posY,z=p[2]-eye.posZ;double d=x*x+y*y+z*z;
            return d+(x*look.xCoord+y*look.yCoord+z*look.zCoord<0?4096:0);}));
        if(System.nanoTime()>=deadline)return null;
        s.demandTransform=s.transform;s.demandX=eye.posX;s.demandY=eye.posY;s.demandZ=eye.posZ;s.demandYaw=eye.rotationYaw;s.demandPitch=eye.rotationPitch;
        if(keys.size()>128)return new ArrayList<>(keys.subList(0,128));return keys;
    }
    private void schedule(PreviewSession s,PreviewPart.Key key){
        preparing=true;s.pending.add(key);long generation=s.generation,transformRevision=s.transformRevision;SharedContentAccess.Lease lease=s.lease;
        try{worker.execute(()->{try{PreviewPart part=planner.prepare(lease,key);returned.add(()->{
            if(s.closed||generation!=s.generation||transformRevision!=s.transformRevision||lease!=s.lease||!lease.valid()){s.pending.remove(key);preparing=false;return;}
            pendingBuilder=new PendingBuilder(s,key,generation,transformRevision,lease,backend.begin(part,s));
        });}catch(Exception e){String reason=e.getMessage();org.apache.logging.log4j.LogManager.getLogger("Qz-Architect").error("预览局部读取失败 session="+s.id+" part="+key,e);returned.add(()->{s.pending.remove(key);preparing=false;if(!s.closed&&generation==s.generation){s.failed=true;s.status="失败："+reason;tell(s.status);}});}});}
        catch(RejectedExecutionException e){preparing=false;s.pending.remove(key);s.status="准备队列已满，等待下一帧";tell("预览 "+s.id+" "+s.status);}
    }
    private void advanceBuilder(long deadline){
        PendingBuilder pending=pendingBuilder;if(pending==null)return;
        PreviewSession s=pending.session;
        if(s.closed||!s.active||pending.generation!=s.generation||pending.transformRevision!=s.transformRevision||pending.lease!=s.lease||!pending.lease.valid()){
            s.pending.remove(pending.key);pendingBuilder=null;preparing=false;return;
        }
        try{
            if(!pending.builder.advance(deadline))return;
            PreviewBackend.Mesh mesh=pending.builder.finish();s.meshes.put(pending.key,mesh);
            s.status="已准备 "+s.meshes.size()+" 个局部";
            if(!mesh.reasons.isEmpty()&&!s.reportedReasons.containsAll(mesh.reasons.keySet())){
                s.reportedReasons.addAll(mesh.reasons.keySet());tell("预览 "+s.id+" 占位："+mesh.reasons);
            }
        }catch(RuntimeException e){org.apache.logging.log4j.LogManager.getLogger("Qz-Architect").error("预览外观准备失败 session="+s.id+" part="+pending.key,e);s.failed=true;s.status="外观准备失败："+e.getMessage();tell("预览 "+s.id+" "+s.status);}
        s.pending.remove(pending.key);pendingBuilder=null;preparing=false;
    }
    private static final class PendingBuilder {
        final PreviewSession session;final PreviewPart.Key key;final long generation,transformRevision;
        final SharedContentAccess.Lease lease;final PreviewBackend.Builder builder;
        PendingBuilder(PreviewSession session,PreviewPart.Key key,long generation,long transformRevision,SharedContentAccess.Lease lease,PreviewBackend.Builder builder){
            this.session=session;this.key=key;this.generation=generation;this.transformRevision=transformRevision;this.lease=lease;this.builder=builder;
        }
    }
    @SubscribeEvent public void render(RenderWorldLastEvent event){
        EntityLivingBase eye=Minecraft.getMinecraft().renderViewEntity;if(eye==null)return;
        double t=event.partialTicks;
        if(toolController!=null&&Minecraft.getMinecraft().thePlayer!=null){
            net.minecraft.item.ItemStack held=Minecraft.getMinecraft().thePlayer.getHeldItem();
            if(held!=null&&held.getItem()==club.heiqi.qz_architect.platform.forge.ArchitectTools.SELECTION){
                ToolController.Selection selection=toolController.previewSelection();
                backend.selection(selection.first,selection.second,eye.lastTickPosX+(eye.posX-eye.lastTickPosX)*t,
                    eye.lastTickPosY+(eye.posY-eye.lastTickPosY)*t,eye.lastTickPosZ+(eye.posZ-eye.lastTickPosZ)*t);
            }
        }
        backend.render(sessions.values(),eye.lastTickPosX+(eye.posX-eye.lastTickPosX)*t,
            eye.lastTickPosY+(eye.posY-eye.lastTickPosY)*t,eye.lastTickPosZ+(eye.posZ-eye.lastTickPosZ)*t);
    }
    public String inspect(int id){PreviewSession s=session(id);return s.id+" "+s.status+" mode="+s.mode+" opacity="+s.opacity;}
    private static void closeLease(SharedContentAccess.Lease lease){try{lease.close();}catch(IOException e){org.apache.logging.log4j.LogManager.getLogger("Qz-Architect").error("关闭蓝图读取失败",e);}}
    static void tell(String text){if(Minecraft.getMinecraft().thePlayer!=null)Minecraft.getMinecraft().thePlayer.addChatMessage(new ChatComponentText(text));}
}
