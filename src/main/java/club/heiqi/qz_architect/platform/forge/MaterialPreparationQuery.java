package club.heiqi.qz_architect.platform.forge;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

import net.minecraft.entity.player.EntityPlayerMP;

import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.qz_architect.core.material.MaterialPreparation;
import club.heiqi.qz_architect.core.tool.SingleplayerSession.Outcome;

/** 部分材料持续交付下界；最终空匹配页才继续翻页，库存变化终止当前订阅。 */
final class MaterialPreparationQuery implements MaterialDemandService.Subscription {

    private final MaterialDemandService demands;
    private final InstanceMaterialService supply;
    private final Supplier<InstanceFacts> current;
    private final InstanceFacts fixed;
    private final EntityPlayerMP player;
    private final Path card;
    private final BooleanSupplier locked;
    private final long revision;
    private volatile MaterialDemandService.Subscription reading;
    private volatile boolean finished;

    MaterialPreparationQuery(MaterialDemandService demands, InstanceMaterialService supply,
        Supplier<InstanceFacts> current, EntityPlayerMP player, Path card, BooleanSupplier locked) {
        this.demands = demands;
        this.supply = supply;
        this.current = current;
        this.player = player;
        this.card = card;
        this.locked = locked;
        fixed = current.get();
        revision = supply.revision(fixed);
        if (!fixed.contentAvailable()) throw new IllegalArgumentException("实例内容不可用：" + fixed.contentProblem);
    }

    MaterialDemandService.Subscription read(String query, MaterialPreparation.Filter filter, String cursor,
        Consumer<Outcome<MaterialPreparation.Page>> reply) {
        java.util.Objects.requireNonNull(filter);
        if (finished) return this;
        MaterialDemandService.Subscription subscription = demands
            .preparation(card, fixed.content, query, cursor, outcome -> {
                if (finished) return;
                if (!outcome.success()) {
                    fail(outcome.error, reply);
                    return;
                }
                MaterialPreparation.Page result;
                String next;
                try {
                    InstanceFacts facts = current.get();
                    if (facts.revision != fixed.revision || !facts.content.equals(fixed.content)
                        || !facts.contentAvailable()
                        || supply.revision(facts) != revision) throw new IllegalArgumentException("实例或库存已变化，请刷新备料卡片");
                    MaterialDemand.Page demand = outcome.value.demand;
                    // 未完成项的 missing==0 只说明当前下界已覆盖，不能进入 READY 或承诺备齐。
                    List<MaterialPreparation.Item> source = supply
                        .preparation(facts, player, outcome.value, MaterialPreparation.Filter.ALL);
                    List<MaterialPreparation.Item> rows = new ArrayList<>(source.size());
                    for (MaterialPreparation.Item item : source) {
                        MaterialPreparation.Item value = demand.complete ? item
                            : new MaterialPreparation.Item(item.material, item.key, item.stored, item.available, false);
                        if (filter.accepts(value)) rows.add(value);
                    }
                    next = demand.nextCursor;
                    result = new MaterialPreparation.Page(
                        rows,
                        revision,
                        demand.unresolved,
                        locked.getAsBoolean(),
                        next,
                        demand.complete,
                        demand.revision,
                        demand.processedCells,
                        demand.totalCells,
                        demand.processedExtras,
                        demand.totalExtras,
                        demand.processedMergeRows);
                } catch (IOException failure) {
                    ServerRuntime.LOG.error("实例备料读取失败 instance=" + fixed.id, failure);
                    fail("实例备料读取失败：" + failure.getMessage(), reply);
                    return;
                } catch (IllegalArgumentException failure) {
                    fail(failure.getMessage(), reply);
                    return;
                }
                if (result.complete && result.rows.isEmpty() && next != null) {
                    reading = null;
                    read(query, filter, next, reply);
                    return;
                }
                if (result.complete) {
                    finished = true;
                    reading = null;
                }
                reply.accept(Outcome.ok(result));
            });
        // 队满会同步回执失败，不能把已结束查询重新保留为活动订阅。
        reading = subscription;
        if (finished) {
            reading = null;
            subscription.close();
        }
        return this;
    }

    @Override
    public void close() {
        finished = true;
        MaterialDemandService.Subscription subscription = reading;
        reading = null;
        if (subscription != null) subscription.close();
    }

    private void fail(String problem, Consumer<Outcome<MaterialPreparation.Page>> reply) {
        if (finished) return;
        finished = true;
        if (reading != null) reading.close();
        reading = null;
        reply.accept(Outcome.failed(problem));
    }
}
