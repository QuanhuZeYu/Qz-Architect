package club.heiqi.qz_architect.core.tool;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import club.heiqi.qz_architect.core.capture.CaptureJob;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.instance.Materials;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.qz_architect.core.material.MaterialPreparation;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.storage.png.PngCardReader;

/** 单人世界会话向客户端发布不可变快照，业务命令经队列交给服务器宿主。 */
public final class SingleplayerSession {
    public interface Backend {
        void capture(int dimension, long[] first, long[] second, String name, Consumer<Outcome<UUID>> reply);
        void library(String query, UUID cursor, Consumer<Outcome<LibraryPage>> reply);
        void materialDemand(UUID instance, String query, String cursor, Consumer<Outcome<MaterialDemand.Page>> reply);
        void renameBlueprint(BlueprintIdentity content, String name, Consumer<Outcome<BlueprintIdentity>> reply);
        void deleteBlueprint(BlueprintIdentity content, Consumer<Outcome<UUID>> reply);
        void configureConstruction(UUID instance, club.heiqi.qz_architect.core.construction.ConstructionConfig config, Consumer<Outcome<UUID>> reply);
        void place(BlueprintIdentity content, int dimension, long[] target, double[] look, Consumer<Outcome<InstanceFacts>> reply);
        void transform(UUID instance, long expectedRevision, SpatialTransform transform, Consumer<Outcome<UUID>> reply);
        void remove(UUID instance, Consumer<Outcome<UUID>> reply);
        void restore(UUID instance, Consumer<Outcome<UUID>> reply);
        void build(UUID instance, Consumer<Outcome<UUID>> reply);
        void materialPreparation(UUID instance, String query, MaterialPreparation.Filter filter, String cursor, Consumer<Outcome<MaterialPreparation.Page>> reply);
        void materials(UUID instance, String cursor, Consumer<Outcome<Materials.Page>> reply);
        void replenishMaterial(UUID instance, String key, long amount, long revision, Consumer<Outcome<Materials.Result>> reply);
        void withdrawMaterial(UUID instance, String key, long amount, long revision, Consumer<Outcome<Materials.Result>> reply);
        void fillMaterial(UUID instance, int slot, String key, long revision, Consumer<Outcome<Materials.Result>> reply);
        void withdrawMaterial(UUID instance, String key, long revision, Consumer<Outcome<Materials.Result>> reply);
        void replenishMaterials(UUID instance, long revision, Consumer<Outcome<Materials.Result>> reply);
        void createMaterials(UUID instance, String key, long amount, long revision, Consumer<Outcome<Materials.Result>> reply);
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
    /** 两种建造模式共享可见生命周期，生存库存继续归实例材料边界。 */
    public static final class RestoreStatus {
        public final UUID instance;
        public final String state, detail;
        public final long completed, total;
        public RestoreStatus(UUID instance, String state, String detail, long completed, long total) {
            this.instance=instance; this.state=state; this.detail=detail; this.completed=completed; this.total=total;
        }
    }
    private volatile List<RestoreStatus> restores=Collections.emptyList();
    private List<RestoreStatus> creativeStatuses=Collections.emptyList(), buildStatuses=Collections.emptyList();
    public List<RestoreStatus> restores() { return restores; }
    public void publishRestores(List<RestoreStatus> values) {
        creativeStatuses=new ArrayList<>(values); mergeStatuses();
    }
    public void publishBuilds(List<RestoreStatus> values) {
        buildStatuses=new ArrayList<>(values); mergeStatuses();
    }
    private void mergeStatuses() {
        if(!active)return;
        java.util.Map<UUID,RestoreStatus> latest=new java.util.LinkedHashMap<>();
        for(RestoreStatus value:creativeStatuses)latest.put(value.instance,value);
        for(RestoreStatus value:buildStatuses)latest.put(value.instance,value);
        restores=Collections.unmodifiableList(new ArrayList<>(latest.values()));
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
    /** 平移、旋转和镜像提交同一不可变变换；来源版本约束覆盖异步排队期间的事实变化。 */
    public void transform(UUID instance, long expectedRevision, SpatialTransform transform, Consumer<Outcome<UUID>> reply) {
        java.util.Objects.requireNonNull(transform);
        submit(done->backend.transform(instance,expectedRevision,transform,done),reply);
    }
    public void remove(UUID instance, Consumer<Outcome<UUID>> reply) { submit(done->backend.remove(instance,done),reply); }
    public void restore(UUID instance, Consumer<Outcome<UUID>> reply) { submit(done->backend.restore(instance,done),reply); }
    public void build(UUID instance, Consumer<Outcome<UUID>> reply) { submit(done->backend.build(instance,done),reply); }
    public void materialPreparation(UUID instance,String query,MaterialPreparation.Filter filter,String cursor,Consumer<Outcome<MaterialPreparation.Page>> reply) { submit(done->backend.materialPreparation(instance,query,filter,cursor,done),reply); }
    public void replenishMaterial(UUID instance,String key,long amount,long revision,Consumer<Outcome<Materials.Result>> reply) { submit(done->backend.replenishMaterial(instance,key,amount,revision,done),reply); }
    public void withdrawMaterial(UUID instance,String key,long amount,long revision,Consumer<Outcome<Materials.Result>> reply) { submit(done->backend.withdrawMaterial(instance,key,amount,revision,done),reply); }
    public void materials(UUID instance,String cursor,Consumer<Outcome<Materials.Page>> reply) { submit(done->backend.materials(instance,cursor,done),reply); }
    public void fillMaterial(UUID instance,int slot,String key,long revision,Consumer<Outcome<Materials.Result>> reply) { submit(done->backend.fillMaterial(instance,slot,key,revision,done),reply); }
    public void withdrawMaterial(UUID instance,String key,long revision,Consumer<Outcome<Materials.Result>> reply) { submit(done->backend.withdrawMaterial(instance,key,revision,done),reply); }
    public void replenishMaterials(UUID instance,long revision,Consumer<Outcome<Materials.Result>> reply) { submit(done->backend.replenishMaterials(instance,revision,done),reply); }
    /** 创造模式直接补入实例；key 为空引用时遍历整份蓝图，否则限定精确键。每种材料至多补入 amount，均以需求缺口为上限。 */
    public void createMaterials(UUID instance,String key,long amount,long revision,Consumer<Outcome<Materials.Result>> reply) { submit(done->backend.createMaterials(instance,key,amount,revision,done),reply); }
    public void stopRestore(UUID instance, Consumer<Outcome<UUID>> reply) { submit(done->backend.stopRestore(instance,done),reply); }
}
