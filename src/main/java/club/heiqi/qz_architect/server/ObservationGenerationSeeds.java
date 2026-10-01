package club.heiqi.qz_architect.server;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

import club.heiqi.qz_architect.network.ConnectionEpoch;

/**
 * 每投影的单调观察代水位：观察面卸载 / 重装或 MOVE 后，新代必须严格前滚。
 *
 * <p><b>为什么需要它</b>：观察面是懒装配的，投影移动或装配失败后会先卸载再重装。如果重装回到
 * {@link ObservationGeneration#initial(long, long, ConnectionEpoch)}，observationGeneration / chunkEpoch /
 * batch 会一起回退，之前发出的旧回包就会被新代 {@code accepts} 重新接受——读数与失效水位随之失真。</p>
 *
 * <p><b>水位在安装与卸载两端记录</b>：区块 / 单格 / 规则 / 连接换代都直接推进当前代，不经过安装路径。
 * 若只在安装时读取水位，卸载路径上的推进就会丢失；因此注册表在安装成功后记一次，并在
 * {@code resetObservation} 卸载前再记一次当前代。</p>
 *
 * <p><b>跨世界不复用</b>：水位属于当前世界会话，换世界或停机必须 {@link #clear()}；否则新世界里复用的
 * 投影 id 会继承旧世界的代，把"尚未观察"错当成"旧代仍可接受"。</p>
 */
final class ObservationGenerationSeeds {

    private final Map<Long, ObservationGeneration> seeds = new LinkedHashMap<Long, ObservationGeneration>();

    /** 记录一次观察已经到达的代水位；只前进不回退。 */
    void record(long projectionId, ObservationGeneration generation) {
        if (generation == null) {
            return;
        }
        Long key = Long.valueOf(projectionId);
        ObservationGeneration current = seeds.get(key);
        if (current == null || generation.compareTo(current) > 0) {
            seeds.put(key, generation);
        }
    }

    /**
     * 下一次安装要使用的观察代：首次安装用 {@code initial}，重装从已记录水位严格前滚。
     *
     * <p>{@code nextTarget} + {@code nextConnection} 让目标 / 观察 / 区块 / 批次四路水位同时前滚，
     * 旧代回包必然被新代拒绝；规则修订号不同时再叠加 {@code nextRules}。</p>
     *
     * @param ruleRevision 当前内容规则修订号
     * @param epoch        装配观察面时本维度在线玩家的连接代
     */
    ObservationGeneration next(long projectionId, long ruleRevision, ConnectionEpoch epoch) {
        Objects.requireNonNull(epoch, "epoch");
        ObservationGeneration previous = seeds.get(Long.valueOf(projectionId));
        if (previous == null) {
            return ObservationGeneration.initial(1L, ruleRevision, epoch);
        }
        ObservationGeneration next = previous.nextTarget().nextConnection(epoch);
        return next.ruleGeneration() == ruleRevision ? next : next.nextRules(ruleRevision);
    }

    /** 换世界会话 / 停机：水位不得跨世界复用。 */
    void clear() {
        seeds.clear();
    }
}
