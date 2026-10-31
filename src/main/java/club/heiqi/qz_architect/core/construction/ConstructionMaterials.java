package club.heiqi.qz_architect.core.construction;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

import club.heiqi.qz_architect.core.instance.MaterialContainer;

/** 内部结算直接使用权威容器，玩家存取由容器锁管理；按平台明确用量结算，未知结果由作业保留预扣并单列。 */
public final class ConstructionMaterials implements BuildJob.Materials {

    private final MaterialContainer container;
    private final Function<ConstructionData.Material, MaterialContainer.Key> identities;

    public ConstructionMaterials(MaterialContainer container,
        Function<ConstructionData.Material, MaterialContainer.Key> identities) {
        this.container = Objects.requireNonNull(container);
        this.identities = Objects.requireNonNull(identities);
    }

    private Map<String, MaterialContainer.Entry> collect(Iterable<ConstructionData.Material> items) {
        Map<String, MaterialContainer.Entry> totals = new LinkedHashMap<>();
        for (ConstructionData.Material item : items) {
            MaterialContainer.Key key = identities.apply(item);
            MaterialContainer.Entry prior = totals.get(key.key);
            if (prior != null && (!prior.item.identity.equals(key.identity) || prior.item.damage != key.damage
                || !java.util.Arrays.equals(prior.item.tag(), key.tag())))
                throw new IllegalArgumentException("材料精确身份冲突");
            totals.put(
                key.key,
                new MaterialContainer.Entry(key, Math.addExact(prior == null ? 0 : prior.count, item.count)));
        }
        return totals;
    }

    @Override
    public boolean available(ConstructionCapability.Action action) {
        Map<String, MaterialContainer.Entry> need = collect(action.materials);
        Math.addExact(container.revision(), need.size());
        for (MaterialContainer.Entry entry : need.values()) {
            MaterialContainer.Entry stored = container.entry(entry.item.key);
            if (stored == null || stored.count < entry.count) return false;
            if (!stored.item.identity.equals(entry.item.identity) || stored.item.damage != entry.item.damage
                || !java.util.Arrays.equals(stored.item.tag(), entry.item.tag()))
                throw new IllegalArgumentException("材料容器身份冲突");
        }
        return true;
    }

    @Override
    public void debit(ConstructionCapability.Action action) {
        if (!available(action)) throw new IllegalStateException("材料在预扣前不足");
        for (MaterialContainer.Entry entry : collect(action.materials).values())
            container.remove(entry.item.key, entry.count);
    }

    @Override
    public void settle(ConstructionCapability.Action action, ConstructionCapability.Outcome outcome) {
        if (outcome.disposition == ConstructionCapability.Disposition.UNKNOWN)
            throw new IllegalArgumentException("未知结果不得自动结算");
        Map<String, MaterialContainer.Entry> debited = collect(action.materials), used = collect(outcome.used),
            refund = collect(outcome.returned);
        for (MaterialContainer.Entry usage : used.values()) {
            MaterialContainer.Entry debit = debited.get(usage.item.key);
            if (debit == null || usage.count > debit.count
                || !debit.item.identity.equals(usage.item.identity)
                || debit.item.damage != usage.item.damage
                || !java.util.Arrays.equals(debit.item.tag(), usage.item.tag()))
                throw new IllegalArgumentException("实际用量超出预扣");
        }
        for (MaterialContainer.Entry debit : debited.values()) {
            MaterialContainer.Entry usage = used.get(debit.item.key);
            long unused = debit.count - (usage == null ? 0 : usage.count);
            if (unused > 0) {
                MaterialContainer.Entry returns = refund.get(debit.item.key);
                refund.put(
                    debit.item.key,
                    new MaterialContainer.Entry(
                        debit.item,
                        Math.addExact(returns == null ? 0 : returns.count, unused)));
            }
        }
        Math.addExact(container.revision(), refund.size());
        for (MaterialContainer.Entry entry : refund.values()) container.checkAdd(entry.item, entry.count);
        for (MaterialContainer.Entry entry : refund.values()) container.add(entry.item, entry.count);
    }
}
