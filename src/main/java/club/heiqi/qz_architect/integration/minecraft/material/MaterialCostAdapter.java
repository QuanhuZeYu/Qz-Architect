package club.heiqi.qz_architect.integration.minecraft.material;

import java.io.IOException;

import club.heiqi.qz_architect.integration.minecraft.LegacyBlockStateAdapter.ResolvedState;
import net.minecraft.item.Item;

/**
 * 材料成本适配的<b>扩展点契约</b>：把"这一格该收什么物品"从核心硬编码表里交出去。
 *
 * <p><b>为什么需要这一层</b>：材料成本原本是一张写死在 {@code PlacementItemCostResolver} 里的
 * 原版映射表（草方块→泥土、双台阶→单台阶、门→门物品、点燃变体→未点燃变体……）。用户裁定②要求
 * "模组方块用类似插件注入的通道、尽可能多的动态化"。而 1.7.10 里**模组方块需要重映射物品形态是
 * 常见情形**（自定义 ItemBlock、多格方块只收一份、机器用合成件计价等）——没有这一层，整合包作者
 * 想改计价就只能改核心代码，与裁定②冲突。</p>
 *
 * <p><b>只决定"物品 + 损害值"，不决定 NBT 策略</b>：容器方块的 NBT 剥离属于<b>信任边界</b>
 * （防止反复放置复制容器内容，见 {@code VanillaContainerBlocks} 与模式适配器），不是计价问题，
 * 因此仍由核心统一处理。插件若也想改 NBT 语义，应通过模式与门控扩展点（容器门控的查询入口是
 * {@code ContainerGateAdapters}，不是 {@code VanillaContainerBlocks}），而不是在这里开口子。</p>
 *
 * <p><b>没有"不支持"第三态</b>：注册即代表"这个内容 ID 的计价我负责"。想对某些方块保持原版行为，
 * 就不要为它们注册——这与状态适配扩展点（插件可明确说不支持）刻意不同，因为计价不需要"我接管了
 * 但处理不了"这种中间态：接管者总能给出一个价格。</p>
 */
public interface MaterialCostAdapter extends club.heiqi.qz_architect.blueprint.adapter.BudgetSemanticContributor {

    /**
     * 解析一格的物品成本。
     *
     * @param state 已解析的方块与 metadata
     * @return 成本（免费或某个物品）
     * @throws IOException 状态损坏、或计价所需的注册表信息读不出来
     */
    Result resolve(ResolvedState state) throws IOException;

    /** @return 适配器的稳定标识；<b>请同时覆写 {@code toString()} 返回同一个值</b>（诊断快照与冲突报错读的是 {@code toString()}，见 {@code AdapterRegistry} 的类注释） */
    String id();

    /** 一次计价的结果：免费，或"物品 + 损害值"。 */
    final class Result {

        private static final Result FREE = new Result(null, 0);

        private final Item item;
        private final int damage;

        private Result(Item item, int damage) {
            this.item = item;
            this.damage = damage;
        }

        /**
         * @param item   所需物品（不得为 null）
         * @param damage 物品损害值（≥0）
         * @return 计价结果
         */
        public static Result of(Item item, int damage) {
            if (item == null) {
                throw new IllegalArgumentException("Priced material cost needs an item; use free() instead");
            }
            if (damage < 0) {
                throw new IllegalArgumentException("Material cost damage must not be negative: " + damage);
            }
            return new Result(item, damage);
        }

        /** @return 该格免费（无需求、不消耗） */
        public static Result free() {
            return FREE;
        }

        /** @return 是否免费 */
        public boolean isFree() {
            return item == null;
        }

        /**
         * @return 所需物品
         * @throws IllegalStateException 免费时调用
         */
        public Item getItem() {
            if (item == null) {
                throw new IllegalStateException("Free material cost has no item");
            }
            return item;
        }

        /**
         * @return 物品损害值
         * @throws IllegalStateException 免费时调用
         */
        public int getDamage() {
            if (item == null) {
                throw new IllegalStateException("Free material cost has no damage");
            }
            return damage;
        }
    }
}
