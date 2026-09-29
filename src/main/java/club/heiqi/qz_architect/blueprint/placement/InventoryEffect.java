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
    /** 本次是否真的进入了扣款；未扣款的三种去向都不带任何计数。 */
    public enum Disposition {
        /** 已扣款并尝试；计数与 unknown 描述回执。 */
        CHARGED,
        /** 世界已满足目标，不扣款、不写入。 */
        ALREADY_SATISFIED,
        /** B 不足以支付，不扣款、不写入，等待补料。 */
        AWAITING_MATERIAL,
        /** 目标不属于此适配器可证明的效果（如非源流体），不扣款、不写入。 */
        NOT_APPLICABLE
    }

    private final TransferKey key;
    private final Disposition disposition;
    private final Map<MaterialIdentity, Long> confirmed;
    private final Map<MaterialIdentity, Long> provenNoEffect;
    private final boolean unknown;

    public InventoryEffect(TransferKey key, Map<MaterialIdentity, Long> confirmed,
        Map<MaterialIdentity, Long> provenNoEffect, boolean unknown) {
        this(key, Disposition.CHARGED, confirmed, provenNoEffect, unknown);
    }

    private InventoryEffect(TransferKey key, Disposition disposition, Map<MaterialIdentity, Long> confirmed,
        Map<MaterialIdentity, Long> provenNoEffect, boolean unknown) {
        this.key = Objects.requireNonNull(key, "key");
        this.disposition = Objects.requireNonNull(disposition, "disposition");
        this.confirmed = copyCounts(confirmed, "confirmed");
        this.provenNoEffect = copyCounts(provenNoEffect, "provenNoEffect");
        this.unknown = unknown;
    }

    /** 未扣款的去向：没有任何计数，也不是未知。 */
    public static InventoryEffect notCharged(TransferKey key, Disposition disposition) {
        if (disposition == Disposition.CHARGED) {
            throw new IllegalArgumentException("A charged effect must carry its evidence");
        }
        Map<MaterialIdentity, Long> none = Collections.emptyMap();
        return new InventoryEffect(key, disposition, none, none, false);
    }

    public TransferKey key() { return key; }
    public TransferKey getKey() { return key; }
    public Disposition disposition() { return disposition; }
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
