package club.heiqi.qz_architect.core.tool;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import club.heiqi.qz_architect.core.capture.CaptureJob;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.qz_architect.storage.png.PngCardReader;

/** 一次单人世界会话。客户端只读取不可变快照；业务命令经队列回服务器宿主。 */
public final class SingleplayerSession {
    public interface Backend {
        void capture(int dimension, long[] first, long[] second, String name, Consumer<Outcome<UUID>> reply);
        void library(String query, UUID cursor, Consumer<Outcome<LibraryPage>> reply);
        void materialDemand(UUID instance, String query, String cursor, Consumer<Outcome<MaterialDemand.Page>> reply);
        void renameBlueprint(BlueprintIdentity content, String name, Consumer<Outcome<BlueprintIdentity>> reply);
        void deleteBlueprint(BlueprintIdentity content, Consumer<Outcome<UUID>> reply);
        void configureConstruction(UUID instance, club.heiqi.qz_architect.core.construction.ConstructionConfig config, Consumer<Outcome<UUID>> reply);
        void configureDiagnostics(boolean debug, boolean efficiency, Consumer<Outcome<UUID>> reply);
        void place(BlueprintIdentity content, int dimension, long[] target, double[] look, Consumer<Outcome<InstanceFacts>> reply);
        void move(UUID instance, long expectedRevision, long[] anchor, Consumer<Outcome<UUID>> reply);
        void remove(UUID instance, Consumer<Outcome<UUID>> reply);
        void restore(UUID instance, Consumer<Outcome<UUID>> reply);
        void stopRestore(UUID instance, Consumer<Outcome<UUID>> reply);
    }
    public static final class Outcome<T> {
        public final T value;
        public final String error;
        private Outcome(T value, String error) { this.value=value; this.error=error; }
        public boolean success() { return error.isEmpty(); }
        public static <T> Outcome<T> ok(T value) { return new Outcome<>(value, ""); }
        public static <T> Outcome<T> failed(String error) { return new Outcome<>(null, java.util.Objects.requireNonNull(error)); }
    }
    public static final class LibraryPage {
        public final List<PngCardReader.Summary> cards;
        public final UUID next;
        public LibraryPage(List<PngCardReader.Summary> cards, UUID next) {
            this.cards=Collections.unmodifiableList(new ArrayList<>(cards)); this.next=next;
        }
    }
    public static final class CaptureStatus {
        public final UUID id;
        public final String name, detail;
        public final CaptureJob.State state;
        public final CaptureJob.Waiting waiting;
        public final long completedCells, totalCells, capturedEntities;
        public final BlueprintIdentity content;
        public final club.heiqi.qz_architect.core.capture.CaptureProgress progress;
        public CaptureStatus(UUID id, String name, CaptureJob.State state, CaptureJob.Waiting waiting, String detail,
            long completedCells, long totalCells, long capturedEntities, BlueprintIdentity content,
            club.heiqi.qz_architect.core.capture.CaptureProgress progress) {
            this.id=id; this.name=name; this.state=state; this.waiting=waiting; this.detail=detail; this.content=content;
            this.completedCells=completedCells; this.totalCells=totalCells; this.capturedEntities=capturedEntities;this.progress=progress;
        }
    }
    /** 创造复原独立于材料计算；生存库存继续归实例的 MaterialContainer 边界。 */
    public static final class RestoreStatus {
        public final UUID instance;
        public final String state, detail;
        public final long completed, total;
        public RestoreStatus(UUID instance, String state, String detail, long completed, long total) {
            this.instance=instance; this.state=state; this.detail=detail; this.completed=completed; this.total=total;
        }
    }
    private volatile List<RestoreStatus> restores=Collections.emptyList();
    public List<RestoreStatus> restores() { return restores; }
    public void publishRestores(List<RestoreStatus> values) {
        if(active) restores=Collections.unmodifiableList(new ArrayList<>(values));
    }
    private final Backend backend;
    private final Consumer<Runnable> serverPost;
    private final Path cards;
    private volatile boolean active=true, ready;
    private volatile String problem="";
    private volatile List<InstanceFacts> instances=Collections.emptyList();
    private volatile List<CaptureStatus> captures=Collections.emptyList();
    public SingleplayerSession(Path cards, Consumer<Runnable> serverPost, Backend backend) {
        this.cards=cards; this.serverPost=serverPost; this.backend=backend;
    }
    public boolean active() { return active; }
    public boolean ready() { return active && ready; }
    public String problem() { return problem; }
    public void failed(String value) { problem=java.util.Objects.requireNonNull(value); ready=false; }
    public List<InstanceFacts> instances() { return instances; }
    public List<CaptureStatus> captures() { return captures; }
    public Path cardFile(BlueprintIdentity identity) { return cards.resolve(identity.id+".png"); }
    public void publishInstances(List<InstanceFacts> values) { if(active) instances=Collections.unmodifiableList(new ArrayList<>(values)); }
    public void publishCaptures(List<CaptureStatus> values) { if(active) captures=Collections.unmodifiableList(new ArrayList<>(values)); }
    public void ready(boolean value) { ready=value; }
    public void close() { active=false; ready=false; instances=Collections.emptyList(); captures=Collections.emptyList(); restores=Collections.emptyList(); }
    private <T> void submit(Consumer<Consumer<Outcome<T>>> action, Consumer<Outcome<T>> reply) {
        if(!ready()) throw new IllegalStateException("单人世界正在准备或已关闭");
        serverPost.accept(()->{
            if(!ready()) return;
            try { action.accept(result->{ if(active) reply.accept(result); }); }
            catch(IllegalArgumentException error) { if(active) reply.accept(Outcome.failed(error.getMessage())); }
        });
    }
    public void capture(int dimension, long[] first, long[] second, String name, Consumer<Outcome<UUID>> reply) {
        long[] a=first.clone(), b=second.clone(); submit(done->backend.capture(dimension,a,b,name,done),reply);
    }
    public void library(String query, UUID cursor, Consumer<Outcome<LibraryPage>> reply) { submit(done->backend.library(query,cursor,done),reply); }
    public void materialDemand(UUID instance, String query, String cursor, Consumer<Outcome<MaterialDemand.Page>> reply) {
        submit(done->backend.materialDemand(instance,query,cursor,done),reply);
    }
    public void place(BlueprintIdentity content, int dimension, long[] target, double[] look, Consumer<Outcome<InstanceFacts>> reply) {
        long[] point=target.clone(); double[] direction=look.clone(); submit(done->backend.place(content,dimension,point,direction,done),reply);
    }
    public void renameBlueprint(BlueprintIdentity content, String name, Consumer<Outcome<BlueprintIdentity>> reply) { submit(done->backend.renameBlueprint(content,name,done),reply); }
    public void deleteBlueprint(BlueprintIdentity content, Consumer<Outcome<UUID>> reply) { submit(done->backend.deleteBlueprint(content,done),reply); }
    public void configureConstruction(UUID instance, club.heiqi.qz_architect.core.construction.ConstructionConfig config, Consumer<Outcome<UUID>> reply) { submit(done->backend.configureConstruction(instance,config,done),reply); }
    public void configureDiagnostics(boolean debug, boolean efficiency, Consumer<Outcome<UUID>> reply) { submit(done->backend.configureDiagnostics(debug,efficiency,done),reply); }
    /** 移动意图绑定来源事实版本；后台排队不能把旧预览覆盖到新实例事实。 */
    public void move(UUID instance, long expectedRevision, long[] anchor, Consumer<Outcome<UUID>> reply) {
        long[] point=anchor.clone(); submit(done->backend.move(instance,expectedRevision,point,done),reply);
    }
    public void remove(UUID instance, Consumer<Outcome<UUID>> reply) { submit(done->backend.remove(instance,done),reply); }
    public void restore(UUID instance, Consumer<Outcome<UUID>> reply) { submit(done->backend.restore(instance,done),reply); }
    public void stopRestore(UUID instance, Consumer<Outcome<UUID>> reply) { submit(done->backend.stopRestore(instance,done),reply); }
}
