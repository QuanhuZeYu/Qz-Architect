package club.heiqi.qz_architect.integration.minecraft;

import java.util.Collections;
import java.util.List;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.model.TileEntityData;
import net.minecraft.block.Block;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.world.WorldServer;

/**
 * 蓝图放置事务的按 GameType 行为。
 *
 * <ul>
 * <li>{@link #canEditAt}：PREFLIGHT 期间逐位置调用（只有 ADVENTURE 执行原版
 * {@code canPlayerEdit} 规则）。</li>
 * <li>{@link #preflightInventory}：PREFLIGHT 结束时针对聚合后的需求清单调用一次；
 * 判定不充足时以 NOT_ENOUGH_ITEMS 使任务在产生任何世界写入之前失败。</li>
 * <li>{@link #consume}：在 NOTIFY 遍历完成之后、complete(SUCCESS) 之前调用；实现必须在
 * 扣减前重新校验完整需求，并在失败时还原已扣减的槽位（仅为防御性：PREFLIGHT 已保证
 * 充足，且 consume 点之后不存在失败路径）。</li>
 * <li>{@link #restoreTileEntityData}：FINALIZE 期间逐位置调用，决定该方块是否把蓝图的
 * TileEntity NBT 克隆进世界。Creative 返回 true（完整克隆 NBT）；survival 和 adventure
 * 对容器方块（{@link VanillaContainerBlocks}）返回 false，使刚创建的空容器 TileEntity
 * 保持原样，蓝图物品栏内容永不写入世界。</li>
 * </ul>
 */
public interface PlacementModeAdapter {

    boolean canEditAt(EntityPlayerMP player, WorldServer world, int x, int y, int z);

    InventoryVerdict preflightInventory(EntityPlayerMP player, List<RequiredItemStack> required);

    void consume(EntityPlayerMP player, List<RequiredItemStack> required);

    /**
     * FINALIZE 逐位置调用：该模式是否把 {@code tileEntityData} 的蓝图 TileEntity NBT
     * 克隆进世界中 {@code block} 处。返回 false 则保持该位置当前的 TileEntity 不变
     *（APPLY 之后刚创建的空容器）。
     *
     * <p>按模式的容器 NBT 门控当前无自动化证据：容器判定依赖已注册的原版方块，纯 JUnit JVM
     * 无法初始化注册表；改动后需实机验证（见 {@link VanillaContainerBlocks}）。
     */
    boolean restoreTileEntityData(Block block, TileEntityData tileEntityData);

    String modeName();

    /**
     * PREFLIGHT 结束时（与材料充足性判定同刻）调用一次，产出结构化材料清单。
     *
     * <p>默认返回空清单：不需要材料的模式与位置（创造 / 冒险 / 免费放置）没有明细可给。
     * 明细里的名字必须是<b>注册名</b>；客户端只展示、不据此做任何判定或成本解析
     *（阶段 B 计划 v2 的 I3）。</p>
     *
     * @param player   放置玩家
     * @param required 预检聚合后的需求清单
     * @return 服务端权威的材料明细
     */
    default List<MaterialLine> materialDetail(EntityPlayerMP player, List<RequiredItemStack> required) {
        return Collections.emptyList();
    }

    /** 一条服务端权威的材料明细：注册名 + 损害值 + 是否 NBT 匹配 + 需要量 + 已有量。 */
    final class MaterialLine {

        private final String name;
        private final int damage;
        private final boolean nbtMatched;
        private final int need;
        private final int have;

        public MaterialLine(String name, int damage, boolean nbtMatched, int need, int have) {
            this.name = Objects.requireNonNull(name, "name");
            this.damage = damage;
            this.nbtMatched = nbtMatched;
            this.need = need;
            this.have = have;
        }

        public String getName() {
            return name;
        }

        public int getDamage() {
            return damage;
        }

        public boolean isNbtMatched() {
            return nbtMatched;
        }

        public int getNeed() {
            return need;
        }

        public int getHave() {
            return have;
        }
    }

    /** 物品栏预检的结果：充足，或一段人类可读的短缺描述。 */
    final class InventoryVerdict {

        private static final InventoryVerdict SUFFICIENT = new InventoryVerdict(null);

        private final String description;

        private InventoryVerdict(String description) {
            this.description = description;
        }

        public static InventoryVerdict sufficient() {
            return SUFFICIENT;
        }

        public static InventoryVerdict shortage(String description) {
            return new InventoryVerdict(Objects.requireNonNull(description, "description"));
        }

        public boolean isSufficient() {
            return description == null;
        }

        /** 短缺描述；充足时为 null。 */
        public String getDescription() {
            return description;
        }
    }
}
