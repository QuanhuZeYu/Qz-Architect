package club.heiqi.qz_architect.integration.minecraft;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.model.TileEntityData;
import club.heiqi.qz_architect.integration.minecraft.LegacyBlockStateAdapter.ResolvedState;
import club.heiqi.qz_architect.integration.minecraft.material.MaterialCostAdapter;
import club.heiqi.qz_architect.integration.minecraft.material.MaterialCostAdapters;
import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.init.Items;
import net.minecraft.item.Item;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;

/**
 * 解析单个蓝图放置位置的生存模式物品消耗。
 *
 * <p>由物品驱动且与合法性无关：需求完全派生自方块的物品形态，从不判断该方块在当前环境中
 * 是否“可获得”或“合法”。任何物品形态能解析的方块——原版或模组、可获得或不可获得——都按
 * 物品 + 损害值计费；随后由物品栏预检决定可用性，因此 NOT_ENOUGH_ITEMS 只意味着
 * “玩家没有持有足够数量的该物品”。完全没有物品形态的方块（无重映射条目且
 * {@code Item.getItemFromBlock} 返回 null，例如活塞头、移动活塞、空气）免费：
 * 无需求、不消耗、不拒绝。
 *
 * <p>在 1.7.10 中，部分原版方块的物品注册在方块 id 区间之外（门、床、告示牌、红石部件、
 * 作物……），这些方块的 {@code Item.getItemFromBlock} id 约定失效；它们由
 * {@link #placementItem(Block)} 重映射，保证继续解析为玩家实际持有的物品。其余一切——包括
 * bedrock、fire、water/lava、portal、spawner 和 farmland，它们的隐藏 ItemBlock 存在于
 * 1.7.10 物品注册表中——回落到 {@code Item.getItemFromBlock}，与任何其他方块一样计费。
 * 模组方块遵循同一规则：有 ItemBlock 形态就计费，没有物品形态就免费。
 *
 * <p>映射消费蓝图的 {@link ResolvedState} 与原始 TileEntity NBT，从不读取写入后的世界状态
 *（见设计文档与踩坑 2 的交互）。
 *
 * <p>被容器门控判定为容器的方块在解析时<b>不携带</b> TileEntity NBT：生存模式需求
 * 是普通的空容器物品（仅物品 + 损害值），因此蓝图物品栏内容永不进入需求堆匹配，
 * 判定走扩展点（{@code ContainerGateAdapters.isContainer(block, metadata)}，含第三方模组容器），
 * <b>不是</b>原版清单类 {@link VanillaContainerBlocks}——直接问清单会绕过插件注册的容器。
 *
 * <p>整张映射表（草方块→泥土、台阶/原木/门/床/红石重映射、隐藏 ItemBlock 计费……）依赖已初始化
 * 的原版方块与物品注册表，当前无自动化证据（纯 JUnit JVM 无法初始化注册表）；改动后需实机或带注册表的
 * 构建验证。纯 JVM 可覆盖的除“无物品形态即免费”之外，还有<b>其后半段</b>——门控剥离与需求堆组装：
 * {@link #PlacementItemCostResolver(ItemLookup)} 这个包内注入口让“方块 → 物品形态”由调用方给定，
 * 于是整条 {@link #resolve} 在无注册表时也能跑通（独立审查的变异实测：把调用点的 metadata 写死、
 * 或整段绕开判据，全量用例曾全绿）。
 */
public final class PlacementItemCostResolver {

    private final ItemLookup itemLookup;

    /** 生产路径：物品形态来自原版映射表（{@link #placementItem}）。 */
    public PlacementItemCostResolver() {
        this(null);
    }

    /**
     * 注入口（包内可见）：把"方块 → 物品形态"换成调用方给的答案，从而**不依赖已初始化的原版
     * 物品注册表**跑通整条计价链路。
     *
     * <p>存在的理由是可验证性：{@code resolve} 的后半段（门控 + TE NBT 组装）原本在纯 JVM 里
     * 到不了——{@code Item.getItemFromBlock} 恒 null，于是"无物品形态即免费"提前返回，门控那一行
     * 永远不执行（独立审查的变异实测：把调用点的 metadata 写死或整段绕开判据，全量用例曾全绿）。
     * 生产代码仍只用无参构造；本入口不改变任何默认语义。</p>
     */
    PlacementItemCostResolver(ItemLookup itemLookup) {
        this.itemLookup = itemLookup;
    }

    /** 物品形态查询入口；默认实现是原版映射表。 */
    interface ItemLookup {

