package club.heiqi.qz_architect.platform.forge.instance;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;
import net.minecraft.entity.player.EntityPlayerMP;
import club.heiqi.qz_architect.core.instance.Adjustment;
import club.heiqi.qz_architect.core.instance.InstanceDirectory;
import club.heiqi.qz_architect.core.instance.InstanceDirectory.Actor;
import club.heiqi.qz_architect.core.instance.InstanceDirectory.Detail;
import club.heiqi.qz_architect.core.instance.InstanceDirectory.Entry;
import club.heiqi.qz_architect.core.instance.InstanceDirectory.OperationKind;
import club.heiqi.qz_architect.core.instance.InstanceDirectory.Result;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.instance.InstanceFacts.Type;
import club.heiqi.qz_architect.core.instance.InstanceFacts.Display;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.library.BlueprintLibrary;
import club.heiqi.qz_architect.storage.binary.BodyReader;
import club.heiqi.qz_architect.storage.png.CardValidator;
import club.heiqi.qz_architect.storage.png.PngCardReader;

/** 宿主拥有业务事实，共享后台仅验证卡片/读写事实文件，再经 mailbox 接续。
 * 同存档的新运行等待旧运行最后一次保存结束；等待期间不占宿主线程、不重放旧请求。 */
public final class ForgeInstanceService implements AutoCloseable {
    private static final Map<Path, CompletableFuture<Void>> RUN_TAILS = new HashMap<>();
    public static final class Reply {
        public final Result result;
        public final String error;
        private Reply(Result result, String error) { this.result=result; this.error=error; }
        static Reply error(String error) { return new Reply(null, error); }
        static Reply result(Result result) { return new Reply(result, null); }
    }
    private static final class ContentInfo {
        final long x, y, z;
        ContentInfo(long x, long y, long z) { this.x=x; this.y=y; this.z=z; }
    }
    private static final class Creation {
        final UUID token=UUID.randomUUID(); final Actor actor;
        Creation(Actor actor) { this.actor=actor; }
    }
    private final InstanceDirectory directory=new InstanceDirectory();
    private final BlueprintLibrary library;
    private final InstanceFileStore store;
    private final ExecutorService executor;
    private final Consumer<Runnable> mailbox;
    private final CompletableFuture<Void> tail=new CompletableFuture<>();
    private final Map<UUID, Creation> creations=new LinkedHashMap<>();
    private final Map<UUID, UUID> connections=new HashMap<>();
    private final Map<UUID, EntityPlayerMP> players=new HashMap<>();
    private Consumer<UUID> listener=id -> {}, scanStopped=id -> {}, instanceRemoved=id -> {};
    private Consumer<InstanceFacts> scanStarted;
    private final Map<UUID,Path> completedScans=new HashMap<>();
    private final Path scanRoot;
    private volatile boolean closed, loadFinished;
    private boolean ready;
    private volatile Throwable loadFailure, saveFailure;
    private final Object saveLock=new Object();
    private static final class SaveSnapshot {final List<InstanceFacts> facts;final Map<UUID,club.heiqi.qz_architect.core.instance.MaterialContainer> containers;SaveSnapshot(List<InstanceFacts> facts,Map<UUID,club.heiqi.qz_architect.core.instance.MaterialContainer> containers){this.facts=facts;this.containers=containers;}}
    private SaveSnapshot latestSave;
    private final ForgeMaterialsService materials;
    public ForgeMaterialsService materials(){return materials;}
    InstanceDirectory model(){return directory;}
    ExecutorService worker(){return executor;}
    Consumer<Runnable> hostMailbox(){return mailbox;}
    String persistenceProblem(){return saveFailure==null?"":"库存保存失败，保留内存状态，后续存档重试";}
    void changedMaterials(UUID id){directory.inventoryChanged(id);}
    void stopForDeletion(UUID id){scanStopped.accept(id);}
    boolean scanning(UUID id){Detail detail=directory.detail(id);return detail!=null&&(detail.facts.scan==InstanceFacts.Scan.RUNNING||detail.facts.scan==InstanceFacts.Scan.STOPPING);}
    void removedAfterMaterials(UUID id){completedScans.remove(id);instanceRemoved.accept(id);}

    private boolean saving, finalSaveQueued;

