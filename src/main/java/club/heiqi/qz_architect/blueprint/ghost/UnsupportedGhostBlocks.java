package club.heiqi.qz_architect.blueprint.ghost;

import java.util.HashSet;
import java.util.Objects;
import java.util.Set;

import club.heiqi.qz_architect.blueprint.model.ContentId;

/**
 * 「这个方块在这个渲染类型下没有精确适配器」的记账：每一对只该报一次。
 *
 * <p><b>键为什么是渲染类型 + 内容 ID</b>：这两项合起来才唯一确定"哪个方块走不了精确模型"。
 * 两边都缺一不可，而它们各自出错的方式正好相反——</p>
 *
 * <ul>
 *   <li>只按内容 ID：同一方块的每个状态各报一条。实机一次预览打了 45 行，其中 8 行是不同 level 的
 *       岩浆，而 {@code BlueprintState.toString()} 只打属性个数不打印属性值，看起来像同一行重复。</li>
 *   <li>只按渲染类型：把不同方块一并静音。渲染类型不区分方块——流体（4）下面同时住着 lava、water、
 *       flowing_lava、flowing_water（同一份实机日志里三种同框），收敛后只有第一个会留下，
 *       而这条日志是"哪些方块缺精确模型"的唯一线索。</li>
 * </ul>
 *
 * <p>放在 core 包是因为它只需要"渲染类型 + 内容 ID"这两种值，能在纯 JVM 里压住上面两条边界。</p>
 */
public final class UnsupportedGhostBlocks {

    private final Set<Key> reported = new HashSet<Key>();

    /**
     * @param renderType 渲染类型（{@code Block#getRenderType()}）
     * @param type       方块的内容 ID
     * @return 这一对是不是第一次出现（true 表示调用方该打日志）
     */
    public boolean firstTime(int renderType, ContentId type) {
        return reported.add(new Key(renderType, type));
    }

    /** @return 已经记过多少对（读作用：运维与用例据此观察记账是否发生） */
    public int size() {
        return reported.size();
    }

    private static final class Key {

        private final int renderType;
        private final ContentId type;

        private Key(int renderType, ContentId type) {
            this.renderType = renderType;
            this.type = Objects.requireNonNull(type, "type");
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof Key)) {
                return false;
            }
            Key that = (Key) other;
            return renderType == that.renderType && type.equals(that.type);
        }

        @Override
        public int hashCode() {
            return 31 * renderType + type.hashCode();
        }
    }
}
