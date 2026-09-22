package club.heiqi.qz_architect.blueprint.capture;

import java.io.IOException;

import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;
import club.heiqi.qz_architect.blueprint.model.CellSource;

/**
 * 现有蓝图捕获来源的装配接口：将局部状态与附加数据来源组合为 cell 来源。
 *
 * <p>本接口保留现有整次捕获来源的选择规则；它不是逐内容贡献者分派契约。
 * 逐内容分派由后续内容适配迁移负责，不以接管整片区域作为多方块支持方式。</p>
 *
 * <p><b>纯契约</b>：只接收蓝图侧数据（蓝图头 ＋ 两个来源视图），<b>不得</b>出现 {@code net.minecraft}
 * 类型——与其它扩展点同口径（见 {@code AGENTS.md} §设计取向第一条与第二条）。</p>
 *
 * <p><b>返回值语义</b>：返回 {@code null} 表示「本次不由我接管」，注册表会继续问下一个；
 * 返回来源即胜出。想显式拒绝（而不是不接管）应抛 {@link IOException}——那会让整次采集失败并如实报错。</p>
 *
 * <p>状态与附加数据分别依赖顶层纯契约 {@link LocalStateSource} 和 {@link LocalTileEntitySource}。
 * 返回的 {@link CellSource} 必须保持本次授权 header 的值与其派生 cell 总数；不匹配时失败，不回落。
 * 读取同步返回完整 cell 或失败。活捕获不承诺快照，
 * 不得作为已经完成输入校验的放置来源。本扩展点只覆盖从世界采集；已有蓝图的变换读取不走本接口。</p>
 */
public interface BlueprintCaptureAdapter {

    /**
     * 采集入口。
     *
     * @param header       蓝图头（身份、尺寸、原点）
     * @param states       逐格状态来源（平台侧实现，非空）
     * @param tileEntities 逐格 TE 来源（平台侧实现；可为 {@code null}，表示本次采集不带 TE）
     * @return 采集来源；返回 {@code null} 表示不接管
     * @throws IOException 采集失败或显式拒绝
     */
    CellSource capture(
        BlueprintHeader header,
        LocalStateSource states,
        LocalTileEntitySource tileEntities) throws IOException;

    /**
     * 稳定标识（建议 {@code modid:name} 形态）。
     *
     * <p><b>请同时覆写 {@code toString()} 返回同一个值</b>：{@code AdapterRegistry} 的诊断快照与重复注册
     * 报错读的是 {@code toString()}，只实现 {@code id()} 会让日志里出现 {@code Foo$1@1a2b3c} 这种无法归因的
     * 标识——同仓的材料成本 / TE 编解码 / 容器门控三个扩展点已按这条订正过（本契约沿用该口径）。</p>
     */
    String id();
}