        /** @return 该方块的放置物品；没有物品形态时返回 null */
        Item itemFor(Block block, int metadata);
    }

    /**
     * 返回该位置所需的物品；当位置免费时返回 null（空气、成对方块的上半部分、
     * 没有任何已注册物品形态的方块）。
     */
    public RequiredItemStack resolve(ResolvedState state, TileEntityData tileEntityData) throws IOException {
        Objects.requireNonNull(state, "state");
        Block block = state.getBlock();
        int metadata = state.getMetadata();
        if (block == Blocks.air) {
            return null;
        }

        if (isPartnerUpperHalf(block, metadata)) {
            return null;
        }

        // 先问扩展点：按方块注册名命中的插件优先；无人接管才回落下面的原版计价表。
        // NBT 策略不交给插件（容器剥离属信任边界，见 MaterialCostAdapter 的类注释）。
        Item item;
        int damage;
        MaterialCostAdapter adapter = lookupAdapter(block);
        if (adapter != null) {
            MaterialCostAdapter.Result priced = adapter.resolve(state);
            if (priced == null) {
                throw new IOException("Material cost adapter returned null for " + block);
            }
            if (priced.isFree()) {
                return null;
            }
            item = priced.getItem();
            damage = priced.getDamage();
        } else {
            item = itemLookup == null ? placementItem(block) : itemLookup.itemFor(block, metadata);
            if (item == null) {
                // 完全没有物品形态：免费放置，无需求且不消耗。
                return null;
            }
            damage = itemDamageForPlacement(block, metadata);
        }

        return RequiredItemStack.of(item, damage, tileEntityNbtForCost(block, metadata, tileEntityData));
    }

    /**
     * 按方块注册名查计价插件。
     *
     * <p>方块在注册表里没有名字时返回 null（回落原版）——那种方块本来就无法被插件按名声明，
     * 而"没有注册名"在正常加载的整合包里不可达。</p>
     */
    private static MaterialCostAdapter lookupAdapter(Block block) {
        Object name = Block.blockRegistry.getNameForObject(block);
        return name == null ? null : MaterialCostAdapters.lookup(name.toString());
    }

    /**
     * 门、双层植物和床是双方块复合结构；只有下半/脚部那一半承担单份物品消耗。
     * 上半/头部那一半由 metadata 第 8 位标识（与
     * {@code LegacyBlockStateAdapter.compositePartnerOffset} 推导 PART token 所用的位相同）。
     */
    private static boolean isPartnerUpperHalf(Block block, int metadata) {
        return (block == Blocks.wooden_door || block == Blocks.iron_door
            || block == Blocks.double_plant || block == Blocks.bed)
            && (metadata & 8) != 0;
    }

    /**
     * 方块的放置物品。默认采用方块 id 约定（{@code Item.getItemFromBlock}，
     * 它也服务于模组方块与重映射表之外的原版方块）；在 1.7.10 将真实物品注册到别处
     * 或以不同身份注册的情况下做特殊处理。方块完全没有物品形态时返回 null。
     */
    private static Item placementItem(Block block) {
        if (block == Blocks.grass) {
            // 草方块只能作为拾取物品；生存模式通过放置泥土来产生该方块。
            return Item.getItemFromBlock(Blocks.dirt);
        }
        if (block == Blocks.double_stone_slab) {
            return Item.getItemFromBlock(Blocks.stone_slab);
        }
        if (block == Blocks.double_wooden_slab) {
            return Item.getItemFromBlock(Blocks.wooden_slab);
        }
        if (block == Blocks.wooden_door) {
            return Items.wooden_door;
        }
        if (block == Blocks.iron_door) {
            return Items.iron_door;
        }
        if (block == Blocks.bed) {
            return Items.bed;
        }
        if (block == Blocks.unpowered_repeater || block == Blocks.powered_repeater) {
            return Items.repeater;
        }
        if (block == Blocks.unpowered_comparator || block == Blocks.powered_comparator) {
            return Items.comparator;
        }
        if (block == Blocks.standing_sign || block == Blocks.wall_sign) {
            return Items.sign;
        }
        if (block == Blocks.skull) {
            return Items.skull;
        }
        if (block == Blocks.redstone_wire) {
            return Items.redstone;
        }
        if (block == Blocks.reeds) {
            return Items.reeds;
        }
        if (block == Blocks.cake) {
            return Items.cake;
        }
        if (block == Blocks.brewing_stand) {
            return Items.brewing_stand;
        }
        if (block == Blocks.cauldron) {
            return Items.cauldron;
        }
        if (block == Blocks.flower_pot) {
            return Items.flower_pot;
        }
        if (block == Blocks.nether_wart) {
            return Items.nether_wart;
        }
        if (block == Blocks.wheat) {
            return Items.wheat_seeds;
        }
        if (block == Blocks.tripwire) {
            return Items.string;
        }
        if (block == Blocks.pumpkin_stem) {
            return Items.pumpkin_seeds;
        }
        if (block == Blocks.melon_stem) {
            return Items.melon_seeds;
        }
        if (block == Blocks.carrots) {
            return Items.carrot;
        }
        if (block == Blocks.potatoes) {
            return Items.potato;
        }
        if (block == Blocks.lit_redstone_ore) {
            return Item.getItemFromBlock(Blocks.redstone_ore);
        }
        if (block == Blocks.lit_furnace) {
            return Item.getItemFromBlock(Blocks.furnace);
        }
        if (block == Blocks.lit_pumpkin) {
            return Item.getItemFromBlock(Blocks.pumpkin);
        }
        if (block == Blocks.lit_redstone_lamp) {
            return Item.getItemFromBlock(Blocks.redstone_lamp);
        }
        if (block == Blocks.unlit_redstone_torch) {
            return Item.getItemFromBlock(Blocks.redstone_torch);
        }
        return Item.getItemFromBlock(block);
    }

