package club.heiqi.qz_architect.blueprint.placement;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.projection.InventoryAction;
import club.heiqi.qz_architect.blueprint.projection.MaterialIdentity;
import club.heiqi.qz_architect.blueprint.projection.TransferKey;

/** 一次安装单元产生的交付/无效果证据；返回物 RECLAIM 不混入 confirmed。 */
public final class InventoryEffect {
    private final TransferKey key;
    private final Map<MaterialIdentity, Long> confirmed;
    private final Map<MaterialIdentity, Long> provenNoEffect;
    private final boolean unknown;

    public InventoryEffect(TransferKey key, Map<MaterialIdentity, Long> confirmed,
        Map<MaterialIdentity, Long> provenNoEffect, boolean unknown) {
        this.key = Objects.requireNonNull(key, "key");
        this.confirmed = copyCounts(confirmed, "confirmed");
        this.provenNoEffect = copyCounts(provenNoEffect, "provenNoEffect");
        this.unknown = unknown;
    }
    public TransferKey key() { return key; }
    public TransferKey getKey() { return key; }
    public Map<MaterialIdentity, Long> confirmed() { return confirmed; }
    public Map<MaterialIdentity, Long> getConfirmed() { return confirmed; }
    public Map<MaterialIdentity, Long> provenNoEffect() { return provenNoEffect; }
    public Map<MaterialIdentity, Long> getProvenNoEffect() { return provenNoEffect; }
    public boolean unknown() { return unknown; }
    public boolean isUnknown() { return unknown; }
    public InventoryAction deliveryAction() { return InventoryAction.DELIVERY; }
    public InventoryAction reclaimAction() { return InventoryAction.RECLAIM; }

    private static Map<MaterialIdentity, Long> copyCounts(Map<MaterialIdentity, Long> values, String name) {
        Objects.requireNonNull(values, name);
        LinkedHashMap<MaterialIdentity, Long> copy = new LinkedHashMap<MaterialIdentity, Long>();
        for (Map.Entry<MaterialIdentity, Long> entry : values.entrySet()) {
            MaterialIdentity identity = Objects.requireNonNull(entry.getKey(), name + " identity");
            Long amount = Objects.requireNonNull(entry.getValue(), name + " amount");
            if (amount.longValue() <= 0L) throw new IllegalArgumentException(name + " amounts must be positive");
            if (copy.put(identity, amount) != null) throw new IllegalArgumentException("Duplicate " + name + " identity");
        }
        return Collections.unmodifiableMap(copy);
    }
}
