package club.heiqi.qz_architect.integration.minecraft.te;

import java.io.IOException;

import net.minecraft.nbt.NBTTagCompound;

/**
 * TE payload 编解码的<b>扩展点契约</b>：把"这类实体的数据写出 / 读入时该怎么处理"里属于模组的
 * 知识从核心交出去（用户裁定②：模组方块走插件注入通道、尽可能多的动态化）。
 *
 * <p><b>契约边界：只在已解析的 NBT 层工作。</b>字节封装（未压缩 NBT）、限额（单条字节上限 +
 * 嵌套深度）、结构校验（空 payload / 尾随字节 / 实体 id）与 wire 形态一律留在核心。三条理由：</p>
 * <ol>
 *   <li><b>数据安全</b>：限额是对<b>不可信输入</b>的裁决。把"解压炸弹 / 深层嵌套 / 超长 payload"的
 *       判定交给插件，等于把防线本身外包出去。</li>
 *   <li><b>跨端可移植</b>：蓝图会跨世界、跨整合包、跨端传递，payload 的<b>形态</b>因此是协议级
 *       契约，不能随某一端装了哪个插件而改变（字段内容可以变，形态不行）。1.7.10 的实体数据本来
 *       就是 NBT（原版 {@code TileEntity.writeToNBT}），自定义二进制格式没有真实需求。</li>
 *   <li><b>不做假动态</b>（设计稿 §3.6）：模组真正需要的是字段级处理——版本迁移、净化不该被复制的
 *       字段、补 {@code writeToNBT} 漏掉的信息——而不是换一套封装。</li>
 * </ol>
 *
 * <p><b>两个方向拿到的输入不同（独立审查订正过的口径）</b>：</p>
 * <ul>
 *   <li>{@link #onApply}（读入）：拿到的 NBT <b>已经过完</b>字节上限、嵌套深度、尾随字节与实体 id
 *       校验——限额是"不可信输入"的裁决，必须发生在把数据交给插件之前。</li>
 *   <li>{@link #onCapture}（采集）：拿到的 NBT 来自本世界实体的 {@code writeToNBT}（已剥离坐标），
 *       <b>没有</b>限额前置判定——它是本地受信数据，不是不可信输入。但<b>产出会被判定</b>：
 *       核心把返回值编码后按当下运行态限额复核，超限即拒（否则插件能造出本端读不回的档案）。</li>
 * </ul>
 *
 * <p><b>按实体 id 索引，且没有内置贡献者</b>：索引键是 payload 里原版 {@code id} 字段（由
 * {@code TileEntity.addMapping} 建立）。无人接管时核心按原版行为直接处理——这里<b>不</b>设内置
 * 贡献者，因为"原版行为"在本扩展点上不是按 id 分支的特例，而是通用机制本身；写一个空转的内置
 * 贡献者只会制造假动态。</p>
 *
 * <p><b>确定性要求</b>：{@link #onApply} 定义该实体的<b>规范形态</b>——比较（{@code matches}）与
 * 恢复（{@code apply}）都基于它。因此钩子必须是确定的：同一 payload + 同一注册集合 ⇒ 同一结果。
 * 依赖世界状态或随机数的实现，会让"刚放下去就判定不一致"变成随机现象。</p>
 */
public interface TileEntityCodec extends club.heiqi.qz_architect.blueprint.adapter.BudgetSemanticContributor {

    /** owner 绑定解释配置及执行闭包；仅配置不可变的实现可以返回自身。不得在结果内读取当前全局规则。 */
    TileEntityCodec bind();

    /** @return 稳定标识；<b>请同时覆写 {@code toString()} 返回同一个值</b>（诊断快照与冲突报错读的是 {@code toString()}） */
    String id();

    /**
     * 采集期（写出）的字段级处理：核心已调过 {@code writeToNBT} 并<b>剥离坐标之后</b>调用。
     *
     * <p>返回值会被核心封装成 payload 存储，并在存储前按当下运行态限额复核（超限抛
     * {@code MalformedBlueprintException}，<b>整份捕获失败</b>）。<b>不得改动实体 id</b>——改了会让
     * payload 声称自己是另一种实体，核心会拒绝（跨版本改名请放 {@link #onApply}：蓝图是历史数据，
     * 改名是读入侧的事）。</p>
     *
     * @param nbt 已剥离坐标的实体 NBT（可变，可直接改后返回）
     * @return 处理后的 NBT；不得为 null
     * @throws IOException 数据无法处理（采集按失败如实回报）
     */
    NBTTagCompound onCapture(NBTTagCompound nbt) throws IOException;

    /**
     * 读入期（解析后、写回世界前）的字段级处理，用于版本迁移与净化。
     *
     * <p>核心保证：调用本方法之前，字节上限、嵌套深度、尾随字节与实体 id 都已校验通过；调用之后，
     * 目标坐标由核心写入（<b>插件改写不了目标格</b>）。</p>
     *
     * @param nbt 已校验的实体 NBT（可变，可直接改后返回）
     * @return 处理后的 NBT（即该实体的规范形态）；不得为 null
     * @throws IOException 数据无法处理（该格按失败处理，不放行）
     */
    NBTTagCompound onApply(NBTTagCompound nbt) throws IOException;
}
