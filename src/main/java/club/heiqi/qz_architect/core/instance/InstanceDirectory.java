package club.heiqi.qz_architect.core.instance;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.space.SpatialTransform;
import club.heiqi.qz_architect.core.instance.InstanceFacts.Type;
import club.heiqi.qz_architect.core.instance.InstanceFacts.Phase;
import club.heiqi.qz_architect.core.instance.InstanceFacts.Scan;
import club.heiqi.qz_architect.core.instance.InstanceFacts.Display;

/** 宿主线程的权威实例目录。读取没有副作用，后台只收到不可变保存快照。
 * owner 是创建事实，不是实例私有权限：普通玩家之间不额外限制所有权。 */
public final class InstanceDirectory {
    public enum OperationKind { ADJUSTMENT, DISPLAY, MATERIALS }
    public enum Code { OK, NOT_FOUND, FORBIDDEN, OCCUPIED, ENDED_OPERATION, STALE_REVISION, WRONG_PHASE, CONTENT_UNAVAILABLE, INVALID_ADJUSTMENT, SCAN_FAILED, NEEDS_FORCE, ACCEPTED }
    public static final class Actor {
        public final UUID player, connection;
        public final boolean creative, administrator;
        public Actor(UUID player, UUID connection, boolean creative, boolean administrator) {
            this.player=Objects.requireNonNull(player); this.connection=Objects.requireNonNull(connection);
            this.creative=creative; this.administrator=administrator;
        }
    }
    public static final class Operation {
        public final UUID id, player, connection;
        public final long revision;
        public final OperationKind kind;
        Operation(Actor actor, OperationKind kind, long revision) {
            id=UUID.randomUUID(); player=actor.player; connection=actor.connection; this.kind=kind; this.revision=revision;
        }
    }
    public static final class Detail {
        public final InstanceFacts facts;
        public final Operation operation;public final boolean hasItems;
        Detail(InstanceFacts facts, Operation operation,boolean hasItems) { this.facts=facts; this.operation=operation;this.hasItems=hasItems; }
    }
    public static final class Entry {
        public final UUID id;
        public final long revision;
        Entry(InstanceFacts facts) { id=facts.id; revision=facts.revision; }
    }
    public static final class Result {
        public final Code code;
        public final String message;
        public final Detail detail;
        public Result(Code code, String message, Detail detail) { this.code=code; this.message=message; this.detail=detail; }
        public boolean success() { return code == Code.OK; }
    }
    private final Map<UUID, InstanceFacts> instances = new LinkedHashMap<>();
    private final Map<UUID,MaterialContainer> containers=new LinkedHashMap<>();
    private final java.util.Set<UUID> deleting=new java.util.HashSet<>();
    private final Map<UUID, Operation> operations = new LinkedHashMap<>();
    private Consumer<UUID> listener = id -> {};
    private long directoryVersion;
    public void onChanged(Consumer<UUID> listener) { this.listener=Objects.requireNonNull(listener); }
    public long version() { return directoryVersion; }
    public List<Entry> directory() {
        List<Entry> result = new ArrayList<>(); for (InstanceFacts facts : instances.values()) result.add(new Entry(facts));
        return Collections.unmodifiableList(result);
    }
    public Detail detail(UUID id) { InstanceFacts facts=instances.get(id); return facts == null ? null : new Detail(facts, operations.get(id),!container(id).empty()); }
    public List<InstanceFacts> snapshot() { return Collections.unmodifiableList(new ArrayList<>(instances.values())); }
    private void changed(UUID id) { directoryVersion=Math.incrementExact(directoryVersion); listener.accept(id); }
    private void put(InstanceFacts facts) { instances.put(facts.id, facts); changed(facts.id); }
    private Result result(UUID id, Code code, String message) { return new Result(code, message, detail(id)); }
    private Result eligible(UUID id, Actor actor) {
        InstanceFacts facts=instances.get(id);
        if (facts == null) return result(id, Code.NOT_FOUND, "实例不存在");
        if(deleting.contains(id))return result(id,Code.OCCUPIED,"实例取消收尾中");
        if (facts.type == Type.CREATIVE && !actor.creative) return result(id, Code.FORBIDDEN, "生存玩家不能操作创造实例");
        return null;
    }
    /** 创建边界负责先校验正式内容身份与本体；核心只消费已确认的完整尺寸。 */
    public Result create(Actor actor, BlueprintIdentity content, int dimension, long sx, long sy, long sz,
        long anchorX, long anchorY, long anchorZ, Type type) {
        if (type == Type.CREATIVE && !actor.creative) return new Result(Code.FORBIDDEN, "生存玩家不能创建创造实例", null);
        UUID id=UUID.randomUUID();
        InstanceFacts facts=new InstanceFacts(id, actor.player, content, dimension, sx, sy, sz, 1, type, Phase.ADJUSTING,
            Scan.NOT_REQUESTED, SpatialTransform.identity(sx, sy, sz).move(anchorX, anchorY, anchorZ), Display.TERRAIN, 1, null);
        put(facts); return result(id, Code.OK, "实例已创建");
    }
    public void restore(List<InstanceFacts> facts) {
        if (!instances.isEmpty() || !operations.isEmpty()) throw new IllegalStateException("实例目录已使用，不能覆盖恢复");
        for (InstanceFacts fact : facts) {
            if (instances.put(fact.id, fact) != null) throw new IllegalArgumentException("重复实例UUID");
        }
        directoryVersion=Math.incrementExact(directoryVersion);
    }
    public Result begin(UUID id, Actor actor, long expectedRevision, OperationKind kind) {
        Result denied=eligible(id, actor); if (denied != null) return denied;
        InstanceFacts facts=instances.get(id);
        if (operations.containsKey(id)) return result(id, Code.OCCUPIED, "实例已有操作者");
        if (facts.revision != expectedRevision) return result(id, Code.STALE_REVISION, "实例状态已变化，请读取当前状态");
        if (kind == OperationKind.ADJUSTMENT && facts.phase != Phase.ADJUSTING) return result(id, Code.WRONG_PHASE, "首次扫描后永久结束调整");
        InstanceFacts next=facts.next(facts.transform, facts.phase, facts.scan, facts.display, facts.opacity, facts.contentProblem);
        operations.put(id, new Operation(actor, kind, next.revision)); put(next); return result(id, Code.OK, "已取得本次操作资格");
    }
    private Result current(UUID id, Actor actor, UUID operation) {
        Result denied=eligible(id, actor); if (denied != null) return denied;
        Operation active=operations.get(id);
        if (active == null || !active.id.equals(operation) || !active.player.equals(actor.player) || !active.connection.equals(actor.connection))
            return result(id, Code.ENDED_OPERATION, "本次操作已结束或不属于当前连接");
        return null;
    }
    private InstanceFacts end(UUID id) {
        operations.remove(id); InstanceFacts facts=instances.get(id);
        InstanceFacts next=facts.next(facts.transform, facts.phase, facts.scan, facts.display, facts.opacity, facts.contentProblem);
        put(next); return next;
    }
    public Result commit(UUID id, Actor actor, UUID operation, long expectedRevision, List<Adjustment> ordered) {
        Result denied=current(id, actor, operation); if (denied != null) return denied;
        InstanceFacts facts=instances.get(id); Operation active=operations.get(id);
        if (active.kind != OperationKind.ADJUSTMENT || facts.phase != Phase.ADJUSTING) { end(id); return result(id, Code.WRONG_PHASE, "本次操作不是可提交的调整"); }
        if (facts.revision != expectedRevision || active.revision != expectedRevision) { end(id); return result(id, Code.STALE_REVISION, "实例状态已变化，未提交调整"); }
        SpatialTransform next=facts.transform;
        try { for (Adjustment intention : ordered) next=Objects.requireNonNull(intention).apply(next); }
        catch (ArithmeticException | IllegalArgumentException | NullPointerException e) {
            end(id); return result(id, Code.INVALID_ADJUSTMENT, "调整未提交：" + e.getMessage());
        }
        operations.remove(id); put(facts.next(next, facts.phase, facts.scan, facts.display, facts.opacity, facts.contentProblem));
        return result(id, Code.OK, "有序调整已整体提交");
    }
    public Result display(UUID id, Actor actor, UUID operation, long expectedRevision, Display display, float opacity) {
        Result denied=current(id, actor, operation); if (denied != null) return denied;
        InstanceFacts facts=instances.get(id); Operation active=operations.get(id);
        if (active.kind != OperationKind.DISPLAY) { end(id); return result(id, Code.WRONG_PHASE, "本次操作不是显示编辑"); }
        if (facts.revision != expectedRevision || active.revision != expectedRevision) { end(id); return result(id, Code.STALE_REVISION, "实例状态已变化，未提交显示属性"); }
        if (display == null || !Float.isFinite(opacity) || opacity < 0 || opacity > 1) { end(id); return result(id, Code.INVALID_ADJUSTMENT, "非法显示属性"); }
        operations.remove(id); put(facts.next(facts.transform, facts.phase, facts.scan, display, opacity, facts.contentProblem));
        return result(id, Code.OK, "显示属性已提交");
    }
    public Result abandon(UUID id, Actor actor, UUID operation) {
        Result denied=current(id, actor, operation); if (denied != null) return denied;
        end(id); return result(id, Code.OK, "本次未提交交互已结束");
    }
    public Result scan(UUID id, Actor actor, long confirmedRevision) { return scan(id,actor,confirmedRevision,false); }
    public Result scan(UUID id, Actor actor, long confirmedRevision, boolean scannerAvailable) {
        Result denied=eligible(id, actor); if (denied != null) return denied;
        InstanceFacts facts=instances.get(id);
        if (operations.containsKey(id)) return result(id, Code.OCCUPIED, "先结束当前操作再确认扫描");
        if (facts.revision != confirmedRevision) return result(id, Code.STALE_REVISION, "确认状态已变化，阶段保持不变");
        if (!facts.contentAvailable()) return result(id, Code.CONTENT_UNAVAILABLE, facts.contentProblem);
        if(facts.scan==Scan.RUNNING||facts.scan==Scan.STOPPING||facts.buildOn||facts.buildStopping||facts.containerLocked)return result(id,Code.WRONG_PHASE,"请先停止扫描与建造并等待收尾，不能重复启动");
        // 首次扫描永久固定；缺少扫描器仍明确报告待接入，失败也不能开放调整。
        Scan next=scannerAvailable?Scan.RUNNING:Scan.AWAITING_IMPLEMENTATION;
        put(facts.next(facts.transform, Phase.FIXED, next, facts.display, facts.opacity, null));
        return result(id, Code.OK, scannerAvailable?"内容和变换已固定；扫描已启动":"内容和变换已固定；实际需求扫描待接入");
    }
    public Result requestScanStop(UUID id,Actor actor,long confirmedRevision){
        Result denied=eligible(id,actor);if(denied!=null)return denied;
        InstanceFacts facts=instances.get(id);
        if(operations.containsKey(id))return result(id,Code.OCCUPIED,"先结束当前操作再确认停止扫描");
        if(facts.revision!=confirmedRevision)return result(id,Code.STALE_REVISION,"停止确认已过时，请读取当前状态");
        if(facts.scan!=Scan.RUNNING)return result(id,Code.WRONG_PHASE,"当前扫描不在运行，不能重复停止");
        put(facts.next(facts.transform,Phase.FIXED,Scan.STOPPING,facts.display,facts.opacity,facts.contentProblem));
        return result(id,Code.OK,"正在停止扫描；内容和变换仍永久固定");
    }
    /** 仅宿主当前任务回投阶段；不接受玩家协议设置，不产生逐格版本变化。 */
    public void scanState(UUID id,Scan state){
        InstanceFacts facts=instances.get(id);if(facts==null||facts.phase!=Phase.FIXED)return;
        if(facts.scan!=Scan.RUNNING&&facts.scan!=Scan.STOPPING)return;
        if(state!=Scan.STOPPED&&state!=Scan.FAILED&&state!=Scan.COMPLETE)throw new IllegalArgumentException("非法扫描终态");
        if(facts.scan==Scan.STOPPING&&state==Scan.COMPLETE)return;
        put(facts.next(facts.transform,Phase.FIXED,state,facts.display,facts.opacity,facts.contentProblem));
    }
    /** 已取消的扫描即使在途后台刚完成文件，也不再发布该轮业务结果。 */
    public void scanDiscarded(UUID id,boolean failed){InstanceFacts facts=instances.get(id);if(facts!=null)put(facts.next(facts.transform,facts.phase,failed?Scan.FAILED:Scan.STOPPED,facts.display,facts.opacity,facts.contentProblem).construction(facts.construction,false,false,false,null,0,0,0,failed?facts.buildProblem:""));}
    public MaterialContainer container(UUID id){if(!instances.containsKey(id))throw new IllegalArgumentException("实例不存在");return containers.computeIfAbsent(id,key->new MaterialContainer());}
    public void restoreContainers(Map<UUID,MaterialContainer> loaded){for(Map.Entry<UUID,MaterialContainer> entry:loaded.entrySet()){if(!instances.containsKey(entry.getKey()))throw new IllegalArgumentException("孤立容器记录");containers.put(entry.getKey(),entry.getValue());}}
    public Map<UUID,MaterialContainer> containersSnapshot(){Map<UUID,MaterialContainer> copy=new LinkedHashMap<>();for(UUID id:instances.keySet()){MaterialContainer value=container(id);copy.put(id,new MaterialContainer(value.revision(),value.snapshot()));}return copy;}
    public boolean deleting(UUID id){return deleting.contains(id);}
    public Result materialAccess(UUID id,Actor actor,long revision){Result denied=eligible(id,actor);if(denied!=null)return denied;if(operations.containsKey(id)||instances.get(id).containerLocked)return result(id,Code.OCCUPIED,"实例操作或建造锁定容器");if(instances.get(id).revision!=revision)return result(id,Code.STALE_REVISION,"实例事实已变化");return result(id,Code.OK,"材料操作资格已确认");}
    public Result requestBuild(UUID id,Actor actor,long revision,boolean enabled){
        Result denied=eligible(id,actor);if(denied!=null)return denied;InstanceFacts facts=instances.get(id);
        if(operations.containsKey(id)||facts.buildStopping)return result(id,Code.OCCUPIED,"请等待当前操作收尾");if(facts.revision!=revision)return result(id,Code.STALE_REVISION,"建造确认已过时");
        if(enabled&&(!facts.contentAvailable()||(facts.scan!=Scan.RUNNING&&facts.scan!=Scan.COMPLETE)))return result(id,Code.WRONG_PHASE,"先启动有效扫描再开启建造");
        put(facts.construction(facts.construction,enabled,!enabled&&facts.containerLocked,enabled||facts.containerLocked,facts.round,facts.resultRevision,facts.discoveredRows,facts.completedRows,""));return result(id,Code.OK,enabled?"建造已开启，容器保持锁定":"建造正在安全关闭");
    }
    public Result constructionConfig(UUID id,Actor actor,long revision,club.heiqi.qz_architect.core.construction.ConstructionConfig config){
        Result denied=eligible(id,actor);if(denied!=null)return denied;InstanceFacts facts=instances.get(id);if(facts.revision!=revision)return result(id,Code.STALE_REVISION,"配置确认已过时");
        if(operations.containsKey(id)||facts.scan==Scan.RUNNING||facts.scan==Scan.STOPPING||facts.buildOn||facts.buildStopping||facts.containerLocked)return result(id,Code.OCCUPIED,"请先停止扫描与建造并等待收尾");
        if(facts.type==InstanceFacts.Type.SURVIVAL&&config.force)return result(id,Code.INVALID_ADJUSTMENT,"生存实例不能强制覆盖");if(config.retainConnections!=facts.construction.retainConnections&&facts.scan!=Scan.NOT_REQUESTED){facts=facts.next(facts.transform,facts.phase,Scan.STOPPED,facts.display,facts.opacity,facts.contentProblem).construction(config,false,false,false,null,0,0,0,"保留连接信息已修改，请手动重新扫描");put(facts);}else put(facts.construction(config,false,false,false,facts.round,facts.resultRevision,facts.discoveredRows,facts.completedRows,facts.buildProblem));return result(id,Code.OK,"建造配置已更新");
    }
    public void constructionState(UUID id,boolean enabled,boolean stopping,boolean locked,UUID round,long resultRevision,long rows,long completed,String problem){InstanceFacts facts=instances.get(id);if(facts!=null)put(facts.construction(facts.construction,enabled,stopping,locked,round,resultRevision,rows,completed,problem));}
    public void inventoryChanged(UUID id){InstanceFacts facts=instances.get(id);if(facts!=null)put(facts.next(facts.transform,facts.phase,facts.scan,facts.display,facts.opacity,facts.contentProblem));}
    public Result startDeletion(UUID id,Actor actor,UUID operation,long revision,boolean administrator){
        if(administrator){if(!actor.administrator)return result(id,Code.FORBIDDEN,"需要管理员权限");if(!instances.containsKey(id))return result(id,Code.NOT_FOUND,"实例不存在");}
        else{Result denied=eligible(id,actor);if(denied!=null)return denied;Operation active=operations.get(id);if(active!=null){denied=current(id,actor,operation);if(denied!=null)return denied;}else if(operation!=null)return result(id,Code.ENDED_OPERATION,"旧操作已结束");}
        if(deleting.contains(id))return result(id,Code.OCCUPIED,"实例取消已接管");InstanceFacts facts=instances.get(id);if(facts.revision!=revision)return result(id,Code.STALE_REVISION,"取消确认已过时");
        operations.remove(id);deleting.add(id);Scan scan=facts.scan==Scan.RUNNING?Scan.STOPPING:facts.scan;put(facts.next(facts.transform,facts.phase,scan,facts.display,facts.opacity,facts.contentProblem));return result(id,Code.ACCEPTED,"取消已接管，物品将在接管位置归还");
    }
    public void endDeletion(UUID id,boolean remove){if(remove&&instances.containsKey(id)&&!container(id).empty())throw new IllegalStateException("不能移除非空容器");deleting.remove(id);if(!instances.containsKey(id))return;if(remove){operations.remove(id);containers.remove(id);instances.remove(id);changed(id);}else inventoryChanged(id);}
    public void disconnect(UUID player, UUID connection) {
        List<UUID> ended=new ArrayList<>();
        for (Map.Entry<UUID, Operation> entry : operations.entrySet())
            if (entry.getValue().player.equals(player) && entry.getValue().connection.equals(connection)) ended.add(entry.getKey());
        for (UUID id : ended) end(id);
    }
    public void closeInteractions() { deleting.clear(); for (UUID id : new ArrayList<>(operations.keySet())) end(id); }
    public void contentAvailability(UUID id, String problem) {
        InstanceFacts facts=instances.get(id); if (facts == null || Objects.equals(facts.contentProblem, problem)) return;
        Scan scan=facts.scan == Scan.AWAITING_IMPLEMENTATION && problem != null ? Scan.STOPPED : facts.scan;
        put(facts.next(facts.transform, facts.phase, scan, facts.display, facts.opacity, problem));
    }
}