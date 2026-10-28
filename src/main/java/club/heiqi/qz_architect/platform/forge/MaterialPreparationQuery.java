package club.heiqi.qz_architect.platform.forge;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.material.MaterialPreparation;
import club.heiqi.qz_architect.core.tool.SingleplayerSession.Outcome;
import net.minecraft.entity.player.EntityPlayerMP;

/** 每次后台读取一页，宿主补全数量后筛选；空匹配页继续异步推进，内存只保留一页。 */
final class MaterialPreparationQuery {
    private final MaterialDemandService demands;
    private final InstanceMaterialService supply;
    private final Supplier<InstanceFacts> current;
    private final InstanceFacts fixed;
    private final EntityPlayerMP player;
    private final Path card;
    private final BooleanSupplier locked;
    private final long revision;
    MaterialPreparationQuery(MaterialDemandService demands,InstanceMaterialService supply,Supplier<InstanceFacts> current,
            EntityPlayerMP player,Path card,BooleanSupplier locked){
        this.demands=demands;this.supply=supply;this.current=current;this.player=player;this.card=card;this.locked=locked;
        fixed=current.get();revision=supply.revision(fixed);
        if(!fixed.contentAvailable())throw new IllegalArgumentException("实例内容不可用："+fixed.contentProblem);
    }
    void read(String query,MaterialPreparation.Filter filter,String cursor,Consumer<Outcome<MaterialPreparation.Page>> reply){
        java.util.Objects.requireNonNull(filter);
        demands.preparation(card,fixed.content,query,cursor,outcome->{
            if(!outcome.success()){reply.accept(Outcome.failed(outcome.error));return;}
            try{
                InstanceFacts facts=current.get();
                if(facts.revision!=fixed.revision||!facts.content.equals(fixed.content)||!facts.contentAvailable()||supply.revision(facts)!=revision)
                    throw new IllegalArgumentException("实例或库存已变化，请刷新备料卡片");
                List<MaterialPreparation.Item> rows=supply.preparation(facts,player,outcome.value,filter);
                String next=outcome.value.demand.nextCursor;
                if(rows.isEmpty()&&next!=null){read(query,filter,next,reply);return;}
                reply.accept(Outcome.ok(new MaterialPreparation.Page(rows,revision,outcome.value.demand.unresolved,locked.getAsBoolean(),next)));
            }catch(IOException failure){
                ServerRuntime.LOG.error("实例备料读取失败 instance="+fixed.id,failure);
                reply.accept(Outcome.failed("实例备料读取失败："+failure.getMessage()));
            }catch(IllegalArgumentException failure){reply.accept(Outcome.failed(failure.getMessage()));}
        });
    }
}