    /**
     * 放置位置所消耗的物品损害值。大多数方块通过 damageDropped 把 metadata 映射为
     * 物品损害值；dirt 是例外：原版把 dirt/podzol 注册为物品 0/2，并把砂土
     *（metadata 1）归一化为物品损害值 0（BlockDirt.getDamageValue），而 damageDropped
     * 始终返回 0，永远无法匹配 podzol 物品。
     */
    private static int itemDamageForPlacement(Block block, int metadata) {
        if (block == Blocks.dirt) {
            return metadata == 1 ? 0 : metadata;
        }
        return block.damageDropped(metadata);
    }

    /**
     * 计价用的 TE NBT：受容器门控的格<b>不带</b> NBT，其余按原样解码。
     *
     * <p>包内可见以便同包用例直接压这条判据，另一条路径是经 {@link PlacementItemCostResolver(ItemLookup)}
     * 注入物品形态后跑<b>完整</b> {@code resolve}（两条都属纯 JVM 可达，不需要已初始化的物品注册表）。
     * 独立审查的变异实测：把本行改回直接问原版清单类、或在调用点把 metadata 写死，全量用例曾全绿。</p>
     *
     * @param block    目标方块
     * @param metadata 目标 metadata（门控判定要它，见 {@code ContainerGateAdapter}）
     * @param data     蓝图里的 TE NBT（可为 null）
     * @return 需求堆要带的 NBT；受门控时为 null
     * @throws IOException NBT 结构不合法
     */
    static NBTTagCompound tileEntityNbtForCost(Block block, int metadata, TileEntityData data)
        throws IOException {
        if (club.heiqi.qz_architect.integration.minecraft.gate.ContainerGateAdapters
            .isContainer(block, metadata)) {
            return null;
        }
        return decodeTileEntity(data);
    }

    /**
     * 计价只关心"这一格里有没有容器内容"，因此这里独立解一次 NBT。
     *
     * <p><b>本方法不做限额判定，也不经过 TE 编解码扩展点的规范形态</b>——它是第二条解码路径，
     * 与 {@code MinecraftTileEntityDataAdapter} 的口径不同。当前成立的前提是调用顺序：放置作业在
     * 同一个格子上先 {@code validateTileEntityData}（按运行态限额校验）再调 {@code resolve}
     * （{@code ServerBlueprintPlacementManager:713 → 722}），所以到达这里的 payload 一定已经过限额。
     * 若将来调整这段顺序、或让本方法在别处被调用，<b>必须</b>补上同样的限额判定，否则这里会变成
     * 绕过加固层的入口。</p>
     */
    private static NBTTagCompound decodeTileEntity(TileEntityData data) throws IOException {
        if (data == null) {
            return null;
        }
        DataInputStream input = new DataInputStream(new ByteArrayInputStream(data.getPayload()));
        NBTTagCompound nbt = CompressedStreamTools.read(input);
        if (input.read() != -1) {
            throw new IOException("Blueprint TileEntity NBT has trailing bytes");
        }
        return nbt;
    }
}