    public ForgeInstanceService(Path saveDirectory, BlueprintLibrary library, ExecutorService executor, Consumer<Runnable> hostMailbox) {
        materials=new ForgeMaterialsService(this);
        this.library=library; this.executor=executor; mailbox=hostMailbox;
        Path root=saveDirectory.toAbsolutePath().normalize(); store=new InstanceFileStore(root);scanRoot=root.resolve("scan-results");
        CompletableFuture<Void> previous;
        synchronized (RUN_TAILS) { previous=RUN_TAILS.put(root, tail); }
        directory.onChanged(id -> { queueSave(directory.snapshot()); listener.accept(id); });
        if (previous == null) startLoad();
        else previous.whenComplete((nothing, failure) -> startLoad());
    }
    public void onChanged(Consumer<UUID> listener) { this.listener=java.util.Objects.requireNonNull(listener); }
    public void onScanStarted(Consumer<InstanceFacts> listener){scanStarted=java.util.Objects.requireNonNull(listener);}
    public void onScanStopped(Consumer<UUID> listener){scanStopped=java.util.Objects.requireNonNull(listener);}
    public void onInstanceRemoved(Consumer<UUID> listener){instanceRemoved=java.util.Objects.requireNonNull(listener);}
    public Path completedScan(UUID id){requireReady();return completedScans.get(id);}
    public void completedScan(UUID id,Path path){
        requireReady();Detail current=directory.detail(id);
        if(current==null||current.facts.scan!=InstanceFacts.Scan.COMPLETE)return;
        Path normalized=path.toAbsolutePath().normalize();
        if(!normalized.getParent().equals(scanRoot.resolve(id.toString()))||!normalized.getFileName().toString().endsWith(".scan"))throw new IllegalArgumentException("结果不属于当前实例扫描目录");
        completedScans.put(id,normalized);
    }
    public void scanState(UUID id,InstanceFacts.Scan state){
        if(!ready())return;directory.scanState(id,state);
        Detail current=directory.detail(id);if(current==null||current.facts.scan!=InstanceFacts.Scan.COMPLETE)completedScans.remove(id);
    }
    public boolean ready() { return ready && !closed; }
    public String status() {
        return closed ? "实例服务已关闭" : loadFailure != null ? "实例恢复失败：" + describe(loadFailure)
            : !ready ? "实例事实恢复/内容校验中" : saveFailure != null ? "当前事实可用，保存失败：" + describe(saveFailure) : "实例事实可用";
    }
    private static String describe(Throwable failure) { return failure.getMessage() == null ? failure.toString() : failure.getMessage(); }
    private void requireReady() {
        if (!ready()) throw new IllegalStateException(status());
    }
    private void requireActor(Actor actor) {
        requireReady();
        if (!actor.connection.equals(connections.get(actor.player))) throw new IllegalStateException("连接已结束，不能复活旧请求");
    }
    private void startLoad() {
        if (closed) { loadFinished=true; tail.complete(null); return; }
        try { executor.execute(() -> {
            try {
                List<InstanceFacts> loaded=store.load(), checked=new ArrayList<>();
                for (InstanceFacts f : loaded) {
                    String problem=null;
                    try {
                        ContentInfo info=readContent(f.content);
                        if (info.x != f.sizeX || info.y != f.sizeY || info.z != f.sizeZ) problem="蓝图本体尺寸与实例事实不一致";
                    } catch (IOException | RuntimeException e) { problem="蓝图内容不可用：" + describe(e); }
                    checked.add(new InstanceFacts(f.id, f.owner, f.content, f.dimension, f.sizeX, f.sizeY, f.sizeZ, f.revision,
                        f.type, f.phase, problem!=null&&f.phase==InstanceFacts.Phase.FIXED?InstanceFacts.Scan.STOPPED:f.scan, f.transform, f.display, f.opacity, problem));
                }
                Map<UUID,Path> recovered=new HashMap<>();
                for(InstanceFacts facts:checked)if(facts.scan==InstanceFacts.Scan.COMPLETE&&store.completed(facts.id)!=null)recovered.put(facts.id,store.completed(facts.id));
                loadFinished=true;
                if (closed) { tail.complete(null); return; }
                mailbox.accept(() -> {
                    if (closed) return;
                    try { directory.restore(checked);directory.restoreContainers(store.containers());completedScans.putAll(recovered); ready=true; }
                    catch (RuntimeException e) { failedLoad(e); }
                });
            } catch (IOException | RuntimeException e) { failedLoad(e); }
        }); } catch (RuntimeException e) { failedLoad(e); }
    }
    private void failedLoad(Throwable failure) {
        loadFailure=failure; loadFinished=true;
        org.apache.logging.log4j.LogManager.getLogger("QzArchitect").error("实例事实恢复失败，原文件保留", failure);
        // 屏障只表示旧 I/O 已结束，不传播业务失败毒化下一次读取最后有效文件。
        tail.complete(null);
    }
    private ContentInfo readContent(BlueprintIdentity requested) throws IOException {
        Path file=library.file(requested.id); BlueprintIdentity validated=CardValidator.validate(file);
        if (!requested.equals(validated)) throw new IOException("蓝图UUID与本体哈希不匹配");
        try (PngCardReader card=new PngCardReader(file); BodyReader body=new BodyReader(card)) {
            if (!requested.equals(card.identity())) throw new IOException("校验后蓝图身份变化");
            return new ContentInfo(body.sizeX(), body.sizeY(), body.sizeZ());
        }
    }
    /** 生命周期调用只注册实际当前连接；普通请求不能自行更换连接身份。 */
    public void connected(Actor actor) {
        if (closed) throw new IllegalStateException("实例服务已关闭");
        UUID old=connections.put(actor.player, actor.connection);
        if (old != null && !old.equals(actor.connection)) {
            directory.disconnect(actor.player, old);
            creations.values().removeIf(c -> c.actor.player.equals(actor.player) && c.actor.connection.equals(old));
        }
    }
    public Actor actor(EntityPlayerMP player) {
        UUID id=player.getUniqueID(); EntityPlayerMP old=players.get(id); UUID connection=connections.get(id);
        if (old != player || connection == null) {
            if (old != null && connection != null) disconnected(id, connection);
            connection=UUID.randomUUID(); players.put(id, player);
        }
        Actor actor=new Actor(id, connection, player.capabilities.isCreativeMode, player.canCommandSenderUseCommand(2, "qz_instance_dev"));
        connected(actor); return actor;
    }
    public void playerDisconnected(EntityPlayerMP player) {
        UUID id=player.getUniqueID();
        if (players.get(id) == player) { UUID connection=connections.get(id); if (connection != null) disconnected(id, connection); }
    }
    public void disconnected(UUID player, UUID connection) {
        if (closed) return;
        directory.disconnect(player, connection);
        creations.values().removeIf(c -> c.actor.player.equals(player) && c.actor.connection.equals(connection));
        if (connection.equals(connections.get(player))) { connections.remove(player); players.remove(player); }
    }
    public UUID create(Actor actor, BlueprintIdentity content, int dimension, long anchorX, long anchorY, long anchorZ, Type type, Consumer<Reply> reply) {
        requireActor(actor);
        if (type == Type.CREATIVE && !actor.creative) throw new IllegalStateException("生存玩家不能创建创造实例");
        Creation creation=new Creation(actor); creations.put(creation.token, creation);
        try { executor.execute(() -> {
            ContentInfo info=null; String problem=null;
            try { info=readContent(content); } catch (IOException | RuntimeException e) { problem=describe(e); }
            ContentInfo checked=info; String error=problem;
            mailbox.accept(() -> {
                // 关闭/断线/取消创建后，迟到的成功校验没有资格生成实例。
                if (closed || creations.remove(creation.token) != creation || !actor.connection.equals(connections.get(actor.player))) return;
                if (error != null) { reply.accept(Reply.error("创建未完成：" + error)); return; }
                EntityPlayerMP player=players.get(actor.player); Actor current=player == null ? actor : actor(player);
                reply.accept(Reply.result(directory.create(current, content, dimension, checked.x, checked.y, checked.z, anchorX, anchorY, anchorZ, type)));
            });
        }); } catch (RuntimeException e) { creations.remove(creation.token); reply.accept(Reply.error("创建任务未受理：" + describe(e))); }
        return creation.token;
    }
    public boolean cancelCreation(Actor actor, UUID token) {
        requireActor(actor); Creation c=creations.get(token);
        if (c == null || !c.actor.player.equals(actor.player) || !c.actor.connection.equals(actor.connection)) return false;
        creations.remove(token); return true;
    }
    public List<Entry> directory() { requireReady(); return directory.directory(); }
    public long version() { requireReady(); return directory.version(); }
    public Detail detail(UUID id) { requireReady(); return directory.detail(id); }
    public Result begin(UUID id, Actor actor, long revision, OperationKind kind) { requireActor(actor); return directory.begin(id, actor, revision, kind); }
    public Result commit(UUID id, Actor actor, UUID operation, long revision, List<Adjustment> ordered) { requireActor(actor); return directory.commit(id, actor, operation, revision, ordered); }
    public Result display(UUID id, Actor actor, UUID operation, long revision, Display display, float opacity) { requireActor(actor); return directory.display(id, actor, operation, revision, display, opacity); }
    public Result abandon(UUID id, Actor actor, UUID operation) { requireActor(actor); return directory.abandon(id, actor, operation); }
    public Result scan(UUID id, Actor actor, long revision) {
        requireActor(actor);Detail before=directory.detail(id);
        boolean stop=before!=null&&before.facts.scan==InstanceFacts.Scan.RUNNING;
        Result result=stop?directory.requestScanStop(id,actor,revision):directory.scan(id,actor,revision,scanStarted!=null);
        if(result.code!=InstanceDirectory.Code.OK)return result;
        completedScans.remove(id);
        try{
            if(stop)scanStopped.accept(id);
            else if(scanStarted!=null)scanStarted.accept(result.detail.facts);
        }catch(RuntimeException e){
            directory.scanState(id,InstanceFacts.Scan.FAILED);
            org.apache.logging.log4j.LogManager.getLogger("QzArchitect").error("扫描任务未能启动或停止，固定事实保留",e);
            return new Result(InstanceDirectory.Code.SCAN_FAILED,"扫描任务失败："+describe(e),directory.detail(id));
        }
        return new Result(result.code,result.message,directory.detail(id));
    }
    public Result cancel(UUID id, Actor actor, UUID operation, long revision, boolean administratorDelete) {
        requireActor(actor);return materials.cancel(id,actor,operation,revision,administratorDelete,false,players.get(actor.player));
    }
    public Result forceCancel(UUID id,Actor actor,long revision,EntityPlayerMP player){requireActor(actor);return materials.cancel(id,actor,null,revision,false,true,player);}
    public void refreshContent(UUID id, Consumer<String> reply) {
        requireReady(); Detail detail=directory.detail(id);
        if (detail == null) { reply.accept("实例不存在"); return; }
        InstanceFacts facts=detail.facts;
        try { executor.execute(() -> {
            String problem=null;
            try {
                ContentInfo info=readContent(facts.content);
                if (info.x != facts.sizeX || info.y != facts.sizeY || info.z != facts.sizeZ) problem="蓝图尺寸与当前实例不一致";
            } catch (IOException | RuntimeException e) { problem=describe(e); }
            String checked=problem;
            mailbox.accept(() -> {
                if (closed || directory.detail(id) == null) return;
                directory.contentAvailability(id, checked); reply.accept(checked == null ? "蓝图内容可用" : "蓝图不可用：" + checked);
            });
        }); } catch (RuntimeException e) { reply.accept("内容检查任务未受理：" + describe(e)); }
    }
    public void save() { requireReady(); queueSave(directory.snapshot()); }
    private void queueSave(List<InstanceFacts> snapshot) { queueSave(snapshot, false); }
    private void queueSave(List<InstanceFacts> snapshot, boolean finalSnapshot) {
        // 只保留最新待保存快照，避免每次调整把整份目录都积压到 executor 队列。
        synchronized (saveLock) {
            latestSave=new SaveSnapshot(snapshot,directory.containersSnapshot());
            if (finalSnapshot) finalSaveQueued=true;
            if (saving) return;
            saving=true;
            try { executor.execute(this::savePending); }
            catch (RuntimeException e) { saving=false; latestSave=null; saveFailure=e; org.apache.logging.log4j.LogManager.getLogger("QzArchitect").error("实例事实保存任务未受理，原文件保留", e); if (finalSaveQueued) tail.complete(null); }
        }
    }
    private void savePending() {
        while (true) {
            SaveSnapshot snapshot;
            synchronized (saveLock) {
                snapshot=latestSave; latestSave=null;
                if (snapshot == null) {
                    saving=false;
                    if (finalSaveQueued) tail.complete(null);
                    return;
                }
            }
            try { store.save(snapshot.facts,snapshot.containers); saveFailure=null; }
            catch (IOException | RuntimeException e) {
                saveFailure=e;
                org.apache.logging.log4j.LogManager.getLogger("QzArchitect").error("实例事实保存失败，最后成功文件保留", e);
            }
        }
    }
    @Override public void close() {
        if (closed) return;materials.close();closed=true;
        creations.clear(); connections.clear(); players.clear();
        if (ready) {
            directory.closeInteractions();
            for(InstanceFacts facts:directory.snapshot())directory.scanState(facts.id,InstanceFacts.Scan.STOPPED);
            completedScans.clear();
            // 在同一 saveLock 中交出最后事实并允许完成屏障，不能让先前保存提前释放新 Runtime。
            queueSave(directory.snapshot(), true);
        }
        else if (loadFinished) tail.complete(null);
    }
}