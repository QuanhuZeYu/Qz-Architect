package club.heiqi.qz_architect.integration.minecraft;

import net.minecraft.block.Block;

/**
 * 回滚账本的<b>方块身份端口</b>：账本只认「稳定注册名」，名字从哪来、能不能解回去由平台侧决定。
 *
 * <p><b>为什么要有这个端口</b>：账本此前直接查 {@code Block.blockRegistry}——纯 JVM 里注册表为空、注册又要经
 * FML {@code GameData}，于是<b>记账这一步就抛</b>（{@code Block has no registry name at x, y, z}），放置流水线的
 * 「快照 → 写入 → 校验 → 通知」整条链因此从未在仓内被执行过（独立审查实测：把任一相位改成「进入即抛」，全仓
 * 用例照样全绿）。抽成端口后平台实现仍是同一个注册表查询（生产行为零变化），而用例可以注入一个合成名解析器，
 * 让写入链与回滚链真正跑起来。</p>
 *
 * <p><b>数据安全边界（不得放宽）</b>：端口只负责「查名字 / 解名字」，<b>不负责决定查不到怎么办</b>——账本必须
 * 继续在解不出时如实抛错，绝不能静默把那格当成空气（见 {@code RollbackLedger.Record.resolveBlock} 的说明）。</p>
 */
public interface BlockIdentityResolver {

    /**
     * @param block 世界里的方块（可为 null，表示该格没有方块实体）
     * @return 稳定注册名；<b>无法解析时返回 null</b>（账本据此如实拒绝记账）
     */
    String nameOf(Block block);

    /**
     * @param blockName 注册名
     * @return 该名字是否存在于方块注册表
     */
    boolean knows(String blockName);

    /**
     * @param blockName 注册名
     * @return 对应的方块；解不出或不是方块时返回 null（调用方必须结合 {@link #knows(String)} 判定）
     */
    Block blockOf(String blockName);
}