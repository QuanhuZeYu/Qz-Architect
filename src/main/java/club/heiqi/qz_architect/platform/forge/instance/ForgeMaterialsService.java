package club.heiqi.qz_architect.platform.forge.instance;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import net.minecraft.entity.item.EntityItem;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.world.WorldServer;
import club.heiqi.qz_architect.core.instance.InstanceDirectory;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.instance.MaterialContainer;
import club.heiqi.qz_architect.core.instance.Materials;
import club.heiqi.qz_architect.core.instance.ScanResults;
import club.heiqi.qz_architect.core.job.JobScheduler;
import club.heiqi.qz_architect.core.job.JobStep;
import club.heiqi.qz_architect.platform.forge.ServerRuntime;

/** 实际背包与掉落仅在宿主执行；后台只访问独立账本与库存快照。 */
public final class ForgeMaterialsService {
    private final ForgeInstanceService service;
    private java.util.Set<UUID> reading=new java.util.HashSet<>();
    private final Map<UUID,Deletion> deletions=new LinkedHashMap<>();
    private Consumer<JobScheduler.Job> schedule;private boolean closed;
    ForgeMaterialsService(ForgeInstanceService service){this.service=service;}
    public void scheduler(Consumer<JobScheduler.Job> schedule,java.util.Set<UUID> sharedReads){this.schedule=schedule;this.reading=sharedReads;}
    private MaterialContainer inventory(UUID id){return service.model().container(id);}
    private static MaterialContainer.Key key(ItemStack stack)throws IOException{
        String identity=(String)Item.itemRegistry.getNameForObject(stack.getItem());if(identity==null)throw new IOException("物品没有注册身份");byte[] tag=ForgeMaterialItems.tag(stack);return new MaterialContainer.Key(ForgeMaterialItems.key(identity,stack.getItemDamage(),tag),identity,stack.getItemDamage(),tag);
    }
    private List<Materials.Source> sources(EntityPlayerMP player)throws IOException{
        List<Materials.Source> sources=new ArrayList<>();for(int slot=0;slot<player.inventory.mainInventory.length;slot++){ItemStack stack=player.inventory.mainInventory[slot];if(stack==null||stack.stackSize<=0)continue;MaterialContainer.Key item=key(stack);sources.add(new Materials.Source(slot,item.key,item.identity,item.damage,item.tag()!=null,ScanResults.bounded(stack.getDisplayName(),128),stack.stackSize));}return sources;
    }
    public Materials.Result transfer(UUID id,InstanceDirectory.Actor actor,EntityPlayerMP player,long factsRevision,long containerRevision,int slot,String expectedKey,long amount,boolean deposit){
        long start=System.nanoTime(),moved=0;ServerRuntime.LOG.info("materials action_start instance={} action={} key={} requested={}",id,deposit?"deposit":"withdraw",expectedKey,amount);
        InstanceDirectory.Result qualification=service.model().materialAccess(id,actor,factsRevision);
        if(!qualification.success())return result(id,qualification.code==InstanceDirectory.Code.FORBIDDEN?Materials.Code.FORBIDDEN:qualification.code==InstanceDirectory.Code.NOT_FOUND?Materials.Code.NOT_FOUND:qualification.code==InstanceDirectory.Code.STALE_REVISION?Materials.Code.STALE:Materials.Code.OCCUPIED,0,amount,qualification.message);
        MaterialContainer inventory=inventory(id);
        if(inventory.revision()!=containerRevision)return result(id,Materials.Code.STALE,0,amount,"库存已变化，请刷新");if(amount<=0)return result(id,Materials.Code.INVALID,0,amount,"数量须为正");
        boolean started=false;
        try{
            if(deposit){
                if(slot<0||slot>=player.inventory.mainInventory.length)return result(id,Materials.Code.INVALID,0,amount,"背包槽位无效");ItemStack stack=player.inventory.mainInventory[slot];if(stack==null||stack.stackSize<=0)return result(id,Materials.Code.STALE,0,amount,"背包来源已变化");MaterialContainer.Key item=key(stack);
                if(!item.key.equals(expectedKey))return result(id,Materials.Code.STALE,0,amount,"背包物品身份已变化");long count=Math.min(amount,stack.stackSize);inventory.checkAdd(item,count);Math.incrementExact(service.detail(id).facts.revision);started=true;
                stack.stackSize-=(int)count;if(stack.stackSize==0)player.inventory.mainInventory[slot]=null;inventory.add(item,count);moved=count;
            }else{
                MaterialContainer.Entry entry=inventory.entry(expectedKey);if(entry==null)return result(id,Materials.Code.STALE,0,amount,"库存条目已不存在");ItemStack prototype=ForgeMaterialItems.stack(entry.item.identity,entry.item.damage,entry.item.tag(),1);long remaining=Math.min(amount,entry.count);int limit=Math.min(prototype.getMaxStackSize(),player.inventory.getInventoryStackLimit());if(limit<=0)throw new IOException("物品堆叠上限无效");
                int[] additions=new int[player.inventory.mainInventory.length];long planned=0;
                for(int pass=0;pass<2;pass++)for(int target=0;target<additions.length&&planned<remaining;target++){
                    ItemStack old=player.inventory.mainInventory[target];if(pass==0&&(old==null||!ForgeMaterialItems.matches(old,entry.item.identity,entry.item.damage,entry.item.tag())))continue;if(pass==1&&old!=null)continue;
                    int space=old==null?limit:Math.max(0,limit-old.stackSize);int count=(int)Math.min(remaining-planned,space);additions[target]=count;planned+=count;
                }
                if(planned==0)return result(id,Materials.Code.PARTIAL,0,amount,"背包没有可接纳空间");Math.incrementExact(inventory.revision());Math.incrementExact(service.detail(id).facts.revision);started=true;inventory.remove(expectedKey,planned);
                for(int target=0;target<additions.length;target++)if(additions[target]>0){ItemStack old=player.inventory.mainInventory[target];if(old==null){ItemStack added=prototype.copy();added.stackSize=additions[target];player.inventory.mainInventory[target]=added;}else old.stackSize+=additions[target];}moved=planned;
            }
            player.inventory.markDirty();player.inventoryContainer.detectAndSendChanges();service.changedMaterials(id);
            ServerRuntime.LOG.info("materials action_result instance={} action={} actual_moved={} requested={} elapsed_ms={}",id,deposit?"deposit":"withdraw",moved,amount,(System.nanoTime()-start)/1000000);
            return result(id,moved==amount?Materials.Code.OK:Materials.Code.PARTIAL,moved,amount,"已按实际数量转移；随正常存档保存");
        }catch(IOException|RuntimeException failure){if(started)service.changedMaterials(id);ServerRuntime.LOG.error("materials action_failure instance="+id+" action="+(deposit?"deposit":"withdraw")+" elapsed_ms="+(System.nanoTime()-start)/1000000,failure);return result(id,started?Materials.Code.UNKNOWN:Materials.Code.INVALID,moved,amount,started?"结果未确认，请查询库存与真实背包，不要自动重试":"物品或数量校验失败，尚未转移");}
    }
    public void autoDeposit(UUID id,InstanceDirectory.Actor actor,EntityPlayerMP player,UUID request,long factsRevision,long containerRevision,UUID connection,AtomicBoolean active,java.util.function.BooleanSupplier live,Runnable finished,Consumer<Materials.Result> reply){
        if(closed||!service.ready())throw new IllegalStateException("材料服务未就绪");
        InstanceDirectory.Result access=service.model().materialAccess(id,actor,factsRevision);if(!access.success()){reply.accept(result(id,Materials.Code.OCCUPIED,0,0,access.message));return;}
        if(reading.contains(connection)||reading.size()>=128)throw new IllegalStateException("该连接材料读取尚未收尾或后台查询已满");
        final InstanceFacts facts=access.detail.facts;final MaterialContainer container=inventory(id);if(container.revision()!=containerRevision){reply.accept(result(id,Materials.Code.STALE,0,0,"库存已变化，请刷新"));return;}
        final club.heiqi.qz_architect.core.construction.BuildJob job=service.constructionJob(id);
        final boolean running=job!=null&&job.state()==club.heiqi.qz_architect.core.construction.BuildJob.State.RUNNING;
        final Path path=running?job.path():service.completedScan(id);final long boundary=running?job.boundary():-1;
        final long cells=running?job.cells():0;final long[] counts=running?job.counts():null;
        final club.heiqi.qz_architect.core.construction.RoundProgress progressOwner=service.constructionProgress(id);
        final club.heiqi.qz_architect.core.construction.RoundProgress.Snapshot progress=progressOwner==null?null:progressOwner.snapshot();
        if(path==null||facts.round==null||facts.scan!=InstanceFacts.Scan.COMPLETE&&boundary<=0){reply.accept(result(id,Materials.Code.INVALID,0,0,"当前扫描需求未知，请刷新；尚未投入"));return;}
        final int slots=player.inventory.mainInventory.length;if(slots>Materials.MAX_SOURCES)throw new IllegalStateException("背包来源超限");
        final MaterialContainer.Key[] keys=new MaterialContainer.Key[slots];final int[] sizes=new int[slots];final java.util.Set<String> wanted=new java.util.LinkedHashSet<>();
        try{for(int slot=0;slot<slots;slot++){ItemStack stack=player.inventory.mainInventory[slot];if(stack!=null){keys[slot]=key(stack);sizes[slot]=stack.stackSize;wanted.add(keys[slot].key);}}}catch(IOException failure){throw new IllegalStateException("背包来源读取失败",failure);}
        final long startedAt=System.nanoTime();reading.add(connection);ServerRuntime.LOG.info("materials auto_accept request={} instance={} round={} keys={}",request,id,facts.round,wanted.size());
        try{service.worker().execute(()->{
            Map<String,Long> needs=null;Exception error=null;
            try{needs=club.heiqi.qz_architect.storage.construction.MaterialSummaryReader.needs(path,facts,wanted,material->new MaterialContainer.Key(ForgeMaterialItems.key(material.identity,material.damage,null),material.identity,material.damage,null),active::get,progress,boundary,progress==null?0:progress.rows,cells,counts);}catch(IOException|RuntimeException failure){error=failure;}
            final Map<String,Long> frozenNeeds=needs;final Exception failure=error;
            service.hostMailbox().accept(()->{
                reading.remove(connection);finished.run();if(closed||!service.ready()||!active.get()||!live.getAsBoolean())return;
                Materials.Result outcome;
                if(failure!=null){ServerRuntime.LOG.warn("materials auto_needs_failed request="+request+" instance="+id,failure);outcome=result(id,Materials.Code.INVALID,0,0,"需求校验失败，尚未投入；请刷新");}
                else outcome=settleAuto(id,player,facts,containerRevision,path,job,boundary,cells,counts,progress,keys,sizes,frozenNeeds);
                ServerRuntime.LOG.info("materials auto_result request={} instance={} round={} keys={} moved={} outcome={} elapsedMs={}",request,id,facts.round,wanted.size(),outcome.actualMoved,outcome.code,(System.nanoTime()-startedAt)/1000000);reply.accept(outcome);
            });
        });}catch(RuntimeException failure){reading.remove(connection);throw failure;}
    }
    private Materials.Result settleAuto(UUID id,EntityPlayerMP player,InstanceFacts facts,long revision,Path path,club.heiqi.qz_architect.core.construction.BuildJob job,long boundary,long cells,long[] counts,club.heiqi.qz_architect.core.construction.RoundProgress.Snapshot progress,MaterialContainer.Key[] keys,int[] sizes,Map<String,Long> needs){
        long moved=0,planned=0;boolean started=false;
        try{
            InstanceDirectory.Actor currentActor=service.actor(player);InstanceDirectory.Result access=service.model().materialAccess(id,currentActor,facts.revision);
            if(!access.success())return result(id,Materials.Code.STALE,0,0,"权限、建造锁或实例事实已变化，尚未投入");
            InstanceFacts now=access.detail.facts;MaterialContainer container=inventory(id);club.heiqi.qz_architect.core.construction.BuildJob currentJob=service.constructionJob(id);
            boolean running=currentJob!=null&&currentJob.state()==club.heiqi.qz_architect.core.construction.BuildJob.State.RUNNING;
            Path currentPath=running?currentJob.path():service.completedScan(id);long currentBoundary=running?currentJob.boundary():-1;
            club.heiqi.qz_architect.core.construction.RoundProgress owner=service.constructionProgress(id);club.heiqi.qz_architect.core.construction.RoundProgress.Snapshot currentProgress=owner==null?null:owner.snapshot();
            if(container.revision()!=revision||!java.util.Objects.equals(now.round,facts.round)||!java.util.Objects.equals(path,currentPath)||currentBoundary!=boundary||currentJob!=job||running&&(currentJob.cells()!=cells||!java.util.Arrays.equals(currentJob.counts(),counts))||(progress==null)!=(currentProgress==null)||progress!=null&&(currentProgress.revision!=progress.revision||!currentProgress.round.equals(progress.round)))return result(id,Materials.Code.STALE,0,0,"扫描轮次、完成记录或库存已变化，尚未投入");
            if(player.inventory.mainInventory.length!=keys.length)return result(id,Materials.Code.STALE,0,0,"背包来源已变化，尚未投入");
            for(int slot=0;slot<keys.length;slot++){ItemStack stack=player.inventory.mainInventory[slot];if(keys[slot]==null){if(stack!=null)return result(id,Materials.Code.STALE,0,0,"背包来源已变化，尚未投入");}else if(stack==null||stack.stackSize!=sizes[slot]||!sameKey(keys[slot],key(stack)))return result(id,Materials.Code.STALE,0,0,"背包来源已变化，尚未投入");}
            Map<String,Long> remaining=new LinkedHashMap<>(),additions=new LinkedHashMap<>();Map<String,MaterialContainer.Key> items=new LinkedHashMap<>();int[] removals=new int[keys.length];
            for(Map.Entry<String,Long> need:needs.entrySet()){MaterialContainer.Entry stock=container.entry(need.getKey());long stored=stock==null?0:stock.count;remaining.put(need.getKey(),need.getValue()>stored?Math.subtractExact(need.getValue(),stored):0L);}
            for(int slot=0;slot<keys.length;slot++)if(keys[slot]!=null&&sizes[slot]>0){String exact=keys[slot].key;long left=remaining.getOrDefault(exact,0L);int count=(int)Math.min(left,sizes[slot]);if(count==0)continue;removals[slot]=count;remaining.put(exact,Math.subtractExact(left,count));additions.put(exact,Math.addExact(additions.getOrDefault(exact,0L),count));items.put(exact,keys[slot]);planned=Math.addExact(planned,count);}
            for(Map.Entry<String,Long> addition:additions.entrySet())container.checkAdd(items.get(addition.getKey()),addition.getValue());Math.addExact(container.revision(),additions.size());Math.incrementExact(now.revision);
            if(planned==0)return result(id,Materials.Code.OK,0,0,"当前背包没有可按缺额投入的物品");
            started=true;for(int slot=0;slot<removals.length;slot++)if(removals[slot]>0){ItemStack stack=player.inventory.mainInventory[slot];stack.stackSize-=removals[slot];if(stack.stackSize==0)player.inventory.mainInventory[slot]=null;}
            for(Map.Entry<String,Long> addition:additions.entrySet()){container.add(items.get(addition.getKey()),addition.getValue());moved=Math.addExact(moved,addition.getValue());}
            player.inventory.markDirty();player.inventoryContainer.detectAndSendChanges();service.changedMaterials(id);return result(id,Materials.Code.OK,moved,planned,"已按当前缺额投入背包材料；随正常存档保存");
        }catch(IOException|RuntimeException failure){if(started)service.changedMaterials(id);ServerRuntime.LOG.error("materials auto_settlement_failed instance="+id,failure);return result(id,started?Materials.Code.UNKNOWN:Materials.Code.INVALID,moved,planned,started?"结果未确认，请查询真实背包与库存；不会自动重试":"物品或数量校验失败，尚未投入");}
    }
    private static boolean sameKey(MaterialContainer.Key a,MaterialContainer.Key b){return a.key.equals(b.key)&&a.identity.equals(b.identity)&&a.damage==b.damage&&java.util.Arrays.equals(a.tag(),b.tag());}
    private Materials.Result result(UUID id,Materials.Code code,long moved,long requested,String message){InstanceDirectory.Detail detail=service.detail(id);return new Materials.Result(id,code,moved,requested,detail==null?0:inventory(id).revision(),message);}
    public InstanceDirectory.Result cancel(UUID id,InstanceDirectory.Actor actor,UUID operation,long revision,boolean administrator,boolean force,EntityPlayerMP player){
        if(schedule==null||player==null)return new InstanceDirectory.Result(InstanceDirectory.Code.OCCUPIED,"取消收尾尚未就绪",service.detail(id));InstanceDirectory.Result accepted=service.model().startDeletion(id,actor,operation,revision,administrator);if(accepted.code!=InstanceDirectory.Code.ACCEPTED)return accepted;
        Deletion deletion=new Deletion(id,(WorldServer)player.worldObj,player.posX,player.posY,player.posZ,force||administrator);deletions.put(id,deletion);
        try{service.stopForDeletion(id);schedule.accept(deletion);}catch(RuntimeException failure){deletions.remove(id);service.model().endDeletion(id,false);ServerRuntime.LOG.error("materials cancel_start_failed instance="+id,failure);return new InstanceDirectory.Result(InstanceDirectory.Code.SCAN_FAILED,"取消未能接管，实例与剩余物品保留",service.detail(id));}
        if(!service.scanning(id)&&!inventory(id).empty()&&!deletion.force){deletion.finish(false);return new InstanceDirectory.Result(InstanceDirectory.Code.NEEDS_FORCE,"扫描已停止；容器非空，需确认强制取消并在接管位置掉落",service.detail(id));}return accepted;
    }
    private final class Deletion implements JobScheduler.Job {
        final UUID id;final WorldServer world;final double x,y,z;final boolean force;final long start=System.nanoTime();boolean done;
        Deletion(UUID id,WorldServer world,double x,double y,double z,boolean force){this.id=id;this.world=world;this.x=x;this.y=y;this.z=z;this.force=force;ServerRuntime.LOG.info("materials cancel_start instance={} force={} dimension={} x={} y={} z={}",id,force,world.provider.dimensionId,x,y,z);}
        public JobStep advance(long deadline){
            if(done||closed)return JobStep.DONE;if(service.scanning(id))return JobStep.CONTINUE;MaterialContainer container=inventory(id);if(container.empty()){finish(true);return JobStep.DONE;}if(!force){finish(false);return JobStep.DONE;}
            try{
                MaterialContainer.Entry entry=container.first();ItemStack prototype=ForgeMaterialItems.stack(entry.item.identity,entry.item.damage,entry.item.tag(),1);int count=(int)Math.min(entry.count,prototype.getMaxStackSize());if(count<=0)throw new IOException("掉落堆叠数量无效");prototype.stackSize=count;EntityItem entity=new EntityItem(world,x,y,z,prototype);// 每堆只更新权威库存；正常存档和终态统一快照，避免掉落预算被整库复制吞噬。
                Math.addExact(container.revision(),2);container.remove(entry.item.key,count);boolean spawned;
                spawned=world.spawnEntityInWorld(entity);
                if(!spawned){container.add(entry.item,count);finish(false);ServerRuntime.LOG.warn("materials cancel_spawn_rejected instance={} remaining_items=true",id);return JobStep.DONE;}return JobStep.CONTINUE;
            }catch(IOException|RuntimeException failure){ServerRuntime.LOG.error("materials cancel_unknown instance="+id+" elapsed_ms="+(System.nanoTime()-start)/1000000,failure);finish(false);return JobStep.DONE;}
        }
        void finish(boolean remove){if(done)return;done=true;deletions.remove(id);service.model().endDeletion(id,remove);if(remove)service.removedAfterMaterials(id);ServerRuntime.LOG.info("materials cancel_result instance={} removed={} elapsed_ms={}",id,remove,(System.nanoTime()-start)/1000000);}
    }
    private static UUID artifact(Path path){return path==null?null:UUID.fromString(path.getFileName().toString().replace(".scan",""));}
    public void query(UUID id,UUID expectedArtifact,String cursor,String query,UUID connection,AtomicBoolean active,EntityPlayerMP player,Consumer<Materials.Page> reply){
        if(closed||!service.ready())throw new IllegalStateException("材料服务未就绪");InstanceDirectory.Detail detail=service.detail(id);if(detail==null)throw new IllegalArgumentException("实例不存在");
        if(reading.contains(connection)||reading.size()>=128)throw new IllegalStateException("该连接材料读取尚未收尾或后台查询已满");
        final List<Materials.Source> sources;try{sources=sources(player);}catch(IOException e){throw new IllegalStateException("背包来源读取失败",e);}
        MaterialContainer inventory=inventory(id);long revision=inventory.revision();Map<String,MaterialContainer.Entry> stock=inventory.snapshot();club.heiqi.qz_architect.core.construction.BuildJob job=service.constructionJob(id);Path path=job!=null&&job.state()==club.heiqi.qz_architect.core.construction.BuildJob.State.RUNNING?job.path():service.completedScan(id);UUID artifact=detail.facts.round==null?artifact(path):detail.facts.round;final long boundary=job!=null&&job.state()==club.heiqi.qz_architect.core.construction.BuildJob.State.RUNNING?job.boundary():-1;final long[] counts=boundary>=0?job.counts():null;final long cells=boundary>=0?job.cells():0;
        boolean known=path!=null&&(detail.facts.scan==InstanceFacts.Scan.COMPLETE||boundary>0);ScanResults.Availability availability=known?ScanResults.Availability.READY:detail.facts.scan==InstanceFacts.Scan.RUNNING||detail.facts.scan==InstanceFacts.Scan.STOPPING?ScanResults.Availability.RUNNING:ScanResults.Availability.UNAVAILABLE;
        if(expectedArtifact!=null&&!expectedArtifact.equals(artifact)){known=false;availability=ScanResults.Availability.STALE;}
        club.heiqi.qz_architect.core.construction.RoundProgress liveProgress=service.constructionProgress(id);final club.heiqi.qz_architect.core.construction.RoundProgress.Snapshot progress=liveProgress==null?null:liveProgress.snapshot();
        final boolean needKnown=known;final ScanResults.Availability status=availability;final String after=cursor==null?"":cursor,search=(query==null?"":query).toLowerCase(java.util.Locale.ROOT);final long started=System.nanoTime();reading.add(connection);
        ServerRuntime.LOG.info("materials query_start instance={} artifact={} cursor={} connection={}",id,artifact,after,connection);
        try{service.worker().execute(()->{
            List<Materials.Row> rows=new ArrayList<>();boolean more=false;String next=after,message="";ScanResults.Availability resultStatus=status;boolean valid=needKnown;
            try{
                club.heiqi.qz_architect.storage.construction.MaterialSummaryReader.Summary summary=club.heiqi.qz_architect.storage.construction.MaterialSummaryReader.read(needKnown?path:null,detail.facts,stock,after,search,material->new MaterialContainer.Key(ForgeMaterialItems.key(material.identity,material.damage,null),material.identity,material.damage,null),active::get,progress,boundary,progress==null?0:progress.rows,cells,counts);
                rows=summary.rows;more=summary.more;next=summary.cursor;
            }catch(IOException|RuntimeException failure){
                if(active.get())try{club.heiqi.qz_architect.storage.construction.MaterialSummaryReader.Summary fallback=club.heiqi.qz_architect.storage.construction.MaterialSummaryReader.read(null,detail.facts,stock,after,search,material->new MaterialContainer.Key(ForgeMaterialItems.key(material.identity,material.damage,null),material.identity,material.damage,null),active::get);rows=fallback.rows;more=fallback.more;next=fallback.cursor;}catch(IOException|RuntimeException invalid){rows=java.util.Collections.emptyList();more=false;resultStatus=ScanResults.Availability.FAILED;message="查询未能取得一致库存快照，请刷新；尚未执行物品转移";ServerRuntime.LOG.warn("materials inventory_query_failure instance="+id,invalid);}
                valid=false;if(resultStatus!=ScanResults.Availability.FAILED){resultStatus=ScanResults.Availability.UNAVAILABLE;message="需求校验失败；以下库存仍可取，原因见日志";}ServerRuntime.LOG.warn("materials query_failure instance="+id+" artifact="+artifact+" elapsed_ms="+(System.nanoTime()-started)/1000000,failure);
            }
            final List<Materials.Row> resultRows=rows;final boolean resultMore=more,resultValid=valid;final String resultNext=next,resultMessage=message;final ScanResults.Availability resultAvailability=resultStatus;
            service.hostMailbox().accept(()->{
                reading.remove(connection);if(closed||!service.ready()||!active.get()){ServerRuntime.LOG.info("materials late_drop instance={} elapsed_ms={}",id,(System.nanoTime()-started)/1000000);return;}
                InstanceDirectory.Detail now=service.detail(id);if(now==null){reply.accept(new Materials.Page(id,artifact,revision,detail.facts.revision,ScanResults.Availability.NOT_FOUND,false,false,false,true,"","实例已移除","",java.util.Collections.emptyList(),java.util.Collections.emptyList()));return;}
                boolean stale=inventory(id).revision()!=revision||now.facts.revision!=detail.facts.revision||progress!=null&&(service.constructionProgress(id)==null||service.constructionProgress(id).snapshot().revision!=progress.revision);
                Materials.Page page=new Materials.Page(id,artifact,revision,detail.facts.revision,stale?ScanResults.Availability.STALE:resultAvailability,stale?false:resultValid,stale?false:resultMore,!stock.isEmpty(),service.model().deleting(id)||now.operation!=null||now.facts.containerLocked,resultNext,stale?"事实或库存已变化，请刷新":resultMessage,service.persistenceProblem(),stale?java.util.Collections.emptyList():resultRows,sources);
                ServerRuntime.LOG.info("materials query_result instance={} status={} rows={} revision={} elapsed_ms={}",id,page.availability,page.rows.size(),revision,(System.nanoTime()-started)/1000000);reply.accept(page);
            });
        });}catch(RuntimeException rejection){reading.remove(connection);ServerRuntime.LOG.warn("materials query_rejected instance="+id,rejection);throw rejection;}
    }
    public void close(){closed=true;for(Deletion deletion:new ArrayList<>(deletions.values()))deletion.finish(false);reading.clear();}
}