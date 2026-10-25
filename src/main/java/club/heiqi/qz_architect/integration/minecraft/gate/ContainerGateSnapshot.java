package club.heiqi.qz_architect.integration.minecraft.gate;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import net.minecraft.block.Block;

import club.heiqi.qz_architect.blueprint.model.ContentId;
import club.heiqi.qz_architect.blueprint.projection.BudgetIdentity;

/** 一代规则会话的不可取消安全事实；查询不再调用可变全局贡献者。 */
public final class ContainerGateSnapshot {
    private final Map<Block, Integer> masks = new IdentityHashMap<>();
    private final String signature;

    ContainerGateSnapshot(Map<ContentId, Block> blocks, List<ContainerGateAdapter> contributors, String semantics) {
        List<String> facts = new ArrayList<>();
        facts.add("container-gate-snapshot:v1:unknown-is-container");
        facts.add(semantics == null ? "unsigned-gate:" + UUID.randomUUID() : semantics);
        for (Map.Entry<ContentId, Block> entry : blocks.entrySet()) {
            int mask = 0;
            for (int metadata = 0; metadata < 16; metadata++) {
                for (ContainerGateAdapter contributor : contributors) {
                    if (contributor.isContainer(entry.getValue(), metadata)) {
                        mask |= 1 << metadata;
                        break;
                    }
                }
            }
            masks.put(entry.getValue(), Integer.valueOf(mask));
            facts.add(entry.getKey() + ":" + mask);
        }
        Collections.sort(facts);
        signature = BudgetIdentity.fingerprint(facts);
    }

    public boolean isContainer(Block block, int metadata) {
        if (block == null) return false;
        Integer mask = masks.get(block);
        // 未观察过的扩展 metadata 无法证明非容器；保守门控不授予任何计价或施工资格。
        return mask == null || metadata < 0 || metadata >= 16 || (mask.intValue() & (1 << metadata)) != 0;
    }

    public String signature() { return signature; }
}
