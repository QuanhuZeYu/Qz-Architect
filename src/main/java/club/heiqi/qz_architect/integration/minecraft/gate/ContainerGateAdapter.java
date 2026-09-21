package club.heiqi.qz_architect.integration.minecraft.gate;

import net.minecraft.block.Block;

/**
 * 容器门控的<b>扩展点契约</b>：判断某个方块是否是"带物品栏的容器"。
 *
 * <p><b>这一层守的是什么</b>：生存/冒险模式放置时，被判定为容器的方块<b>整份蓝图 TileEntity NBT
 * 都不恢复</b>（不止物品栏），因此蓝图里装的东西不会随放置写进世界。这是<b>数据安全边界</b>
 * （不是体验问题），见 {@code AGENTS.md} 的"数据安全边界不因实验阶段放宽"。</p>
 *
 * <p><b>为什么必须可扩展</b>：核心只认 11 个原版方块（箱子 / 熔炉 / 漏斗 / 发射器……），
 * 而 GTNH 里模组容器（抽屉、各种箱子、机器内部槽位）数量远超原版。用户裁定②要求"模组方块用
 * 类似插件注入的通道、尽可能多的动态化"，本扩展点让整合包作者<b>不改核心代码</b>就能把自家容器
 * 纳入门控。</p>
 *
 * <p><b>判定方向与后果（写给接入者，两侧代价都不是"静默复制"）</b>：</p>
 * <ul>
 *   <li>判<b>偏严</b>（说是容器）：该方块的 TE 数据<b>整体不进世界</b>——放置后是 APPLY 新建的
 *       默认实体，机器的配置 / 模式 / 能量 / 自定义名同样丢失，不只是物品栏。</li>
 *   <li>判<b>偏松</b>（说不是容器）：生存/冒险下该方块的物品需求会带上蓝图 TE NBT，而需求匹配
 *       要求玩家持有 {@code BlockEntityTag} <b>完全一致</b>的物品，因此通常表现为<b>放不下来</b>
 *       （{@code NOT_ENOUGH_ITEMS}）；若某个模组的物品形态确实携带相符 NBT，内容会随放置写入，
 *       但玩家付出的成本与产出一致。</li>
 * </ul>
 * <p>因此判定标准应当只有一条：<b>这个方块的 TE 里有没有物品栏内容</b>——有就判容器（宁可丢配置，
 * 也不要把物品栏内容写进世界）。</p>
 *
 * <p><b>订正（2026-09-17 独立审查）</b>：本契约此前把偏松的代价写成"物品可以被复制"，并把
 * 不对称性作为"拿不准就判容器"的理由。审查用真实类实测：带 TE NBT 的容器需求对普通空容器物品
 * <b>匹配失败</b>（64 个空箱子预检不合格），即偏松的代价首先是"放不下来"而非"复制"；该因果链
 * 在当时无证据，现已按实测改写。</p>
 *
 * <p><b>只判身份、不读世界</b>：契约只给方块与 metadata，不给坐标——门控判定必须在"是否写入"之前
 * 就能定下来，读世界状态会让判定依赖时序（放下去之前和之后读到的不一样）。需要看世界 TileEntity
 * 的接入方应通过模式与门控扩展点，而不是在这里开口子。</p>
 */
public interface ContainerGateAdapter extends club.heiqi.qz_architect.blueprint.adapter.BudgetSemanticContributor {

    /**
     * 该方块是否应受容器 NBT 门控。
     *
     * <p>metadata 是<b>放置目标格</b>的 metadata（蓝图状态经正交变换后的值）。同一个 Block 的不同
     * metadata 在模组里常代表不同机器或不同朝向，其中可能只有一部分带物品栏——判定因此必须给到
     * metadata，否则只能对整个方块一刀切。原版清单不区分 metadata。</p>
     *
     * @param block    待判定的方块（非 null）
     * @param metadata 放置目标格的 metadata（0..15）
     * @return true 表示按容器处理（生存/冒险不恢复其 TE NBT）
     */
    boolean isContainer(Block block, int metadata);

    /** @return 适配器的稳定标识；<b>请同时覆写 {@code toString()}</b>（诊断快照读的是它） */
    String id();
}
